package com.xallor.server

import com.xallor.protocol.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

class ServerConfig(val database: Path, val secretFile: Path, val smtp: SmtpSettings, val host: String = "127.0.0.1",
    val port: Int = 8787, val trustedTlsProxy: Boolean = false, clientIpProxies:String="") {
    val clientAddresses=ClientAddressPolicy.configured(trustedTlsProxy,clientIpProxies)
    init {
        require(port in 0..65535) { "Invalid server port" }
        require(host.matches(Regex("[A-Za-z0-9.:-]{1,253}"))) { "Invalid bind address" }
        require(host in setOf("127.0.0.1","::1") || trustedTlsProxy) { "Non-loopback binding requires a TLS reverse proxy" }
    }
    fun readSecret(): ByteArray {
        require(Files.size(secretFile) == 32L) { "Server secret file must contain exactly 32 bytes" }
        return Files.readAllBytes(secretFile).also { require(it.size == 32) }
    }
    override fun toString() = "ServerConfig([REDACTED])"
    companion object {
        fun environment(env: Map<String,String> = System.getenv()): ServerConfig {
            fun flag(name: String, fallback: Boolean) = env[name]?.let {
                require(it == "true" || it == "false") { "Invalid boolean configuration" }; it.toBoolean()
            } ?: fallback
            return ServerConfig(Path.of(env["XALLOR_DATABASE"] ?: "runtime/xallor.db"),
                Path.of(requireNotNull(env["XALLOR_SERVER_SECRET_FILE"]) { "Set XALLOR_SERVER_SECRET_FILE" }),
                SmtpSettings(requireNotNull(env["XALLOR_SMTP_HOST"]) { "Set XALLOR_SMTP_HOST" },
                    (env["XALLOR_SMTP_PORT"] ?: "587").toInt(),env["XALLOR_SMTP_FROM"] ?: "support@xallor.com",
                    env["XALLOR_SMTP_USER"],env["XALLOR_SMTP_PASSWORD"],flag("XALLOR_SMTP_STARTTLS",true),flag("XALLOR_ALLOW_LOCAL_SMTP",false)),
                env["XALLOR_BIND"] ?: "127.0.0.1",(env["XALLOR_PORT"] ?: "8787").toInt(),flag("XALLOR_TRUST_TLS_PROXY",false),
                env["XALLOR_CLIENT_IP_PROXIES"] ?: "")
        }
    }
}

