package com.xallor.client

import com.xallor.protocol.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import java.io.Closeable
import java.io.ByteArrayOutputStream
import java.net.Proxy
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Deliberately carries no response body, URL, credential or underlying exception. */
class AccountClientException(val kind: Kind, val status: Int? = null, val code: String? = null) :
    RuntimeException(kind.name) {
    enum class Kind { NETWORK, PROTOCOL, REJECTED }
}

class AccountEndpoint private constructor(internal val url: HttpUrl, internal val local: Boolean) {
    val origin: String get() = url.toString()
    override fun toString() = "AccountEndpoint([REDACTED])"
    companion object {
        fun https(origin: String): AccountEndpoint = parse(origin,false)
        /** Only explicit loopback test servers. Android uses adb reverse; no public HTTP hosts. */
        fun loopbackForTests(origin: String): AccountEndpoint = parse(origin,true)
        private fun parse(origin: String, local: Boolean): AccountEndpoint {
            val url = try { origin.toHttpUrl() } catch (_: Exception) { throw IllegalArgumentException("Invalid account endpoint") }
            require(url.username.isEmpty() && url.password.isEmpty() && url.encodedPath=="/" && url.query==null && url.fragment==null &&
                if (local) url.scheme=="http" && url.host in setOf("127.0.0.1","::1") else url.scheme=="https") { "Invalid account endpoint" }
            return AccountEndpoint(url,local)
        }
    }
}

/** One-shot cancellable operation. Closing cancels I/O and rejects a late result. */
class AccountCall<T> internal constructor(private val call: Call, private val decode: (Response) -> T,
    private val complete: (AccountCall<*>) -> Unit) : Closeable {
    private val started = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    fun execute(): T {
        check(started.compareAndSet(false,true)) { "Account operation already executed" }
        try {
            checkCancelled()
            val value = call.execute().use(decode)
            checkCancelled()
            return value
        } catch (failure: Exception) {
            checkCancelled()
            if (failure is AccountClientException) throw failure
            throw AccountClientException(AccountClientException.Kind.NETWORK)
        } finally { complete(this) }
    }
    private fun checkCancelled() { if (cancelled.get()) throw CancellationException("Account operation cancelled") }
    override fun close() { cancelled.set(true); call.cancel(); complete(this) }
    override fun toString() = "AccountCall([REDACTED])"
}

/** Android/JVM transport only. Does not own passwords, cloud roots, persistent sessions or UI. */
class AccountClient(endpoint: AccountEndpoint) : Closeable {
    private val origin = endpoint.url
    private val gate = Any()
    private var closed = false
    private val pending = mutableSetOf<AccountCall<*>>()
    private val http = OkHttpClient.Builder().apply {
        followRedirects(false); followSslRedirects(false); retryOnConnectionFailure(false)
        connectTimeout(10,TimeUnit.SECONDS); readTimeout(15,TimeUnit.SECONDS)
        writeTimeout(15,TimeUnit.SECONDS); callTimeout(30,TimeUnit.SECONDS)
        cache(null); cookieJar(CookieJar.NO_COOKIES)
        authenticator(Authenticator.NONE); proxyAuthenticator(Authenticator.NONE)
        if (endpoint.local) proxy(Proxy.NO_PROXY)
    }.build()

