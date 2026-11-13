package com.xallor.server

import com.xallor.account.AccountEnrollment
import com.xallor.account.AccountKeys
import com.xallor.protocol.*
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger

/** A loopback SMTP receiver, exercising the real Angus transport and MIME bytes. */
internal class SmtpInbox(private val beforeDataReply: (() -> Unit)? = null) : Closeable {
    data class Received(val recipient: String, val code: String, val text: String, val messageIdDomain:String)
    private val listener = ServerSocket(0,20,InetAddress.getByName("127.0.0.1"))
    private val stopped = AtomicBoolean(false)
    val rejectData = AtomicBoolean(false)
    private val messages = LinkedBlockingQueue<Received>()
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val accepted = AtomicInteger()
    private val failures = ConcurrentLinkedQueue<String>()
    private val greetings = ConcurrentLinkedQueue<String>()
    val acceptedConnections get() = accepted.get()
    val failureKinds get() = failures.toList()
    val helloNames get() = greetings.toList()
    private val executor = Executors.newCachedThreadPool { Thread(it,"test-smtp").apply { isDaemon=true } }
    val port get() = listener.localPort
    val sender = SmtpMailSender(SmtpSettings("127.0.0.1",port,"support@example.test",startTls=false,allowLocalPlaintext=true))
    init {
        executor.execute {
            while (!stopped.get()) {
                val socket = try { listener.accept() } catch (_: Exception) { break }
                accepted.incrementAndGet()
                sockets += socket
                executor.execute { handle(socket) }
            }
        }
    }
    private fun handle(socket: Socket) {
        try {
            socket.use {
                socket.soTimeout=10000
                val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val writer = socket.getOutputStream().bufferedWriter(Charsets.ISO_8859_1)
                fun reply(text: String) { writer.write(text+"\r\n"); writer.flush() }
                reply("220 localhost test receiver")
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("EHLO") || line.startsWith("HELO") -> {greetings.add(line.substringAfter(' '));reply("250 localhost")}
                        line.startsWith("MAIL FROM:") || line.startsWith("RCPT TO:") || line == "RSET" -> reply("250 OK")
                        line == "DATA" -> {
                            reply("354 Continue")
                            val data = StringBuilder()
                            while (true) {
                                val next = reader.readLine() ?: break
                                if (next == ".") break
                                data.append(next.removePrefix(if (next.startsWith("..")) "." else "")).append("\r\n")
                            }
                            val message = MimeMessage(Session.getInstance(Properties()),data.toString().toByteArray(Charsets.ISO_8859_1).inputStream())
                            val text = message.content as String
                            messages.put(Received(message.allRecipients.single().toString(),Regex("code: ([0-9]{6})").find(text)!!.groupValues[1],text,
                                message.messageID.orEmpty().substringAfterLast('@').removeSuffix(">")))
                            beforeDataReply?.invoke()
                            reply(if (rejectData.get()) "550 Rejected by test receiver" else "250 Accepted")
                        }
                        line == "QUIT" -> { reply("221 Bye"); break }
                        else -> reply("502 Unsupported")
                    }
                }
            }
        } catch (error: Exception) { failures.add(error.javaClass.name) }
        finally { sockets -= socket }
    }
    fun receive(): Received = checkNotNull(messages.poll(10,TimeUnit.SECONDS)) { "No SMTP message received" }
    override fun close() {
        stopped.set(true); listener.close(); sockets.forEach { runCatching { it.close() } }; executor.shutdownNow()
    }
}

internal class TestAccount(val email: String, val enrollment: AccountEnrollment, val session: SessionReply) : Closeable {
    override fun close() = enrollment.close()
}
internal class ServiceFixture(val directory: Path) : Closeable {
    val rawSecret = ByteArray(32) { (it+7).toByte() }
    val secrets = ServerSecrets(rawSecret)
    val inbox = SmtpInbox()
    val clock = AtomicLong(1_800_000_000_000)
    val database = directory.resolve("accounts.db")
    val store = AccountStore(database,secrets)
    val service = AccountService(store,secrets,inbox.sender,clock::get)
    fun register(email: String = "alex@example.test"): TestAccount {
        val challenge = service.startEmail(EmailStart(email,EmailPurpose.REGISTER),"unit-client")
        val code = inbox.receive().code
        val grant = service.verifyEmail(EmailVerify(challenge.challengeId,code)).registration!!
        val enrollment = AccountKeys.enroll(grant.scope,PASSWORD.toCharArray())
        val request = enrollment.vaultKey.managementProof().use { proof -> proof.useBytes { management -> enrollment.authentication.useBytes {
            RegisterRequest(grant.grant,"Alex",enrollment.bundle,WireBytes.encode(it),WireBytes.encode(management))
        } } }
        return TestAccount(email,enrollment,service.register(request))
    }
    fun emailLogin(email: String): SessionReply {
        val challenge = service.startEmail(EmailStart(email,EmailPurpose.LOGIN),"unit-client")
        return service.verifyEmail(EmailVerify(challenge.challengeId,inbox.receive().code)).session!!
    }
    override fun close() { store.close(); inbox.close(); secrets.close(); rawSecret.fill(0) }
    companion object { const val PASSWORD = "public account service password 2026" }
}

internal fun status(expected: Int, block: () -> Unit): ApiError {
    val failure = kotlin.test.assertFailsWith<ApiError>(block=block)
    kotlin.test.assertEquals(expected,failure.status)
    return failure
}

internal fun <T> race(count: Int = 2, action: () -> T): List<Result<T>> {
    val pool = Executors.newFixedThreadPool(count)
    val gate = CountDownLatch(1)
    return try {
        val tasks = (1..count).map { pool.submit<Result<T>> { gate.await(); runCatching(action) } }
        gate.countDown()
        tasks.map { it.get(30,TimeUnit.SECONDS) }
    } finally { pool.shutdownNow() }
}
