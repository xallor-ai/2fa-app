package com.xallor.server

import com.xallor.account.AccountKeys
import com.xallor.account.RecoveryKey
import com.xallor.protocol.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.*

internal class ApiClient(val port: Int) {
    private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build()
    fun raw(method: String, path: String, bytes: ByteArray? = null, token: String? = null, contentType: String = "application/json", chunked: Boolean = false): HttpResponse<String> {
        val body = when { bytes == null -> HttpRequest.BodyPublishers.noBody()
            chunked -> HttpRequest.BodyPublishers.ofInputStream { bytes.inputStream() }
            else -> HttpRequest.BodyPublishers.ofByteArray(bytes) }
        val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path")).timeout(Duration.ofSeconds(15))
            .header("Content-Type",contentType).method(method,body)
        if (token != null) request.header("Authorization","Bearer $token")
        return client.send(request.build(),HttpResponse.BodyHandlers.ofString())
    }
    inline fun <reified T> json(method: String, path: String, value: T, token: String? = null): HttpResponse<String> =
        raw(method,path,AuthJson.json.encodeToString(value).toByteArray(),token)
}

internal fun HttpResponse<String>.ok(): String {
    assertEquals(200,statusCode(),"Unexpected HTTP status (response body intentionally omitted)")
    assertEquals("no-store",headers().firstValue("cache-control").orElse(""))
    return body()
}

internal fun register(api: ApiClient, inbox: SmtpInbox, email: String): TestAccount {
    val challenge = AuthJson.json.decodeFromString<ChallengeReply>(api.json("POST","/v1/auth/email/start",EmailStart(email,EmailPurpose.REGISTER)).ok())
    val mail = inbox.receive()
    assertEquals(email,mail.recipient)
    val grant = AuthJson.json.decodeFromString<EmailVerified>(api.json("POST","/v1/auth/email/verify",EmailVerify(challenge.challengeId,mail.code)).ok()).registration!!
    val enrollment = AccountKeys.enroll(grant.scope,ServiceFixture.PASSWORD.toCharArray())
    val request = enrollment.vaultKey.managementProof().use { proof -> proof.useBytes { management -> enrollment.authentication.useBytes {
        RegisterRequest(grant.grant,"Alex",enrollment.bundle,WireBytes.encode(it),WireBytes.encode(management))
    } } }
    val session = AuthJson.json.decodeFromString<SessionReply>(api.json("POST","/v1/auth/register",request).ok())
    return TestAccount(email,enrollment,session)
}

class HttpAccountTest {
    @TempDir lateinit var directory: Path