    fun startEmail(request: EmailStart) = post<EmailStart,ChallengeReply>("/v1/auth/email/start",request) { value ->
        requireCanonicalId(value.challengeId); require(value.expiresAt>0)
    }
    fun verifyEmail(request: EmailVerify) = post<EmailVerify,EmailVerified>("/v1/auth/email/verify",request) {
        require((it.registration==null) != (it.session==null))
        it.registration?.let { grant -> token(grant.grant); require(grant.expiresAt>0) }
        it.session?.let(::session)
    }
    fun register(request: RegisterRequest) = post<RegisterRequest,SessionReply>("/v1/auth/register",request) {
        session(it); require(it.account.scope==request.bundle.scope)
    }
    fun parameters(request: ParametersRequest) = post<ParametersRequest,LoginParameters>("/v1/auth/parameters",request)
    fun passwordLogin(request: PasswordLogin, expected: AccountScope) = post<PasswordLogin,SessionReply>("/v1/auth/password",request) {
        session(it); require(it.account.email==AccountInput.email(request.email) && it.account.scope==expected)
    }
    fun refresh(request: RefreshRequest, expected: AccountScope) = post<RefreshRequest,SessionReply>("/v1/auth/refresh",request) {
        session(it); require(it.account.scope==expected)
    }
    fun account(access: String, expected: AccountScope) = request<AccountInfo>("GET","/v1/account",access=access) { account(it); require(it.scope==expected) }
    fun keys(access: String, expected: AccountScope) = request<KeyBundleReply>("GET","/v1/account/keys",access=access) {
        require(it.revision>0 && it.bundle.scope==expected)
    }
    fun nickname(access: String, request: NicknameRequest, expected: AccountScope) = request<AccountInfo>("PATCH","/v1/account/nickname",encode(request),access) { account(it); require(it.scope==expected) }
    fun changePassword(access: String, request: PasswordChangeRequest) = post<PasswordChangeRequest,SessionReply>("/v1/account/password",request,access) {
        session(it); require(it.account.scope==request.bundle.scope && request.expectedRevision<Long.MAX_VALUE && it.account.keyRevision==request.expectedRevision+1)
    }
    fun logout(access: String) = request<ApiSuccess>("POST","/v1/auth/logout",ByteArray(0),access) { require(it.ok) }
    fun syncHead(access: String,expected: AccountScope) = request<SyncHead>("GET","/v1/sync/head",access=access) { require(it.scope==expected) }
    fun syncSnapshot(access: String,expected: AccountScope) = request<SyncSnapshot>("GET","/v1/sync/snapshot",access=access,limit=SyncPayload.MAX_JSON) {
        require(it.head.scope==expected)
    }
    fun authorizeSync(access: String,value: SyncAuthorize,expected: AccountScope) = post<SyncAuthorize,SyncHead>("/v1/sync/authorize",value,access) {
        require(it.scope==expected && it.version.generation==value.generation && it.version.epoch==value.epoch && it.enabled && !it.requiresConfirmation)
    }
    fun writeSnapshot(access: String,value: SyncWrite,expected: AccountScope) = request<SyncReceipt>("PUT","/v1/sync/snapshot",encode(value,SyncPayload.MAX_JSON),access) {
        require(it.operationId==value.operationId && it.head.scope==expected && it.head.enabled &&
            it.head.version==value.expected.copy(revision=value.expected.revision+1))
    }
    fun clearSync(access: String,value: SyncClear,expected: AccountScope) = post<SyncClear,SyncReceipt>("/v1/sync/clear",value,access) {
        require(it.operationId==value.operationId && it.head.scope==expected && !it.head.enabled && it.head.requiresConfirmation &&
            it.head.version.generation!=value.expected.generation && it.head.version.epoch==value.expected.epoch+1 && it.head.version.revision==0L)
    }

