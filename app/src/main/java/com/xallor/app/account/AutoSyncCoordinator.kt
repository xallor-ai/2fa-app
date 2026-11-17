package com.xallor.app.account

import com.xallor.sync.SyncRunResult
import kotlinx.coroutines.*

internal data class AutoSyncUpdate(val result: SyncRunResult? = null, val failure: Exception? = null,
    val changed: Boolean = false, val pendingCloud: PendingCloudUi? = null) {
    override fun toString() = "AutoSyncUpdate([REDACTED])"
}

/** A captured cycle allocates owned account/key resources only when run, after the shared gate. */
internal fun interface AutoSyncWork {
    suspend fun run(checkpoint: () -> Unit): AutoSyncUpdate
}

/**
 * Owner-dispatcher task lifecycle. Holds no account, key, file or transport.
 * Worker checkpoints may run on IO; all policy/effect callbacks stay on the owner dispatcher.
 * eligible/capture are pure synchronous snapshots; they must not reenter the coordinator.
 */
internal class AutoSyncCoordinator(
    private val scope: CoroutineScope,
    private val eligible: () -> Boolean,
    private val capture: () -> AutoSyncWork?,
    private val publish: (AutoSyncUpdate) -> Boolean,
    private val stopped: (wasRunning: Boolean) -> Unit = {},
    private val starting: () -> Unit = {},
    private val changed: () -> Unit = {},
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private var job: Job? = null
    private var running = false
    private var dispatching = false
    @Volatile private var epoch = 0L
    private val scheduler = AutoSyncScheduler()

    fun stop() {
        val wasRunning = running
        epoch++
        job?.cancel()
        job = null
        running = false
        dispatching = false
        scheduler.consumeWake()
        stopped(wasRunning)
    }

    fun request(waitMillis: Long = 0) {
        require(waitMillis >= 0)
        if (!scope.isActive || !eligible()) return
        if (job?.isCompleted == false) {
            if (running || dispatching) {
                if (waitMillis == 0L) scheduler.requestImmediate()
                return
            }
            if (waitMillis != 0L) return
            stop()
        }
        val work = capture() ?: return
        val turn = epoch
        // Register before start: Main.immediate may finish and schedule its next job inline.
        val next = scope.launch(start = CoroutineStart.LAZY) {
            var update = AutoSyncUpdate()
            var cancelled = false
            try {
                pause(waitMillis)
                val context = currentCoroutineContext()
                val checkpoint = {
                    context.ensureActive()
                    if (turn != epoch) throw CancellationException("Sync task cancelled")
                }
                checkpoint()
                running = true
                update = work.run(checkpoint)
            } catch (_: CancellationException) { cancelled = true }
            catch (failure: Exception) { update = AutoSyncUpdate(failure = failure) }
            finally {
                if (turn == epoch) {
                    running = false
                    dispatching = true
                    var nextWait: Long? = null
                    try {
                        if (!cancelled && scope.isActive) {
                            if (update.changed) changed()
                            if (turn == epoch && scope.isActive) {
                                val repeat = publish(update)
                                if (turn == epoch && scope.isActive) {
                                    if (update.failure == null) scheduler.resetRetry()
                                    val wake = scheduler.consumeWake()
                                    val delay = scheduler.nextDelay(update.result, update.failure != null, wake)
                                    if (repeat) nextWait = delay
                                }
                            }
                        }
                    } finally {
                        if (turn == epoch) { job = null; dispatching = false }
                    }
                    if (turn == epoch && scope.isActive) nextWait?.let(::request)
                }
            }
        }
        job = next
        dispatching = true
        try { if (waitMillis == 0L) starting() }
        catch (failure: Throwable) { if (turn == epoch) stop() else next.cancel(); throw failure }
        finally { if (turn == epoch) dispatching = false }
        next.start()
    }
}