    @Test fun `real HTTP SMTP SQLite and independent client password and recovery paths`() {
        ServiceFixture(directory).use { f -> XallorServer(f.service).use { server ->
            val api = ApiClient(server.start())
            assertTrue(AuthJson.json.decodeFromString<ApiSuccess>(api.raw("GET","/health").ok()).ok)
            register(api,f.inbox,"alice@example.test").use { alice -> register(api,f.inbox,"bob@example.test").use { bob ->
                val account = AuthJson.json.decodeFromString<AccountInfo>(api.raw("GET","/v1/account",token=alice.session.accessToken).ok())
                assertEquals(alice.session.account,account)
                val isolated = AuthJson.json.decodeFromString<KeyBundleReply>(api.raw("GET","/v1/account/keys?accountId=${account.scope.accountId}",token=bob.session.accessToken).ok())
                assertEquals(bob.enrollment.bundle,isolated.bundle)
                val params = AuthJson.json.decodeFromString<LoginParameters>(api.json("POST","/v1/auth/parameters",ParametersRequest(alice.email)).ok())
                val passwordSession = AccountKeys.derivePassword(params.scope,params.password,ServiceFixture.PASSWORD.toCharArray()).use { keys ->
                    keys.authenticationMaterial().use { auth -> auth.useBytes {
                        AuthJson.json.decodeFromString<SessionReply>(api.json("POST","/v1/auth/password",PasswordLogin(alice.email,WireBytes.encode(it))).ok())
                    } }
                }
                val keyReply = AuthJson.json.decodeFromString<KeyBundleReply>(api.raw("GET","/v1/account/keys",token=passwordSession.accessToken).ok())
                val challenge = AuthJson.json.decodeFromString<ChallengeReply>(api.json("POST","/v1/auth/email/start",EmailStart(alice.email,EmailPurpose.LOGIN)).ok())
                val emailSession = AuthJson.json.decodeFromString<EmailVerified>(api.json("POST","/v1/auth/email/verify",EmailVerify(challenge.challengeId,f.inbox.receive().code)).ok()).session!!
                val restoredBundle = AuthJson.json.decodeFromString<KeyBundleReply>(api.raw("GET","/v1/account/keys",token=emailSession.accessToken).ok())
                assertEquals(keyReply,restoredBundle)
                val localCiphertext = alice.enrollment.vaultKey.sealSnapshot("public cross-client data".toByteArray(),1,1)
                RecoveryKey.parse(alice.enrollment.recoveryKey.export()).use { recovery -> recovery.unlock(restoredBundle.bundle).use { recovered ->
                    assertContentEquals("public cross-client data".toByteArray(),recovered.openSnapshot(localCiphertext,1,1))
                } }
                val updated = AuthJson.json.decodeFromString<AccountInfo>(api.json("PATCH","/v1/account/nickname",NicknameRequest("Alice 新昵称"),emailSession.accessToken).ok())
                assertEquals("Alice 新昵称",updated.nickname)
                AccountKeys.changePassword(restoredBundle.bundle,alice.enrollment.vaultKey,"updated public HTTP password 2026".toCharArray()).use { changed ->
                    val request = alice.enrollment.vaultKey.managementProof().use { proof -> proof.useBytes { management -> changed.authentication.useBytes {
                        PasswordChangeRequest(restoredBundle.revision,changed.bundle,WireBytes.encode(it),WireBytes.encode(management))
                    } } }
                    assertEquals(400,api.json("POST","/v1/account/password",request.copy(bundle=request.bundle.copy(scope=bob.session.account.scope)),emailSession.accessToken).statusCode())
                    val changedSession = AuthJson.json.decodeFromString<SessionReply>(api.json("POST","/v1/account/password",request,emailSession.accessToken).ok())
                    assertEquals(2L,changedSession.account.keyRevision)
                    assertEquals(401,api.raw("GET","/v1/account",token=passwordSession.accessToken).statusCode())
                    assertEquals(401,api.json("POST","/v1/auth/refresh",RefreshRequest(emailSession.refreshToken)).statusCode())
                    val refreshed = AuthJson.json.decodeFromString<SessionReply>(api.json("POST","/v1/auth/refresh",RefreshRequest(changedSession.refreshToken)).ok())
                    api.raw("POST","/v1/auth/logout",token=refreshed.accessToken).ok()
                    assertEquals(401,api.raw("GET","/v1/account",token=refreshed.accessToken).statusCode())
                    // Other accounts are unaffected by password updates and session revocation.
                    assertEquals(bob.session.account,AuthJson.json.decodeFromString<AccountInfo>(api.raw("GET","/v1/account",token=bob.session.accessToken).ok()))
                }
            } }
        } }
    }

