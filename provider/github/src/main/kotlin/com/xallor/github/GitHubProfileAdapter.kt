package com.xallor.github

import com.xallor.profile.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.*
import java.io.Closeable
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

internal const val MAX_BODY = 65_536
internal data class Reply(val code: Int, val body: String = "", val retryAfter: String? = null, val reset: String? = null)
internal interface PublicTransport : Closeable { suspend fun get(path: String): Reply }

/** Public GitHub.com display metadata only. No OAuth, arbitrary URLs or redirects. */
class GitHubProfileAdapter internal constructor(private val transport: PublicTransport,
                                                private val now: () -> Long) : ProfileAdapter, Closeable {
    constructor() : this(GitHubTransport(), System::currentTimeMillis)
    override val provider = "github"
    override val host = "api.github.com"
    private val notBefore = AtomicLong(0)
    override fun accepts(target: ProfileTarget, scan: ScanContext): Boolean =
        target.issuer == "GitHub" && scan.labelIssuer == "GitHub" && validLogin(target.accountLabel)

    override suspend fun resolve(target: ProfileTarget): ProfileResult {
        if (target.issuer != "GitHub" || !validLogin(target.accountLabel)) return ProfileResult.Unsupported
        return query("/users/${target.accountLabel}", expectedLogin = target.accountLabel)
    }
    override suspend fun refresh(binding: ProfileBinding): ProfileResult {
        if (binding.provider != provider || binding.host != host || !validId(binding.remoteId)) return ProfileResult.Unsupported
        return query("/user/${binding.remoteId}", expectedId = binding.remoteId)
    }
    private suspend fun query(path: String, expectedLogin: String? = null, expectedId: String? = null): ProfileResult {
        val current = now().coerceAtLeast(0)
        if (current < notBefore.get()) return ProfileResult.RetryAfter(notBefore.get() - current)
        val reply = try { transport.get(path) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { return ProfileResult.RetryAfter(5_000) }
        return when {
            reply.code == 404 -> ProfileResult.Missing
            reply.code == 403 || reply.code == 429 -> {
                val wait=retryMillis(reply)
                val received=now().coerceAtLeast(0)
                val deadline=if(received>Long.MAX_VALUE-wait) Long.MAX_VALUE else received+wait
                notBefore.updateAndGet { maxOf(it,deadline) }
                ProfileResult.RetryAfter(wait)
            }
            reply.code in 500..599 -> ProfileResult.RetryAfter(5_000)
            reply.code != 200 || reply.body.toByteArray(Charsets.UTF_8).size > MAX_BODY -> ProfileResult.Unsupported
            else -> try {
                val body = Json.parseToJsonElement(reply.body).jsonObject
                val id = body.getValue("id").jsonPrimitive
                val login = body.getValue("login").jsonPrimitive
                val kind = body.getValue("type").jsonPrimitive
                if (id.isString || !login.isString || !kind.isString || kind.content != "User" ||
                    !validId(id.content) || !validLogin(login.content) ||
                    (expectedLogin != null && !expectedLogin.equals(login.content, ignoreCase = true)) ||
                    (expectedId != null && expectedId != id.content)) ProfileResult.Unsupported
                else ProfileResult.Found(id.content, login.content)
            } catch (_: Exception) { ProfileResult.Unsupported }
        }
    }
    private fun retryMillis(reply: Reply): Long {
        val retry = reply.retryAfter?.let { value ->
            value.toLongOrNull()?.takeIf { it >= 0 }?.let { saturatedMillis(it) }
                ?: runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli().let(::until) }.getOrNull()
        }
        val reset = reply.reset?.toLongOrNull()?.takeIf { it >= 0 }?.let { until(saturatedMillis(it)) }
        return maxOf(60_000, retry ?: 0, reset ?: 0)
    }
    private fun until(epoch: Long): Long { val current=now().coerceAtLeast(0);return if(epoch<=current) 0 else epoch-current }
    private fun saturatedMillis(seconds: Long) = if(seconds>Long.MAX_VALUE/1000) Long.MAX_VALUE else seconds*1000
    override fun close() = transport.close()
}
private fun validId(value: String) = value.matches(Regex("[1-9][0-9]{0,18}")) && (value.toLongOrNull() ?: 0) > 0
private fun validLogin(value: String) = value.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?")) && !value.contains("--")

internal class GitHubTransport(private val client: OkHttpClient = OkHttpClient.Builder()
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
    .connectTimeout(5,TimeUnit.SECONDS).readTimeout(5,TimeUnit.SECONDS).callTimeout(5,TimeUnit.SECONDS).build()) : PublicTransport {
    private val lifecycle = Any()
    @Volatile private var closed = false
    override suspend fun get(path: String): Reply {
        require(path.matches(Regex("/(?:users/[A-Za-z0-9-]{1,39}|user/[1-9][0-9]{0,18})")))
        val request = Request.Builder().url("https://api.github.com$path")
            .header("Accept", "application/vnd.github+json").header("X-GitHub-Api-Version", "2026-03-10")
            .header("User-Agent", "Xallor-Profile/0.1").build()
        return suspendCancellableCoroutine { pending ->
          synchronized(lifecycle) {
            check(!closed) { "Public transport is closed" }
            val call = client.newCall(request)
            pending.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { pending.resume(Reply(503)) }
                override fun onResponse(call: Call, response: Response) {
                    val reply = try { response.use {
                        if (it.code != 200) Reply(it.code, retryAfter=it.header("Retry-After"), reset=it.header("X-RateLimit-Reset"))
                        else {
                            val source = it.body.source()
                            if (it.body.contentLength() > MAX_BODY || source.request(MAX_BODY+1L)) Reply(0)
                            else Reply(it.code, source.readUtf8(), it.header("Retry-After"), it.header("X-RateLimit-Reset"))
                        }
                    } } catch (_: IOException) { Reply(503) }
                    pending.resume(reply)
                }
            })
          }
        }
    }
    override fun close() {
        synchronized(lifecycle) { if (closed) return; closed = true }
        // TLS socket close can write close_notify. onCleared runs on Android Main,
        // so reject new work synchronously and release network resources off-thread.
        Thread({
            // An optional cleanup failure must not become an uncaught app failure,
            // and must not prevent the other cleanup steps from being attempted.
            try { client.dispatcher.cancelAll() } catch (_: Exception) { }
            try { client.dispatcher.executorService.shutdown() } catch (_: Exception) { }
            try { client.connectionPool.evictAll() } catch (_: Exception) { }
        }, "xallor-public-http-close").apply { isDaemon = true; start() }
    }
}
