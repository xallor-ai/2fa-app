package com.xallor.server

import com.xallor.protocol.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Actual installed distribution/maintenance JVMs and real loopback SMTP/CIO/SQLite.
 * No operator environment, production accounts, public SMTP or OS scheduler is used. */
class ServerOperationsProcessTest {
    @TempDir lateinit var directory: Path
    private val distribution get() = Path.of(System.getProperty("xallor.server.distribution"))
    private val java get() = Path.of(System.getProperty("java.home"), "bin", if (windows()) "java.exe" else "java").toString()
    private val runtimeClasspath get() = distribution.resolve("lib").toString()+File.separator+"*"
    private fun windows() = System.getProperty("os.name").startsWith("Windows")
    private fun command(vararg args: String, expectedExit: Int = 0): String {
        val process = ProcessBuilder(args.toList()).redirectErrorStream(true).start()
        val bytes = ByteArrayOutputStream()
        val reader = Thread({ process.inputStream.use { it.copyTo(bytes) } }, "ops-command-output").apply { isDaemon=true; start() }
        try {
            assertTrue(process.waitFor(120, TimeUnit.SECONDS), "Owned operator command timed out")
            reader.join(5000); assertFalse(reader.isAlive)
            assertEquals(expectedExit, process.exitValue(), "Unexpected operator command status (output intentionally omitted)")
            return bytes.toString(Charsets.UTF_8)
        } finally {
            val descendants = process.toHandle().descendants().use { it.toList() }
            descendants.asReversed().forEach { it.destroyForcibly() }
            if (process.isAlive) process.destroyForcibly()
            process.waitFor(10, TimeUnit.SECONDS); reader.join(5000)
            assertFalse(process.isAlive); assertTrue(descendants.none { it.isAlive })
        }
    }
    private fun ops(operation: String, set: Path, database: Path?=null, secret: Path?=null, keep: Int?=null, success: Boolean=true): JsonObject {
        val args = mutableListOf(if (windows()) "python" else "python3", distribution.resolve("ops/server-backup.py").toString(),
            operation, "--directory", set.toString())
        database?.let { args += listOf("--database", it.toString()) }
        secret?.let { args += listOf("--secret-file", it.toString(), "--distribution", distribution.toString(), "--java-home", System.getProperty("java.home")) }
        keep?.let { args += listOf("--keep", it.toString()) }
        return Json.parseToJsonElement(command(*args.toTypedArray(), expectedExit=if(success) 0 else 1).trim()).jsonObject
            .also { assertEquals(success,it.getValue("passed").jsonPrimitive.boolean) }
    }
    private fun restore(source: Path, target: Path, secret: Path) {
        command(java, "-Xmx256m", "-cp", runtimeClasspath, "com.xallor.server.ServerMainKt",
            "--restore", source.toString(), target.toString(), secret.toString())
    }
    private inner class MainProcess(database: Path, secret: Path, smtp: Int): AutoCloseable {
        private val log = ByteArrayOutputStream()
        val process = ProcessBuilder(java, "-Xmx256m", "-cp", runtimeClasspath, "com.xallor.server.ServerMainKt")
            .redirectErrorStream(true).apply {
                environment().putAll(mapOf("XALLOR_DATABASE" to database.toString(), "XALLOR_SERVER_SECRET_FILE" to secret.toString(),
                    "XALLOR_SMTP_HOST" to "127.0.0.1", "XALLOR_SMTP_PORT" to smtp.toString(), "XALLOR_SMTP_STARTTLS" to "false",
                    "XALLOR_ALLOW_LOCAL_SMTP" to "true", "XALLOR_BIND" to "127.0.0.1", "XALLOR_PORT" to "0"))
            }.start()
        private val reader = Thread({ process.inputStream.use { input ->
            val buffer = ByteArray(2048)
            while (true) { val n=input.read(buffer); if(n<0) break; if(log.size()+n<262144) log.write(buffer,0,n) }
        } }, "ops-main-output").apply { isDaemon=true; start() }
        fun ready(): ApiClient {
            repeat(300) {
                assertTrue(process.isAlive, "Production process exited before ready")
                Regex("Xallor server ready on 127\\.0\\.0\\.1:([0-9]+)").find(log.toString(Charsets.UTF_8))?.let {
                    return ApiClient(it.groupValues[1].toInt()).also { api -> api.raw("GET", "/health").ok() }
                }
                Thread.sleep(100)
            }
            error("Production process readiness timed out")
        }
        override fun close() {
            if(process.isAlive) process.destroyForcibly()
            assertTrue(process.waitFor(10,TimeUnit.SECONDS)); reader.join(5000); assertFalse(reader.isAlive)
        }
    }
    private fun proof(user: TestAccount) = user.enrollment.vaultKey.managementProof().use { it.useBytes(WireBytes::encode) }
    private fun write(user: TestAccount, head: SyncHead, text: String) = SyncWrite(head.version,UUID.randomUUID().toString(),
        SyncPayload.encode(user.enrollment.vaultKey.sealSnapshot(text.toByteArray(),head.version.epoch,head.version.revision+1)))

