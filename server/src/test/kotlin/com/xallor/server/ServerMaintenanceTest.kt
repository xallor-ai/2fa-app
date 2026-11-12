package com.xallor.server

import com.xallor.protocol.*
import com.xallor.account.AccountKeys
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.test.*

class ServerMaintenanceTest {
    @TempDir lateinit var directory: Path

    @Test fun `online WAL snapshot restores account keys but never resurrects old sessions or codes`() {
        ServiceFixture(directory).use { f -> f.register().use { user ->
            val keyFile = directory.resolve("server.secret")
            Files.write(keyFile,f.rawSecret)
            val backup = directory.resolve("backup.db")
            val restore = directory.resolve("restored.db")
            val challenge = f.service.startEmail(EmailStart(user.email,EmailPurpose.LOGIN),"backup-test")
            val code = f.inbox.receive().code
            DriverManager.getConnection("jdbc:sqlite:${f.database}").use { keeper ->
                keeper.createStatement().use { it.execute("PRAGMA wal_autocheckpoint=0") }
                keeper.autoCommit=false
                keeper.createStatement().use { it.executeQuery("SELECT count(*) FROM accounts").use { rows -> assertTrue(rows.next()) } }
                f.store.nickname(user.session.accessToken,"Before backup",f.clock.get())
                assertTrue(Files.size(Path.of("${f.database}-wal"))>0,"Exercise committed WAL content, not just a closed file copy")
                ServerMaintenance.execute(arrayOf("--backup",f.database.toString(),backup.toString(),keyFile.toString()))
                f.store.nickname(user.session.accessToken,"After backup",f.clock.get())
                assertEquals("After backup",f.store.account(user.session.accessToken,f.clock.get()).nickname)
            }
            ServerMaintenance.execute(arrayOf("--restore",backup.toString(),restore.toString(),keyFile.toString()))
            AccountStore(restore,f.secrets).use { restored ->
                status(401) { restored.account(user.session.accessToken,f.clock.get()) }
                status(401) { restored.refresh(user.session.refreshToken,f.clock.get()) }
                status(401) { restored.verifyCode(challenge.challengeId,code,f.clock.get()) }
                val service = AccountService(restored,f.secrets,f.inbox.sender,f.clock::get)
                user.enrollment.authentication.useBytes {
                    status(401) { service.passwordLogin(PasswordLogin(user.email,WireBytes.encode(it)),"restore-test") }
                }
                val fresh = service.startEmail(EmailStart(user.email,EmailPurpose.LOGIN),"restore-test")
                val logged = service.verifyEmail(EmailVerify(fresh.challengeId,f.inbox.receive().code)).session!!
                assertEquals("Before backup",logged.account.nickname)
                val keys = restored.keys(logged.accessToken,f.clock.get())
                assertEquals(user.enrollment.bundle,keys.bundle)
                user.enrollment.recoveryKey.unlock(keys.bundle).use { root ->
                    AccountKeys.changePassword(keys.bundle,root,"public restored password 2026".toCharArray()).use { proposal ->
                        val changed = proposal.authentication.useBytes { auth -> root.managementProof().use { proof -> proof.useBytes {
                            service.changePassword(logged.accessToken,PasswordChangeRequest(keys.revision,proposal.bundle,WireBytes.encode(auth),WireBytes.encode(it)))
                        } } }
                        assertEquals(keys.revision+1,changed.account.keyRevision)
                        proposal.authentication.useBytes {
                            assertEquals(changed.account,service.passwordLogin(PasswordLogin(user.email,WireBytes.encode(it)),"restore-test").account)
                        }
                    }
                }
            }
            assertEquals("After backup",f.store.account(user.session.accessToken,f.clock.get()).nickname)
            AccountStore(backup,f.secrets).use { originalBackup ->
                assertEquals("Before backup",originalBackup.account(user.session.accessToken,f.clock.get()).nickname)
            }
        } }
    }

    @Test fun `bad backups secrets paths or versions never overwrite an existing database`() {
        ServiceFixture(directory).use { f ->
            val existing = directory.resolve("existing.db")
            Files.write(existing,byteArrayOf(1,2,3))
            assertFailsWith<IllegalArgumentException> { ServerMaintenance.snapshot(f.database,existing,f.secrets) }
            assertContentEquals(byteArrayOf(1,2,3),Files.readAllBytes(existing))
            assertFailsWith<IllegalArgumentException> { ServerMaintenance.snapshot(f.database,f.database,f.secrets) }
            val target = directory.resolve("no-output.db")
            ServerSecrets(ByteArray(32)).use { wrong ->
                assertFailsWith<IllegalStateException> { ServerMaintenance.snapshot(f.database,target,wrong) }
            }
            assertFalse(Files.exists(target))
            assertFails { ServerMaintenance.snapshot(existing,target,f.secrets) }
            assertFalse(Files.exists(target))
            assertFailsWith<IllegalArgumentException> { ServerMaintenance.snapshot(directory.resolve("missing.db"),target,f.secrets) }
            assertFailsWith<IllegalArgumentException> { ServerMaintenance.snapshot(f.database,directory.resolve("missing/target.db"),f.secrets) }
            val future = directory.resolve("future.db")
            DriverManager.getConnection("jdbc:sqlite:$future").use { db -> db.createStatement().use { it.execute("PRAGMA user_version=99") } }
            assertFailsWith<IllegalArgumentException> { ServerMaintenance.snapshot(future,target,f.secrets) }
            assertFailsWith<IllegalArgumentException> { ServerMaintenance.execute(arrayOf("--invalid")) }
            Files.write(directory.resolve("bad.secret"),ByteArray(31))
            assertFailsWith<IllegalArgumentException> { ServerMaintenance.execute(arrayOf("--backup",f.database.toString(),target.toString(),directory.resolve("bad.secret").toString())) }
            Files.list(directory).use { files -> assertFalse(files.anyMatch { it.fileName.toString().startsWith(".xallor-snapshot-") }) }
        }
    }
}
