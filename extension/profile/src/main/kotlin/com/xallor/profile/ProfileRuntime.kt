package com.xallor.profile

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.Closeable

/** Host and runtime are confined to the supplied scope's UI/event-loop thread. Calls never wait
 * for the adapter. The host invokes committed() only after its local transaction succeeds.
 * Empty adapter lists are valid; this module has no core-vault or HTTP dependency. */
class ProfileRuntime(private val scope: CoroutineScope, adapters: List<ProfileAdapter>,
                     private val host: ProfileHost, private val now: () -> Long,
                     private val policy: ProfilePolicy = ProfilePolicy()) : Closeable {
    private val adapters = adapters.associateBy { it.provider }.also { require(it.size == adapters.size) }
    private val semaphore = Semaphore(policy.concurrency)
    private val tasks = mutableMapOf<String, Job>()
    private val retryAt = mutableMapOf<String, Long>()
    private var session = ProfileSession(null, false, false)
    private var epoch = 0L
    private var closed = false

    fun session(value: ProfileSession) {
        if (closed || value == session) return
        if (value.identity != session.identity) retryAt.clear()
        session = value; epoch++
        val old = tasks.values.toList(); tasks.clear(); old.forEach(Job::cancel)
    }

    fun committed(target: ProfileTarget, scan: ScanContext) {
        if (!session.allowed || closed || target.binding != null || !scan.networkAllowedAtCommit ||
            scan.source != ProfileSource.STANDARD_QR || !scan.pristine || !fresh(scan)) return
        val adapter = adapters.values.firstOrNull { runCatching { it.accepts(target, scan) }.getOrDefault(false) } ?: return
        submit(target, adapter, scan)
    }

    /** Only existing bindings are scanned on resume; old labels never become new candidates. */
    fun refresh(targets: Iterable<ProfileTarget>) {
        if (!session.allowed || closed) return
        for (target in targets) {
            val binding = target.binding ?: continue
            val adapter = adapters[binding.provider] ?: continue
            if (binding.host != adapter.host || binding.paused || now() < binding.fetchedAt ||
                now() - binding.fetchedAt < policy.ttl) continue
            submit(target, adapter, null)
        }
    }

    fun invalidate(entryId: String) { tasks.remove(entryId)?.cancel(); retryAt.remove(entryId) }
    private fun fresh(scan: ScanContext) = now() >= scan.committedAt && now() - scan.committedAt <= policy.candidateWindow
    private fun submit(target: ProfileTarget, adapter: ProfileAdapter, scan: ScanContext?) {
        if (tasks.containsKey(target.entryId) || now() < (retryAt[target.entryId] ?: 0)) return
        val started = epoch
        fun valid() = !closed && session.allowed && started == epoch &&
            host.current(target.entryId) == target && (scan == null || fresh(scan))
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                for (attempt in 1..policy.maxAttempts) {
                    ensureActive()
                    if (!valid()) return@launch
                    val answer = semaphore.withPermit {
                        ensureActive()
                        if (!valid()) return@launch
                        try {
                            withTimeout(policy.timeout) {
                                target.binding?.let { adapter.refresh(it) } ?: adapter.resolve(target)
                            }
                        } catch (_: TimeoutCancellationException) { ProfileResult.RetryAfter(policy.retryDelay) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { ProfileResult.RetryAfter(policy.retryDelay) }
                    }
                    ensureActive()
                    if (!valid()) return@launch
                    when (answer) {
                        is ProfileResult.Found -> {
                            val old = target.binding
                            if (old != null && old.remoteId != answer.remoteId) return@launch
                            val binding = runCatching { ProfileBinding(adapter.provider, adapter.host, answer.remoteId, answer.login, now()) }.getOrNull() ?: return@launch
                            val change = if (old != null && old.login == binding.login) ProfileChange.CHECKED else ProfileChange.DISPLAY
                            host.applyIfCurrent(ProfilePatch(target, binding, change)); return@launch
                        }
                        ProfileResult.Missing -> {
                            target.binding?.let { host.applyIfCurrent(ProfilePatch(target, it.copy(paused = true), ProfileChange.PAUSED)) }
                            return@launch
                        }
                        ProfileResult.Unsupported -> return@launch
                        is ProfileResult.RetryAfter -> {
                            val wait = maxOf(policy.retryDelay * (1L shl (attempt - 1)), answer.millis.coerceAtLeast(0))
                            retryAt[target.entryId] = if (now() > Long.MAX_VALUE - wait) Long.MAX_VALUE else now() + wait
                            if (attempt == policy.maxAttempts) return@launch
                            if (scan != null && wait > policy.candidateWindow - (now() - scan.committedAt)) return@launch
                            delay(wait)
                        }
                    }
                }
            } catch (_: CancellationException) { /* No UI or failure notification. */ }
            catch (_: Exception) { /* An extension/host failure cannot break the committed token. */ }
            finally {
                if (tasks[target.entryId] === coroutineContext[Job]) tasks.remove(target.entryId)
            }
        }
        tasks[target.entryId] = job
        job.start()
    }
    override fun close() {
        if (closed) return
        session(ProfileSession(null, false, false)); closed = true
    }
}