    @Test fun `shipped scheduler entry backs up live WAL retains verified pairs and restored process decrypts prior snapshot`() {
        SmtpInbox().use { inbox ->
            val secret=directory.resolve("public.secret"); Files.write(secret,ByteArray(32) { (it+41).toByte() })
            val database=directory.resolve("live.db")
            val set=Files.createDirectory(directory.resolve("backup set & literal"))
            val retained=directory.resolve("retained-checkpoint.db")
            val restored=directory.resolve("restored.db")
            MainProcess(database,secret,inbox.port).use { original ->
                val api=original.ready()
                register(api,inbox,"backup-drill@example.test").use { user ->
                    val token=user.session.accessToken
                    var head=AuthJson.json.decodeFromString<SyncHead>(api.raw("GET","/v1/sync/head",token=token).ok())
                    head=AuthJson.json.decodeFromString(api.json("POST","/v1/sync/authorize",SyncAuthorize(head.version.generation,head.version.epoch,proof(user)),token).ok())
                    val saved=AuthJson.json.decodeFromString<SyncReceipt>(api.json("PUT","/v1/sync/snapshot",write(user,head,"public checkpoint before backup"),token).ok()).head
                    val challenge=AuthJson.json.decodeFromString<ChallengeReply>(api.json("POST","/v1/auth/email/start",EmailStart(user.email,EmailPurpose.LOGIN)).ok())
                    val oldCode=inbox.receive().code
                    ops("init",set,database)
                    DriverManager.getConnection("jdbc:sqlite:$database").use { keeper ->
                        keeper.createStatement().use { it.execute("PRAGMA wal_autocheckpoint=0") }
                        keeper.autoCommit=false
                        keeper.createStatement().use { it.executeQuery("SELECT count(*) FROM accounts").use { row -> assertTrue(row.next()) } }
                        api.json("PATCH","/v1/account/nickname",NicknameRequest("Snapshot nickname"),token).ok()
                        assertTrue(Files.size(Path.of("$database-wal"))>0)
                        val first=ops("backup",set,database,secret,2)
                        Files.copy(set.resolve(first.getValue("backup").jsonPrimitive.content),retained)
                        api.json("PATCH","/v1/account/nickname",NicknameRequest("After checkpoint"),token).ok()
                        api.json("PUT","/v1/sync/snapshot",write(user,saved,"newer live content"),token).ok()
                        ops("backup",set,database,secret,2); ops("backup",set,database,secret,2)
                        assertFalse(Files.exists(set.resolve(first.getValue("backup").jsonPrimitive.content)))
                        assertEquals(2,ops("verify",set).getValue("verified").jsonPrimitive.int)
                        val wrongSecret=directory.resolve("public-wrong.secret"); Files.write(wrongSecret,ByteArray(32) { 99 })
                        val rejected=ops("backup",set,database,wrongSecret,1,success=false)
                        assertFalse(rejected.getValue("backupCommitted").jsonPrimitive.boolean)
                        assertEquals(2,ops("verify",set).getValue("verified").jsonPrimitive.int)
                    }
                    assertEquals("After checkpoint",AuthJson.json.decodeFromString<AccountInfo>(api.raw("GET","/v1/account",token=token).ok()).nickname)
                    // Positive controls on the source: neither old code nor password
                    // was already unusable before testing the restored copy.
                    assertTrue(System.currentTimeMillis()<challenge.expiresAt)
                    api.json("POST","/v1/auth/email/verify",EmailVerify(challenge.challengeId,oldCode)).ok()
                    user.enrollment.authentication.useBytes { api.json("POST","/v1/auth/password",PasswordLogin(user.email,WireBytes.encode(it))).ok() }
                    restore(retained,restored,secret)
                    MainProcess(restored,secret,inbox.port).use { replacement ->
                        assertNotEquals(original.process.pid(),replacement.process.pid())
                        val recovered=replacement.ready()
                        assertTrue(System.currentTimeMillis()<challenge.expiresAt)
                        assertTrue(System.currentTimeMillis()<user.session.expiresAt)
                        assertEquals(401,recovered.raw("GET","/v1/account",token=token).statusCode())
                        assertEquals(401,recovered.json("POST","/v1/auth/refresh",RefreshRequest(user.session.refreshToken)).statusCode())
                        assertEquals(401,recovered.json("POST","/v1/auth/email/verify",EmailVerify(challenge.challengeId,oldCode)).statusCode())
                        user.enrollment.authentication.useBytes { assertEquals(401,recovered.json("POST","/v1/auth/password",PasswordLogin(user.email,WireBytes.encode(it))).statusCode()) }
                        val fresh=AuthJson.json.decodeFromString<ChallengeReply>(recovered.json("POST","/v1/auth/email/start",EmailStart(user.email,EmailPurpose.LOGIN)).ok())
                        val session=AuthJson.json.decodeFromString<EmailVerified>(recovered.json("POST","/v1/auth/email/verify",EmailVerify(fresh.challengeId,inbox.receive().code)).ok()).session!!
                        assertEquals("Snapshot nickname",session.account.nickname)
                        assertEquals(user.enrollment.bundle,AuthJson.json.decodeFromString<KeyBundleReply>(recovered.raw("GET","/v1/account/keys",token=session.accessToken).ok()).bundle)
                        val snapshot=AuthJson.json.decodeFromString<SyncSnapshot>(recovered.raw("GET","/v1/sync/snapshot",token=session.accessToken).ok())
                        assertNotEquals(saved.version.generation,snapshot.head.version.generation)
                        assertEquals(saved.version.epoch,snapshot.head.version.epoch); assertEquals(saved.version.revision,snapshot.head.version.revision)
                        assertTrue(snapshot.head.requiresConfirmation)
                        user.enrollment.recoveryKey.unlock(user.enrollment.bundle).use { root ->
                            val plain=root.openSnapshot(SyncPayload.decode(snapshot.ciphertext!!),saved.version.epoch,saved.version.revision)
                            try { assertContentEquals("public checkpoint before backup".toByteArray(),plain) } finally { plain.fill(0) }
                        }
                        assertEquals(409,recovered.json("PUT","/v1/sync/snapshot",write(user,saved,"old generation write"),session.accessToken).statusCode())
                        val confirmation=SyncAuthorize(snapshot.head.version.generation,snapshot.head.version.epoch,proof(user))
                        assertEquals(409,recovered.json("POST","/v1/sync/authorize",confirmation,session.accessToken).statusCode())
                        val allowed=AuthJson.json.decodeFromString<SyncHead>(recovered.json("POST","/v1/sync/authorize",confirmation.copy(recreate=true),session.accessToken).ok())
                        recovered.json("PUT","/v1/sync/snapshot",write(user,allowed,"explicit restored write"),session.accessToken).ok()
                    }
                    assertEquals(2L,AuthJson.json.decodeFromString<SyncHead>(api.raw("GET","/v1/sync/head",token=token).ok()).version.revision)
                }
            }
        }
    }