    @Test fun `HTTP bounds malformed bodies missing auth and concurrent code replay are enforced`() {
        ServiceFixture(directory).use { f -> XallorServer(f.service).use { server ->
            val api = ApiClient(server.start())
            assertEquals(401,api.raw("GET","/v1/account").statusCode())
            assertEquals(401,api.raw("GET","/v1/account",token="bad").statusCode())
            assertEquals(415,api.raw("POST","/v1/auth/parameters","{}".toByteArray(),contentType="text/plain").statusCode())
            for (body in listOf("{", "{\"email\":\"private-marker@example.test\",\"secret\":\"never-echo-me\"}","{\"email\":\"invalid\"}")) {
                val response = api.raw("POST","/v1/auth/parameters",body.toByteArray())
                assertEquals(400,response.statusCode()); assertFalse(response.body().contains("private-marker")); assertFalse(response.body().contains("never-echo-me"))
            }
            assertEquals(400,api.raw("POST","/v1/auth/parameters",byteArrayOf(0xc0.toByte(),0xaf.toByte())).statusCode())
            assertEquals(413,api.raw("POST","/v1/auth/parameters",ByteArray(XallorServer.MAX_BODY+1)).statusCode())
            assertEquals(413,api.raw("POST","/v1/auth/parameters",ByteArray(XallorServer.MAX_BODY+1),chunked=true).statusCode())
            val challenge = AuthJson.json.decodeFromString<ChallengeReply>(api.json("POST","/v1/auth/email/start",EmailStart("replay@example.test",EmailPurpose.REGISTER)).ok())
            val code = f.inbox.receive().code
            val results = race { api.json("POST","/v1/auth/email/verify",EmailVerify(challenge.challengeId,code)).statusCode() }.map { it.getOrThrow() }
            assertEquals(listOf(200,401),results.sorted())
            repeat(5) {
                api.json("POST","/v1/auth/email/start",EmailStart("limit@example.test",EmailPurpose.LOGIN)).ok(); f.inbox.receive()
            }
            val limited = api.json("POST","/v1/auth/email/start",EmailStart("limit@example.test",EmailPurpose.LOGIN))
            assertEquals(429,limited.statusCode()); assertTrue(limited.headers().firstValue("retry-after").isPresent)
            f.inbox.rejectData.set(true)
            assertEquals(503,api.json("POST","/v1/auth/email/start",EmailStart("reject@example.test",EmailPurpose.LOGIN)).statusCode())
            f.inbox.receive()
            f.store.close()
            assertEquals(503,api.raw("GET","/health").statusCode())
        } }
    }

