package com.xallor.server

import com.xallor.protocol.*
import java.util.UUID

class AccountService(val store: AccountStore, private val secrets: ServerSecrets, private val mail: MailSender,
    private val clock: () -> Long = System::currentTimeMillis) {
    private val hasher = CredentialHasher(secrets)
    private val dummy = hasher.create(secrets.token())
    fun now(): Long = clock().also { check(it in 0..(Long.MAX_VALUE-AccountStore.FAMILY_TTL)) { "Invalid server clock" } }
    private fun bucket(kind: String, value: String) = WireBytes.encode(secrets.keyed("limit:$kind:$value"))
    fun admit(ip: String) = store.limit(listOf(Limit(bucket("http","global"),600,60_000),Limit(bucket("http",ip),120,60_000)),now())

    fun startEmail(request: EmailStart, ip: String): ChallengeReply {
        val email = AccountInput.email(request.email)
        val now = now()
        store.limit(listOf(Limit(bucket("mail-address",email),5,900_000),Limit(bucket("mail-ip",ip),20,900_000),Limit(bucket("mail-global","global"),60,60_000)),now)
        val id = UUID.randomUUID().toString()
        val code = secrets.code()
        store.addChallenge(id,email,request.purpose,secrets.keyed("code:$id:${request.purpose.name}:$email:$code"),now)
        try { mail.sendCode(email,code,request.purpose) }
        catch (_: Exception) { store.delivered(id,false,now()); throw ApiError(503,"mail_unavailable") }
        store.delivered(id,true,now())
        return ChallengeReply(id,now+AccountStore.CODE_TTL)
    }
    fun verifyEmail(request: EmailVerify): EmailVerified {
        if (!runCatching { requireCanonicalId(request.challengeId) }.isSuccess || !request.code.matches(Regex("[0-9]{6}"))) invalid()
        return store.verifyCode(request.challengeId,request.code,now())
    }
    fun register(request: RegisterRequest): SessionReply {
        if (store.grantScope(request.grant,now()) != request.bundle.scope) invalid()
        AccountInput.nickname(request.nickname)
        secrets.hashToken(request.managementProof)
        val verifier = hasher.create(request.authentication)
        return store.register(request,verifier,now())
    }
    fun parameters(request: ParametersRequest, ip: String): LoginParameters {
        val email = AccountInput.email(request.email)
        store.limit(listOf(Limit(bucket("parameters",ip),60,60_000)),now())
        val account = store.accountForLogin(email)
        return account?.let { LoginParameters(it.info.scope,it.bundle.password) } ?: secrets.parameters(email)
    }
    fun passwordLogin(request: PasswordLogin, ip: String): SessionReply {
        val email = AccountInput.email(request.email)
        store.limit(listOf(Limit(bucket("password-email",email),10,60_000),Limit(bucket("password-ip",ip),30,60_000)),now())
        val account = store.accountForLogin(email)
        val correct = hasher.verify(request.authentication,account?.verifier ?: dummy)
        if (account == null || !correct) invalid()
        return store.login(account.info.scope.accountId,account.authVersion,now())
    }
    fun refresh(request: RefreshRequest, ip: String): SessionReply {
        store.limit(listOf(Limit(bucket("refresh",ip),60,60_000)),now())
        return store.refresh(request.refreshToken,now())
    }
    fun changePassword(access: String, request: PasswordChangeRequest): SessionReply {
        store.checkChange(access,request,now())
        return store.change(access,request,hasher.create(request.authentication),now())
    }
}