    @Test fun `installed backup preserves a v1 fixture and production startup migrates it without losing account keys or session`() {
        SmtpInbox().use { inbox ->
            val secret=directory.resolve("public.secret"); Files.write(secret,ByteArray(32) { (it+13).toByte() })
            val database=directory.resolve("legacy.db")
            val user=MainProcess(database,secret,inbox.port).use { original -> register(original.ready(),inbox,"upgrade-drill@example.test") }
            user.use {
                DriverManager.getConnection("jdbc:sqlite:$database").use { db ->
                    for(table in listOf("sync_receipts","sync_authorizations","sync_families","sync_vaults")) db.update("DROP TABLE $table")
                    db.update("PRAGMA user_version=1")
                }
                val set=Files.createDirectory(directory.resolve("legacy backups")); ops("init",set,database)
                val first=ops("backup",set,database,secret)
                val archived=set.resolve(first.getValue("backup").jsonPrimitive.content)
                val before=Files.readAllBytes(archived)
                MainProcess(database,secret,inbox.port).use { upgraded ->
                    val api=upgraded.ready(); val token=user.session.accessToken
                    assertEquals(user.session.account,AuthJson.json.decodeFromString<AccountInfo>(api.raw("GET","/v1/account",token=token).ok()))
                    assertEquals(user.enrollment.bundle,AuthJson.json.decodeFromString<KeyBundleReply>(api.raw("GET","/v1/account/keys",token=token).ok()).bundle)
                    val head=AuthJson.json.decodeFromString<SyncHead>(api.raw("GET","/v1/sync/head",token=token).ok())
                    assertEquals(0L,head.version.revision)
                    val allowed=AuthJson.json.decodeFromString<SyncHead>(api.json("POST","/v1/sync/authorize",SyncAuthorize(head.version.generation,head.version.epoch,proof(user)),token).ok())
                    api.json("PUT","/v1/sync/snapshot",write(user,allowed,"after migration"),token).ok()
                    ops("backup",set,database,secret)
                    assertEquals(2,ops("verify",set).getValue("verified").jsonPrimitive.int)
                }
                assertContentEquals(before,Files.readAllBytes(archived))
                DriverManager.getConnection("jdbc:sqlite:$archived").use { db -> assertEquals(1,db.one("PRAGMA user_version") { it.getInt(1) }) }
                DriverManager.getConnection("jdbc:sqlite:$database").use { db -> assertEquals(2,db.one("PRAGMA user_version") { it.getInt(1) }) }
            }
        }
    }
}