class XallorServer(private val service: AccountService, host: String = "127.0.0.1", port: Int = 0,
    private val clientAddresses:ClientAddressPolicy = ClientAddressPolicy.configured(false)) : Closeable {
    private val stopped = AtomicBoolean(false)
    private val syncRequests = java.util.concurrent.atomic.AtomicLong()
    internal val syncRequestCount: Long get() = syncRequests.get()
    private val sync=SyncStore(service.store)
    private val payloadSlots=java.util.concurrent.Semaphore(2)
    private val server = embeddedServer(CIO,host=host,port=port) {
        routing {
            get("/health") { safe(call) { if (!service.store.healthy()) throw ApiError(503,"unavailable"); respond(call,ApiSuccess()) } }
            post("/v1/auth/email/start") { safe(call) { respond(call,service.startEmail(body(call),ip(call))) } }
            post("/v1/auth/email/verify") { safe(call) { respond(call,service.verifyEmail(body(call))) } }
            post("/v1/auth/register") { safe(call) { respond(call,service.register(body(call))) } }
            post("/v1/auth/parameters") { safe(call) { respond(call,service.parameters(body(call),ip(call))) } }
            post("/v1/auth/password") { safe(call) { respond(call,service.passwordLogin(body(call),ip(call))) } }
            post("/v1/auth/refresh") { safe(call) { respond(call,service.refresh(body(call),ip(call))) } }
            get("/v1/account") { safe(call) { respond(call,service.store.account(bearer(call),service.now())) } }
            get("/v1/account/keys") { safe(call) { respond(call,service.store.keys(bearer(call),service.now())) } }
            patch("/v1/account/nickname") { safe(call) {
                val request = body<NicknameRequest>(call)
                respond(call,service.store.nickname(bearer(call),request.nickname,service.now()))
            } }
            post("/v1/account/password") { safe(call) { respond(call,service.changePassword(bearer(call),body(call))) } }
            post("/v1/auth/logout") { safe(call) { service.store.logout(bearer(call),service.now()); respond(call,ApiSuccess()) } }
            get("/v1/sync/head") { syncSafe(call) { respond(call,sync.head(bearer(call),service.now())) } }
            get("/v1/sync/snapshot") { syncSafe(call) { syncPayload { respond(call,sync.snapshot(bearer(call),service.now())) } } }
            post("/v1/sync/authorize") { syncSafe(call) { respond(call,sync.authorize(bearer(call),body(call),service.now())) } }
            put("/v1/sync/snapshot") { syncSafe(call) { syncPayload {
                val access=bearer(call)
                // Authenticate before reading a potentially large ciphertext body.
                service.store.account(access,service.now())
                respond(call,sync.write(access,body(call,SyncPayload.MAX_JSON),service.now()))
            } } }
            post("/v1/sync/clear") { syncSafe(call) { respond(call,sync.clear(bearer(call),body(call),service.now())) } }
        }
    }
    fun start(): Int {
        server.start(wait=false)
        return runBlocking { server.engine.resolvedConnectors().single().port }
    }
    override fun close() { if (stopped.compareAndSet(false,true)) server.stop(500,2000) }
    private suspend fun syncSafe(call: ApplicationCall, action: suspend () -> Unit) { syncRequests.incrementAndGet(); safe(call,action) }
    private fun ip(call: ApplicationCall) = clientAddresses.resolve(call.request.local.remoteAddress,call.request.headers.getAll("X-Real-IP"))
    private suspend fun syncPayload(action: suspend ()->Unit) {
        if(!payloadSlots.tryAcquire()) throw ApiError(503,"busy")
        try { action() } finally { payloadSlots.release() }
    }
    private suspend fun safe(call: ApplicationCall, action: suspend () -> Unit) {
        call.response.header(HttpHeaders.CacheControl,"no-store")
        call.response.header("X-Content-Type-Options","nosniff")
        try {
            withContext(Dispatchers.IO) { service.admit(ip(call)); action() }
        } catch (error: ApiError) {
            if (error.status == 413) call.response.header(HttpHeaders.Connection,"close")
            if (error.status == 429) call.response.header(HttpHeaders.RetryAfter,"60")
            call.respondText(AuthJson.json.encodeToString(ApiFailure(error.code)),ContentType.Application.Json,HttpStatusCode.fromValue(error.status))
        } catch (_: IllegalArgumentException) {
            call.respondText(AuthJson.json.encodeToString(ApiFailure("invalid_request")),ContentType.Application.Json,HttpStatusCode.BadRequest)
        } catch (_: TimeoutCancellationException) {
            call.respondText(AuthJson.json.encodeToString(ApiFailure("request_timeout")),ContentType.Application.Json,HttpStatusCode.RequestTimeout)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) {
            // Deliberately do not print JDBC/MIME/decoder exception messages or request material.
            call.respondText(AuthJson.json.encodeToString(ApiFailure("unavailable")),ContentType.Application.Json,HttpStatusCode.ServiceUnavailable)
        }
    }
    private fun bearer(call: ApplicationCall): String {
        val value = call.request.headers[HttpHeaders.Authorization] ?: invalid()
        if (!value.startsWith("Bearer ") || value.length != 50) invalid()
        return value.substring(7)
    }
    private suspend inline fun <reified T> body(call: ApplicationCall,limit: Int=MAX_BODY): T {
        if (call.request.contentType().withoutParameters() != ContentType.Application.Json) throw ApiError(415,"json_required")
        if ((call.request.contentLength() ?: 0) > limit) throw ApiError(413,"body_too_large")
        val bytes = withTimeout(10_000) {
            val output = ByteArrayOutputStream()
            val chunk = ByteArray(1024)
            val channel = call.receiveChannel()
            while (true) {
                val size = channel.readAvailable(chunk,0,chunk.size)
                if (size == -1) break
                if (output.size()+size > limit) throw ApiError(413,"body_too_large")
                output.write(chunk,0,size)
            }
            output.toByteArray()
        }
        return try {
            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            AuthJson.json.decodeFromString<T>(text)
        } catch (_: Exception) { throw ApiError(400,"invalid_request")
        } finally { bytes.fill(0) }
    }
    private suspend inline fun <reified T> respond(call: ApplicationCall, value: T) =
        call.respondText(AuthJson.json.encodeToString(value),ContentType.Application.Json)
    companion object { const val MAX_BODY = 16384 }
}

fun main(args: Array<String>) {
    if (args.isNotEmpty()) {
        try { ServerMaintenance.execute(args); println("Xallor database operation completed") }
        catch (_: Exception) {
            System.err.println("Database operation failed; check command, paths, permissions, schema and secret file")
            kotlin.system.exitProcess(2)
        }
        return
    }
    val config = try { ServerConfig.environment() } catch (_: Exception) { error("Invalid server configuration; inspect deployment instructions") }
    val raw = config.readSecret()
    val secrets = try { ServerSecrets(raw) } finally { raw.fill(0) }
    val store = AccountStore(config.database,secrets)
    val server = XallorServer(AccountService(store,secrets,SmtpMailSender(config.smtp)),config.host,config.port,config.clientAddresses)
    val port = server.start()
    Runtime.getRuntime().addShutdownHook(Thread { server.close(); store.close(); secrets.close() })
    println("Xallor server ready on ${config.host}:$port")
    java.util.concurrent.CountDownLatch(1).await()
}