    private inline fun <reified I,reified O> post(path: String, value: I, access: String? = null, crossinline validate: (O) -> Unit = {}) =
        request<O>("POST",path,encode(value),access,validate=validate)
    private inline fun <reified T> encode(value: T,limit: Int=MAX_BYTES): ByteArray = AuthJson.json.encodeToString(value).toByteArray(Charsets.UTF_8).also {
        if (it.size>limit) { it.fill(0); throw IllegalArgumentException("Account request exceeds limit") }
    }
    private inline fun <reified T> request(method: String, path: String, bytes: ByteArray? = null, access: String? = null,
        limit: Int=MAX_BYTES,
        crossinline validate: (T) -> Unit = {}): AccountCall<T> {
        val network = try {
            val builder = Request.Builder().url(origin.resolve(path)!!).header("Accept","application/json")
                .header("Cache-Control","no-store").header("Accept-Encoding","identity")
            if (access!=null) { token(access); builder.header("Authorization","Bearer $access") }
            val body = bytes?.let { payload -> object : RequestBody() {
                override fun contentType() = "application/json; charset=utf-8".toMediaType()
                override fun contentLength() = payload.size.toLong()
                override fun isOneShot() = true
                override fun writeTo(sink: BufferedSink) { sink.write(payload) }
            } }
            http.newCall(builder.method(method,body).build())
        } catch (failure: Exception) { bytes?.fill(0); throw failure }
        val operation = AccountCall(network, { response ->
            val raw = read(response,limit)
            try {
                if (response.code!=200) {
                    val failure = AuthJson.json.decodeFromString<ApiFailure>(raw)
                    val code = failure.error.takeIf { it in ERRORS } ?: "request_rejected"
                    throw AccountClientException(AccountClientException.Kind.REJECTED,response.code,code)
                }
                AuthJson.json.decodeFromString<T>(raw).also { validate(it) }
            } catch (error: AccountClientException) { throw error }
            catch (_: Exception) { throw AccountClientException(AccountClientException.Kind.PROTOCOL) }
        }, { finished -> synchronized(gate) { pending.remove(finished) }; bytes?.fill(0) })
        synchronized(gate) {
            if (closed) { operation.close(); throw IllegalStateException("Account client is closed") }
            pending.add(operation)
        }
        return operation
    }

    private fun read(response: Response,limit: Int): String {
        try {
            require(response.code !in 300..399)
            val body = response.body
            val type = body.contentType()
            require(type?.type=="application" && type.subtype=="json")
            require(type.charset(Charsets.UTF_8)==Charsets.UTF_8)
            require(body.contentLength()<=limit)
            val output = ByteArrayOutputStream()
            val chunk = ByteArray(1024)
            body.byteStream().use { input ->
                while (true) {
                    val count = input.read(chunk)
                    if (count<0) break
                    require(output.size()+count<=limit)
                    output.write(chunk,0,count)
                }
            }
            val bytes = output.toByteArray()
            return try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() } finally { bytes.fill(0); chunk.fill(0) }
        } catch (_: IllegalArgumentException) { throw AccountClientException(AccountClientException.Kind.PROTOCOL) }
        catch (_: java.nio.charset.CharacterCodingException) { throw AccountClientException(AccountClientException.Kind.PROTOCOL) }
    }
    override fun close() {
        val operations = synchronized(gate) { if (closed) return; closed=true; pending.toList() }
        operations.forEach { it.close() }
        // TLS close_notify may perform I/O. Callers include Android UI lifecycle
        // handlers: cancellation stays immediate, pooled socket disposal is off-thread.
        Thread({
            try { http.dispatcher.cancelAll() } catch (_: Exception) { }
            try { http.dispatcher.executorService.shutdown() } catch (_: Exception) { }
            try { http.connectionPool.evictAll() } catch (_: Exception) { }
        }, "xallor-account-http-close").apply { isDaemon = true; start() }
    }
    override fun toString() = "AccountClient([REDACTED])"
    companion object {
        const val MAX_BYTES = 16_384
        private val ERRORS = setOf("invalid_credentials","invalid_request","account_exists","account_not_found",
            "reauthentication_required","revision_conflict","invalid_key_change","rate_limited","busy",
            "mail_unavailable","unavailable","body_too_large","json_required","request_timeout",
            "sync_epoch_conflict","sync_not_authorized","sync_reauthentication_required","sync_confirmation_required","idempotency_conflict")
        private fun token(value: String) { WireBytes.decode(value,32).fill(0) }
        private fun account(value: AccountInfo) {
            require(value.email==AccountInput.email(value.email) && value.nickname==AccountInput.nickname(value.nickname) && value.keyRevision>0)
        }
        private fun session(value: SessionReply) {
            token(value.accessToken); token(value.refreshToken); account(value.account)
            require(value.expiresAt>0 && value.refreshExpiresAt>=value.expiresAt)
        }
    }
}
