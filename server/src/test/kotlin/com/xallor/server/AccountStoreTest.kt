package com.xallor.server

import com.xallor.account.AccountKeys
import com.xallor.protocol.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.*

class AccountStoreTest {
    @TempDir lateinit var directory: Path
    private val randomMaterial get() = WireBytes.encode(ByteArray(32) { 0x5a })
    private fun sql(db: Path, command: String) = DriverManager.getConnection("jdbc:sqlite:${db.toAbsolutePath()}").use {
        it.createStatement().use { statement -> statement.execute(command) }
    }

    @Test fun `registration creates encrypted key bundle and independent sessions survive database reopen`() {
        ServiceFixture(directory).use { f -> f.register("  Alex@Example.Test  ").use { user ->
            val session = user.session
            assertEquals("alex@example.test",session.account.email)
            assertEquals(1L,session.account.keyRevision)
            assertEquals(user.enrollment.bundle,f.store.keys(session.accessToken,f.clock.get()).bundle)
            assertTrue(f.store.healthy())
            val params = f.service.parameters(ParametersRequest("alex@example.test"),"ip")
            AccountKeys.derivePassword(params.scope,params.password,ServiceFixture.PASSWORD.toCharArray()).use { keys ->
                keys.authenticationMaterial().use { auth -> auth.useBytes {
                    val second = f.service.passwordLogin(PasswordLogin("alex@example.test",WireBytes.encode(it)),"ip")
                    assertNotEquals(session.accessToken,second.accessToken)
                    f.store.logout(session.accessToken,f.clock.get())
                    status(401) { f.store.account(session.accessToken,f.clock.get()) }
                    status(401) { f.store.refresh(session.refreshToken,f.clock.get()) }
                    assertEquals("新昵称",f.store.nickname(second.accessToken," 新昵称 ",f.clock.get()).nickname)
                    AccountStore(f.database,f.secrets).use { reopened ->
                        assertEquals("新昵称",reopened.account(second.accessToken,f.clock.get()).nickname)
                        assertEquals(user.enrollment.bundle,reopened.keys(second.accessToken,f.clock.get()).bundle)
                    }
                } }
            }
            // Database has salted verifiers/ciphertexts, not reusable client auth or root management proof.
            DriverManager.getConnection("jdbc:sqlite:${f.database}").use { db -> db.createStatement().use { statement ->
                statement.executeQuery("SELECT auth_salt,auth_hash,management_hash,key_bundle FROM accounts").use { rows ->
                    assertTrue(rows.next()); assertEquals(32,rows.getBytes(1).size)
                    user.enrollment.authentication.useBytes { assertFalse(it.contentEquals(rows.getBytes(2))) }
                    user.enrollment.vaultKey.managementProof().use { proof -> proof.useBytes { assertFalse(it.contentEquals(rows.getBytes(3))) } }
                    assertEquals(user.enrollment.bundle,AccountKeyCodec.decode(rows.getString(4).toByteArray()))
                }
            } }
        } }
        ServerSecrets(ByteArray(32)).use { wrong -> assertFailsWith<IllegalStateException> { AccountStore(directory.resolve("accounts.db"),wrong) } }
    }

