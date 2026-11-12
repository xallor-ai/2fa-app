package com.xallor.protocol

import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlin.test.*

class AuthProtocolTest {
    @Test fun `email normalization has one identity and does not apply provider specific aliases`() {
        assertEquals("alice+work@example.com", AccountInput.email("  Alice+Work@EXAMPLE.com  "))
        assertEquals("alice@xn--bcher-kva.example", AccountInput.email("Alice@bücher.example"))
        assertNotEquals(AccountInput.email("a.lice@example.com"),AccountInput.email("alice@example.com"))
        assertNotEquals(AccountInput.email("alice+work@example.com"),AccountInput.email("alice@example.com"))
        val invalid = listOf("", "a", "missing-at", "a@@example.com", "@example.com", ".a@example.com",
            "a.@example.com", "a..b@example.com", "a b@example.com", "中@example.com", "a@localhost",
            "a@bad_domain.example", "a@-bad.example", "a@example.com.", "a@a..example", "a@${"b".repeat(64)}.example",
            "${"a".repeat(65)}@example.com", "a@${List(4) { "b".repeat(63) }.joinToString(".")}", "x".repeat(321))
        invalid.forEach { value ->
            val error = assertFailsWith<IllegalArgumentException> { AccountInput.email(value) }
            assertEquals("Invalid email",error.message)
        }
    }

    @Test fun `nicknames allow unicode but reject empty control oversized and malformed unicode`() {
        assertEquals("小王 🔑",AccountInput.nickname("  小王 🔑  "))
        assertEquals("a".repeat(64),AccountInput.nickname("a".repeat(64)))
        for (value in listOf("", "   ", "a\nb", "a\u0000b", "a".repeat(65), "\uD800", "\uDC00")) {
            assertEquals("Invalid nickname",assertFailsWith<IllegalArgumentException> { AccountInput.nickname(value) }.message)
        }
    }

    @Test fun `wire requests and replies preserve exact key scope and redact diagnostic strings`() {
        val scope = AccountScope("11111111-1111-4111-8111-111111111111","22222222-2222-4222-8222-222222222222")
        val bundle = AccountKeyBundle(scope,PasswordParameters(WireBytes.encode(ByteArray(32))),
            "33333333-3333-4333-8333-333333333333",WireBytes.encode(ByteArray(90)),WireBytes.encode(ByteArray(90)))
        val account = AccountInfo(scope,"private@example.test","Private name",1L)
        val session = SessionReply("private-access","private-refresh",123,456,account)
        val grant = RegistrationAccess("private-grant",scope,123)
        protectedRoundTrip(EmailStart(account.email,EmailPurpose.REGISTER))
        protectedRoundTrip(EmailStart(account.email,EmailPurpose.LOGIN))
        protectedRoundTrip(EmailVerify("public-id","123456"))
        protectedRoundTrip(grant)
        protectedRoundTrip(RegisterRequest(grant.grant,account.nickname,bundle,"private-auth","private-proof"))
        protectedRoundTrip(ParametersRequest(account.email))
        protectedRoundTrip(PasswordLogin(account.email,"private-auth"))
        protectedRoundTrip(RefreshRequest(session.refreshToken))
        protectedRoundTrip(account)
        protectedRoundTrip(session)
        protectedRoundTrip(EmailVerified(registration=grant))
        protectedRoundTrip(EmailVerified(session=session))
        protectedRoundTrip(NicknameRequest(account.nickname))
        protectedRoundTrip(KeyBundleReply(1L,bundle))
        protectedRoundTrip(PasswordChangeRequest(1L,bundle,"private-auth","private-proof"))
        roundTrip(ChallengeReply("public-id",123))
        roundTrip(LoginParameters(scope,bundle.password))
        roundTrip(ApiFailure("invalid_credentials"))
        roundTrip(ApiSuccess())
        assertFalse(AuthJson.json.encodeToString(EmailVerified(registration=grant)).contains("\"session\""))
        assertEquals("{\"ok\":true}",AuthJson.json.encodeToString(ApiSuccess()))
    }

    @Test fun `decoding rejects unknown fields purposes missing fields and invalid nested key profiles`() {
        for (value in listOf("{}", "null", "[]", "{\"email\":1}",
            "{\"email\":\"a@example.test\",\"unexpected\":true}")) {
            assertFails { AuthJson.json.decodeFromString<ParametersRequest>(value) }
        }
        assertFails { AuthJson.json.decodeFromString<EmailStart>("{\"email\":\"a@example.test\",\"purpose\":\"RESET\"}") }
        assertFails { AuthJson.json.decodeFromString<EmailVerify>("{\"challengeId\":\"x\"}") }
        assertFails { AuthJson.json.decodeFromString<LoginParameters>("{\"scope\":{\"accountId\":\"bad\",\"vaultId\":\"bad\"},\"password\":{\"salt\":\"bad\"}}") }
    }

    private inline fun <reified T> roundTrip(value: T) {
        assertEquals(value,AuthJson.json.decodeFromString<T>(AuthJson.json.encodeToString(value)))
    }
    private inline fun <reified T> protectedRoundTrip(value: T) {
        roundTrip(value)
        assertEquals("${T::class.simpleName}([REDACTED])",value.toString())
    }
}
