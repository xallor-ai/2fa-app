package com.xallor.server

import com.xallor.account.AccountKeys
import com.xallor.client.AccountClient
import com.xallor.client.AccountClientException
import com.xallor.client.AccountEndpoint
import com.xallor.protocol.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.*

/** The same production transport is usable by Android; real CIO/SQLite/SMTP integration. */
class AccountClientIntegrationTest {
    @TempDir lateinit var directory: Path
    @Test fun `production client completes registration password email recovery changes and logout against real server`() {
        ServiceFixture(directory).use { f -> XallorServer(f.service).use { server ->
            AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${server.start()}")).use { api ->
                val email = "client@example.test"
                val challenge = api.startEmail(EmailStart(email,EmailPurpose.REGISTER)).execute()
                val grant = api.verifyEmail(EmailVerify(challenge.challengeId,f.inbox.receive().code)).execute().registration!!
                AccountKeys.enroll(grant.scope,ServiceFixture.PASSWORD.toCharArray()).use { enrollment ->
                    val registered = enrollment.authentication.useBytes { auth -> enrollment.vaultKey.managementProof().use { proof -> proof.useBytes {
                        api.register(RegisterRequest(grant.grant,"Client",enrollment.bundle,WireBytes.encode(auth),WireBytes.encode(it))).execute()
                    } } }
                    assertEquals("Client",api.account(registered.accessToken,grant.scope).execute().nickname)
                    val parameters = api.parameters(ParametersRequest(email)).execute()
                    val passwordSession = AccountKeys.derivePassword(parameters.scope,parameters.password,ServiceFixture.PASSWORD.toCharArray()).use { derived ->
                        val session = derived.authenticationMaterial().use { auth -> auth.useBytes { api.passwordLogin(PasswordLogin(email,WireBytes.encode(it)),parameters.scope).execute() } }
                        val bundle = api.keys(session.accessToken,session.account.scope).execute()
                        derived.unlock(bundle.bundle).use { root ->
                            val encrypted = enrollment.vaultKey.sealSnapshot("independent client".toByteArray(),1,1)
                            assertContentEquals("independent client".toByteArray(),root.openSnapshot(encrypted,1,1))
                        }
                        session
                    }
                    assertEquals("Renamed",api.nickname(passwordSession.accessToken,NicknameRequest("Renamed"),grant.scope).execute().nickname)
                    val mail = api.startEmail(EmailStart(email,EmailPurpose.LOGIN)).execute()
                    val emailSession = api.verifyEmail(EmailVerify(mail.challengeId,f.inbox.receive().code)).execute().session!!
                    val bundle = api.keys(emailSession.accessToken,grant.scope).execute()
                    enrollment.recoveryKey.unlock(bundle.bundle).use { root ->
                        AccountKeys.changePassword(bundle.bundle,root,"public new client password".toCharArray()).use { change ->
                            val changed = change.authentication.useBytes { auth -> root.managementProof().use { proof -> proof.useBytes {
                                api.changePassword(emailSession.accessToken,PasswordChangeRequest(bundle.revision,change.bundle,WireBytes.encode(auth),WireBytes.encode(it))).execute()
                            } } }
                            assertEquals(401,assertFailsWith<AccountClientException> { api.account(passwordSession.accessToken,grant.scope).execute() }.status)
                            val refreshed = api.refresh(RefreshRequest(changed.refreshToken),grant.scope).execute()
                            assertEquals(changed.account,api.account(refreshed.accessToken,grant.scope).execute())
                            api.logout(refreshed.accessToken).execute()
                            assertEquals(401,assertFailsWith<AccountClientException> { api.account(refreshed.accessToken,grant.scope).execute() }.status)
                        }
                    }
                }
            }
        } }
    }
}