    @Test fun `email code attempt cap expiry replacement and ownership gated disclosure`() {
        ServiceFixture(directory).use { f ->
            fun code(purpose: EmailPurpose = EmailPurpose.REGISTER): Pair<ChallengeReply,String> {
                val c = f.service.startEmail(EmailStart("owner@example.test",purpose),"ip")
                return c to f.inbox.receive().code
            }
            val (first,correct) = code()
            val wrong = if (correct == "000000") "000001" else "000000"
            repeat(5) { status(401) { f.service.verifyEmail(EmailVerify(first.challengeId,wrong)) } }
            status(401) { f.service.verifyEmail(EmailVerify(first.challengeId,correct)) }
            val (replaced,old) = code()
            val (current,new) = code()
            status(401) { f.service.verifyEmail(EmailVerify(replaced.challengeId,old)) }
            f.clock.addAndGet(AccountStore.CODE_TTL)
            status(401) { f.service.verifyEmail(EmailVerify(current.challengeId,new)) }
            val (missing,loginCode) = code(EmailPurpose.LOGIN)
            status(404) { f.service.verifyEmail(EmailVerify(missing.challengeId,loginCode)) }
            status(401) { f.service.verifyEmail(EmailVerify(missing.challengeId,loginCode)) }
            status(401) { f.service.verifyEmail(EmailVerify(UUID.randomUUID().toString(),"123456")) }
            status(401) { f.service.verifyEmail(EmailVerify("invalid","1")) }
            val (valid,code) = code()
            val results = race { f.service.verifyEmail(EmailVerify(valid.challengeId,code)) }
            assertEquals(1,results.count { it.isSuccess })
            assertEquals(401,(results.single { it.isFailure }.exceptionOrNull() as ApiError).status)
            val grant = results.single { it.isSuccess }.getOrThrow().registration!!
            assertEquals(grant.scope,f.store.grantScope(grant.grant,f.clock.get()))
            f.clock.addAndGet(AccountStore.GRANT_TTL)
            status(401) { f.store.grantScope(grant.grant,f.clock.get()) }
        }
    }

    @Test fun `parallel registration consumes one grant and rolls back failed SQL`() {
        ServiceFixture(directory).use { f ->
            val challenge = f.service.startEmail(EmailStart("race@example.test",EmailPurpose.REGISTER),"ip")
            val grant = f.service.verifyEmail(EmailVerify(challenge.challengeId,f.inbox.receive().code)).registration!!
            AccountKeys.enroll(grant.scope,ServiceFixture.PASSWORD.toCharArray()).use { enrollment ->
                val request = enrollment.vaultKey.managementProof().use { proof -> proof.useBytes { management -> enrollment.authentication.useBytes {
                    RegisterRequest(grant.grant,"Race",enrollment.bundle,WireBytes.encode(it),WireBytes.encode(management))
                } } }
                status(401) { f.service.register(request.copy(bundle=request.bundle.copy(scope=AccountScope(UUID.randomUUID().toString(),UUID.randomUUID().toString())))) }
                status(401) { f.service.register(request.copy(managementProof="bad")) }
                sql(f.database,"CREATE TRIGGER fail_registration BEFORE INSERT ON families BEGIN SELECT RAISE(ABORT,'injected'); END")
                assertFailsWith<java.sql.SQLException> { f.service.register(request) }
                assertNull(f.store.accountForLogin("race@example.test"))
                assertEquals(grant.scope,f.store.grantScope(grant.grant,f.clock.get()))
                sql(f.database,"DROP TRIGGER fail_registration")
                val attempts = race { f.service.register(request) }
                assertEquals(1,attempts.count { it.isSuccess })
                val winner = attempts.single { it.isSuccess }.getOrThrow()
                status(401) { f.service.register(request) }
                assertEquals(grant.scope,winner.account.scope)
                val duplicate = f.service.startEmail(EmailStart("race@example.test",EmailPurpose.REGISTER),"ip")
                val code = f.inbox.receive().code
                status(409) { f.service.verifyEmail(EmailVerify(duplicate.challengeId,code)) }
                status(401) { f.service.verifyEmail(EmailVerify(duplicate.challengeId,code)) }
            }
        }
    }

