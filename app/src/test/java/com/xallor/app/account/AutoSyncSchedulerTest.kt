package com.xallor.app.account

import com.xallor.sync.SyncRunResult
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AutoSyncSchedulerTest {
    @Test fun `wake is coalesced and consumed once`() {
        val scheduler=AutoSyncScheduler()
        assertFalse(scheduler.consumeWake());scheduler.requestImmediate();scheduler.requestImmediate()
        assertTrue(scheduler.consumeWake());assertFalse(scheduler.consumeWake())
    }
    @Test fun `failure backoff doubles and caps then success resets`() {
        val scheduler=AutoSyncScheduler()
        assertEquals(10_000L,scheduler.failureDelay());assertEquals(20_000L,scheduler.failureDelay())
        repeat(10) { scheduler.failureDelay() };assertEquals(300_000L,scheduler.failureDelay())
        scheduler.resetRetry();assertEquals(10_000L,scheduler.failureDelay())
    }
    @Test fun `progress retry and undo use bounded short coordination delay`() {
        val scheduler=AutoSyncScheduler()
        listOf(SyncRunResult.PROGRESS,SyncRunResult.RETRY,SyncRunResult.WAITING_UNDO).forEach {
            assertEquals(1_000L,scheduler.nextDelay(it,false,false))
        }
        assertEquals(0L,scheduler.nextDelay(SyncRunResult.UP_TO_DATE,false,true))
        assertEquals(30_000L,scheduler.nextDelay(SyncRunResult.UP_TO_DATE,false,false))
    }
    @Test fun `wake overrides delay without discarding a failed attempt from backoff history`() {
        val scheduler=AutoSyncScheduler()
        assertEquals(0L,scheduler.nextDelay(null,true,true))
        assertEquals(20_000L,scheduler.nextDelay(null,true,false))
        scheduler.resetRetry()
        assertEquals(10_000L,scheduler.nextDelay(null,true,false))
    }
}