    @Test fun `production server in separate JVM retains registration and session after process termination`() {
        SmtpInbox().use { inbox ->
            val secret = directory.resolve("server.secret")
            Files.write(secret,ByteArray(32) { (it+11).toByte() })
            val logs = mutableListOf<java.io.ByteArrayOutputStream>()
            fun stop(process: Process, reader: Thread) {
                process.destroyForcibly()
                assertTrue(process.waitFor(10,TimeUnit.SECONDS))
                reader.join(5_000)
                assertFalse(reader.isAlive,"Child output reader must finish after process termination")
                process.outputStream.close()
            }
            val executable = Path.of(System.getProperty("java.home"),"bin",if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java").toString()
            val productionDb = directory.resolve("production.db")
            val backupDb = directory.resolve("backup.db")
            val restoredDb = directory.resolve("restored.db")
            fun maintenance(operation: String, source: Path, destination: Path, success: Boolean = true) {
                val process = ProcessBuilder(executable,"-Xmx256m","-cp",System.getProperty("xallor.server.classpath"),
                    "com.xallor.server.ServerMainKt",operation,source.toString(),destination.toString(),secret.toString())
                    .redirectErrorStream(true).start()
                try {
                    assertTrue(process.waitFor(20,TimeUnit.SECONDS),"Maintenance process must finish")
                    val output = process.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                    assertEquals(if (success) 0 else 2,process.exitValue(),"Unexpected maintenance exit status")
                    assertFalse(output.contains("restart@example.test"))
                    assertFalse(output.contains(ServiceFixture.PASSWORD))
                } finally { if (process.isAlive) { process.destroyForcibly(); process.waitFor() } }
            }
            fun launch(database: Path = productionDb): Triple<Process,ApiClient,Thread> {
                val log = java.io.ByteArrayOutputStream().also(logs::add)
                val builder = ProcessBuilder(executable,"-Xmx256m","-cp",System.getProperty("xallor.server.classpath"),"com.xallor.server.ServerMainKt")
                    .redirectErrorStream(true)
                builder.environment().putAll(mapOf("XALLOR_DATABASE" to database.toString(),
                    "XALLOR_SERVER_SECRET_FILE" to secret.toString(),"XALLOR_SMTP_HOST" to "127.0.0.1",
                    "XALLOR_SMTP_PORT" to inbox.port.toString(),"XALLOR_ALLOW_LOCAL_SMTP" to "true", "XALLOR_SMTP_STARTTLS" to "false",
                    "XALLOR_PORT" to "0","XALLOR_BIND" to "127.0.0.1"))
                val process = builder.start()
                // Drain a pipe rather than a redirected file: Windows can retain the inherited
                // log handle briefly after waitFor, racing JUnit's temporary-directory cleanup.
                val reader = Thread({ process.inputStream.use { input ->
                    val chunk = ByteArray(1024)
                    while (true) {
                        val count = input.read(chunk)
                        if (count == -1) break
                        if (log.size()+count <= 65_536) log.write(chunk,0,count)
                    }
                } },"test-child-output").apply { isDaemon=true; start() }
                try {
                    repeat(200) {
                        if (!process.isAlive) error("Server process stopped before readiness")
                        val text = log.toString(Charsets.UTF_8)
                        val port = Regex("Xallor server ready on 127\\.0\\.0\\.1:([0-9]+)").find(text)?.groupValues?.get(1)?.toInt()
                        if (port != null) return Triple(process,ApiClient(port).also { it.raw("GET","/health").ok() },reader)
                        Thread.sleep(100)
                    }
                    error("Server readiness timeout")
                } catch (failure: Throwable) { stop(process,reader); throw failure }
            }
            val (first,api,firstReader) = launch()
            var user: TestAccount? = null
            try {
                user = register(api,inbox,"restart@example.test")
                maintenance("--backup",productionDb,backupDb)
                maintenance("--backup",productionDb,backupDb,success=false)
                maintenance("--restore",backupDb,restoredDb)
            }
            finally { stop(first,firstReader) }
            checkNotNull(user).use { account ->
                val (second,reopened,secondReader) = launch()
                try {
                    assertNotEquals(first.pid(),second.pid())
                    assertEquals(account.session.account,AuthJson.json.decodeFromString<AccountInfo>(reopened.raw("GET","/v1/account",token=account.session.accessToken).ok()))
                    val bundle = AuthJson.json.decodeFromString<KeyBundleReply>(reopened.raw("GET","/v1/account/keys",token=account.session.accessToken).ok())
                    assertEquals(account.enrollment.bundle,bundle.bundle)
                    account.enrollment.recoveryKey.unlock(bundle.bundle).close()
                    for (log in logs) {
                        val text = log.toString(Charsets.UTF_8)
                        assertFalse(text.contains(account.email)); assertFalse(text.contains(account.session.accessToken))
                        assertFalse(text.contains(ServiceFixture.PASSWORD))
                    }
                } finally { stop(second,secondReader) }
                val (third,restored,thirdReader) = launch(restoredDb)
                try {
                    assertEquals(401,restored.raw("GET","/v1/account",token=account.session.accessToken).statusCode())
                    account.enrollment.authentication.useBytes {
                        assertEquals(401,restored.json("POST","/v1/auth/password",PasswordLogin(account.email,WireBytes.encode(it))).statusCode())
                    }
                    val challenge = AuthJson.json.decodeFromString<ChallengeReply>(restored.json("POST","/v1/auth/email/start",EmailStart(account.email,EmailPurpose.LOGIN)).ok())
                    val session = AuthJson.json.decodeFromString<EmailVerified>(restored.json("POST","/v1/auth/email/verify",EmailVerify(challenge.challengeId,inbox.receive().code)).ok()).session!!
                    val bundle = AuthJson.json.decodeFromString<KeyBundleReply>(restored.raw("GET","/v1/account/keys",token=session.accessToken).ok())
                    assertEquals(account.enrollment.bundle,bundle.bundle)
                    account.enrollment.recoveryKey.unlock(bundle.bundle).close()
                } finally { stop(third,thirdReader) }
            }
        }
    }
}