    @Test fun `refresh rotation detects concurrent replay and expiry does not refresh recent auth`() {
        ServiceFixture(directory).use { f -> f.register().use { user ->
            val first = user.session
            f.clock.addAndGet(AccountStore.ACCESS_TTL)
            status(401) { f.store.account(first.accessToken,f.clock.get()) }
            val rotated = f.service.refresh(RefreshRequest(first.refreshToken),"ip")
            assertEquals(first.refreshExpiresAt,rotated.refreshExpiresAt)
            assertEquals(first.account,f.store.account(rotated.accessToken,f.clock.get()))
            val attempts = race { f.store.refresh(rotated.refreshToken,f.clock.get()) }
            assertEquals(1,attempts.count { it.isSuccess })
            val raceWinner = attempts.single { it.isSuccess }.getOrThrow()
            status(401) { f.store.account(raceWinner.accessToken,f.clock.get()) }
            status(401) { f.store.refresh(raceWinner.refreshToken,f.clock.get()) }
            val emailSession = f.emailLogin(user.email)
            assertEquals(user.session.account,f.store.account(emailSession.accessToken,f.clock.get()))
            f.clock.set(emailSession.refreshExpiresAt)
            status(401) { f.store.refresh(emailSession.refreshToken,f.clock.get()) }
        } }
    }

    @Test fun `password change is atomic requires root proof and revokes old sessions and stale login work`() {
        ServiceFixture(directory).use { f -> f.register().use { user ->
            val old = f.store.accountForLogin(user.email)!!
            AccountKeys.changePassword(user.enrollment.bundle,user.enrollment.vaultKey,"new public service password 2026".toCharArray()).use { change ->
                val request = user.enrollment.vaultKey.managementProof().use { proof -> proof.useBytes { management -> change.authentication.useBytes {
                    PasswordChangeRequest(1,change.bundle,WireBytes.encode(it),WireBytes.encode(management))
                } } }
                status(401) { f.service.changePassword(user.session.accessToken,request.copy(managementProof=randomMaterial)) }
                status(409) { f.service.changePassword(user.session.accessToken,request.copy(expectedRevision=2)) }
                status(400) { f.service.changePassword(user.session.accessToken,request.copy(bundle=user.enrollment.bundle)) }
                status(400) { f.service.changePassword(user.session.accessToken,request.copy(bundle=request.bundle.copy(recoveryId=UUID.randomUUID().toString()))) }
                sql(f.database,"CREATE TRIGGER fail_change BEFORE DELETE ON families BEGIN SELECT RAISE(ABORT,'injected'); END")
                assertFailsWith<java.sql.SQLException> { f.service.changePassword(user.session.accessToken,request) }
                assertEquals(user.enrollment.bundle,f.store.keys(user.session.accessToken,f.clock.get()).bundle)
                assertEquals(1L,f.store.account(user.session.accessToken,f.clock.get()).keyRevision)
                sql(f.database,"DROP TRIGGER fail_change")
                val changed = f.service.changePassword(user.session.accessToken,request)
                assertEquals(2L,changed.account.keyRevision)
                status(401) { f.store.account(user.session.accessToken,f.clock.get()) }
                status(401) { f.store.refresh(user.session.refreshToken,f.clock.get()) }
                status(401) { f.store.login(old.info.scope.accountId,old.authVersion,f.clock.get()) }
                user.enrollment.authentication.useBytes { status(401) { f.service.passwordLogin(PasswordLogin(user.email,WireBytes.encode(it)),"ip") } }
                val current = f.service.passwordLogin(PasswordLogin(user.email,request.authentication),"ip")
                assertEquals(change.bundle,f.store.keys(current.accessToken,f.clock.get()).bundle)
                user.enrollment.recoveryKey.unlock(change.bundle).use { root ->
                    val cipher = root.sealSnapshot("public payload".toByteArray(),1,1)
                    assertContentEquals("public payload".toByteArray(),user.enrollment.vaultKey.openSnapshot(cipher,1,1))
                }
                f.clock.addAndGet(AccountStore.GRANT_TTL)
                val refreshed = f.store.refresh(current.refreshToken,f.clock.get())
                status(403) { f.service.changePassword(refreshed.accessToken,request.copy(expectedRevision=2)) }
            }
        } }
    }

    @Test fun `rate limits persist across reopen and backward clocks fail closed`() {
        ServiceFixture(directory).use { f ->
            val fake = f.service.parameters(ParametersRequest("nobody@example.test"),"ip")
            assertEquals(fake,f.service.parameters(ParametersRequest("NOBODY@example.test"),"ip"))
            assertEquals(fake,f.secrets.parameters("nobody@example.test"))
            val key = Limit("unit-bucket",2,60_000)
            repeat(2) { f.store.limit(listOf(key),f.clock.get()) }
            AccountStore(f.database,f.secrets).use { reopened -> status(429) { reopened.limit(listOf(key),f.clock.get()) } }
            f.clock.addAndGet(-1000)
            status(429) { f.store.limit(listOf(key),f.clock.get()) }
            f.clock.addAndGet(61_000)
            f.store.limit(listOf(key),f.clock.get())
            repeat(10) { status(401) { f.service.passwordLogin(PasswordLogin("nobody@example.test",randomMaterial),"ip") } }
            status(429) { f.service.passwordLogin(PasswordLogin("nobody@example.test",randomMaterial),"ip") }
            repeat(5) { f.service.startEmail(EmailStart("limit@example.test",EmailPurpose.REGISTER),"ip"); f.inbox.receive() }
            status(429) { f.service.startEmail(EmailStart("limit@example.test",EmailPurpose.REGISTER),"ip") }
            f.clock.addAndGet(AccountStore.DAY+1)
            f.service.startEmail(EmailStart("limit@example.test",EmailPurpose.REGISTER),"ip"); f.inbox.receive()
            repeat(120) { f.service.admit("same-ip") }
            status(429) { f.service.admit("same-ip") }
        }
    }

    @Test fun `mail rejection cannot yield a valid code and normal recovery is possible`() {
        ServiceFixture(directory).use { f ->
            f.inbox.rejectData.set(true)
            status(503) { f.service.startEmail(EmailStart("mail@example.test",EmailPurpose.REGISTER),"ip") }
            val rejected = f.inbox.receive()
            val id = DriverManager.getConnection("jdbc:sqlite:${f.database}").use { db -> db.createStatement().use { s ->
                s.executeQuery("SELECT id FROM challenges").use { r -> assertTrue(r.next()); r.getString(1) }
            } }
            status(401) { f.service.verifyEmail(EmailVerify(id,rejected.code)) }
            f.inbox.rejectData.set(false)
            f.register("mail@example.test").use { assertEquals("mail@example.test",it.session.account.email) }
        }
    }

    @Test fun `session quotas cleanup and schema and lifecycle safeguards use real database`() {
        ServiceFixture(directory).use { f -> f.register().use { user ->
            var newest = user.session
            repeat(20) { f.clock.incrementAndGet(); newest = f.store.login(user.session.account.scope.accountId,1,f.clock.get()) }
            status(401) { f.store.account(user.session.accessToken,f.clock.get()) }
            assertEquals(user.session.account,f.store.account(newest.accessToken,f.clock.get()))
            sql(f.database,"WITH RECURSIVE x(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM x WHERE n<1024) INSERT INTO refresh_tokens SELECT randomblob(32),(SELECT family_id FROM refresh_tokens ORDER BY rowid DESC LIMIT 1),1 FROM x")
            status(401) { f.store.refresh(newest.refreshToken,f.clock.get()) }
            val logged = f.store.login(user.session.account.scope.accountId,1,f.clock.get())
            f.clock.addAndGet(-1)
            status(401) { f.store.account(logged.accessToken,f.clock.get()) }
            status(401) { f.store.refresh(logged.refreshToken,f.clock.get()) }
            f.clock.addAndGet(AccountStore.FAMILY_TTL+2)
            f.store.login(user.session.account.scope.accountId,1,f.clock.get())
        } }
        val future = directory.resolve("future.db")
        sql(future,"PRAGMA user_version=99")
        ServerSecrets(ByteArray(32)).use { secrets -> assertFailsWith<IllegalArgumentException> { AccountStore(future,secrets) } }
        ServerSecrets(ByteArray(32)).use { secrets ->
            val store = AccountStore(directory.resolve("closed.db"),secrets)
            store.close(); store.close()
            assertFailsWith<IllegalStateException> { store.healthy() }
        }
    }
}
