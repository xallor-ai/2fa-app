package com.xallor.profile

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.jupiter.api.Test
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileRuntimeTest {
    private val allowed = ProfileSession("opaque-session", true, true)
    private fun target(id: String = "entry", binding: ProfileBinding? = null) = ProfileTarget(id, 1, "GitHub", "octocat", binding)
    private fun binding(login: String = "octocat", at: Long = 0) = ProfileBinding("github", "api.github.com", "583231", login, at)
    private fun scan(at: Long) = ScanContext(ProfileSource.STANDARD_QR, "GitHub", true, at, true)
    private class Host(targets: List<ProfileTarget>) : ProfileHost {
        val rows = targets.associateBy { it.entryId }.toMutableMap()
        val patches = mutableListOf<ProfilePatch>()
        var reject = false
        var readFailure = false
        override fun current(entryId: String): ProfileTarget? { check(!readFailure); return rows[entryId] }
        override suspend fun applyIfCurrent(patch: ProfilePatch): Boolean {
            if (reject || current(patch.expected.entryId) != patch.expected) return false
            patches += patch
            rows[patch.expected.entryId] = patch.expected.copy(revision = patch.expected.revision + 1, binding = patch.binding)
            return true
        }
    }
    private class Adapter : ProfileAdapter {
        override val provider = "github"
        override val host = "api.github.com"
        var calls = 0; var resolves = 0; var refreshes = 0
        var badAccept = false
        var answer: suspend () -> ProfileResult = { ProfileResult.Found("583231", "octocat") }
        override fun accepts(target: ProfileTarget, scan: ScanContext): Boolean {
            check(!badAccept)
            return target.issuer == "GitHub" && scan.labelIssuer == "GitHub"
        }
        override suspend fun resolve(target: ProfileTarget): ProfileResult { calls++;resolves++;return answer() }
        override suspend fun refresh(binding: ProfileBinding): ProfileResult { calls++;refreshes++;return answer() }
    }
    private fun TestScope.runtime(a: List<ProfileAdapter>, h: Host, p: ProfilePolicy = ProfilePolicy()) =
        ProfileRuntime(this, a, h, { 1_000_000 + testScheduler.currentTime }, p)

    @Test fun `empty adapter and denied sessions leave committed tokens untouched`() = runTest {
        val t=target();val h=Host(listOf(t));val a=Adapter();val r=runtime(listOf(a),h)
        r.committed(t,scan(1_000_000));r.refresh(listOf(t.copy(binding=binding())))
        for(s in listOf(allowed.copy(identity=null),allowed.copy(unlocked=false),allowed.copy(networkAllowed=false))) {
            r.session(s);r.committed(t,scan(1_000_000));r.refresh(listOf(t.copy(binding=binding())))
        }
        val empty=runtime(emptyList(),h);empty.session(allowed);empty.committed(t,scan(1_000_000));empty.refresh(listOf(t.copy(binding=binding())))
        advanceUntilIdle();assertEquals(0,a.calls);assertEquals(t,h.rows[t.entryId]);assertTrue(h.patches.isEmpty())
        assertFailsWith<IllegalArgumentException> { runtime(listOf(a,a),h) }
    }
    @Test fun `only pristine online fresh standard scan is eligible`() = runTest {
        val t=target();val h=Host(listOf(t));val a=Adapter();val r=runtime(listOf(a),h);r.session(allowed)
        val s=scan(1_000_000)
        for(source in listOf(ProfileSource.MANUAL,ProfileSource.BACKUP,ProfileSource.GOOGLE_IMPORT)) r.committed(t,s.copy(source=source))
        for(bad in listOf(s.copy(pristine=false),s.copy(networkAllowedAtCommit=false),s.copy(committedAt=0),s.copy(committedAt=1_000_001),s.copy(labelIssuer=null))) r.committed(t,bad)
        r.committed(t.copy(binding=binding()),s);r.committed(t.copy(issuer="Other"),s)
        a.badAccept=true;r.committed(t,s);a.badAccept=false
        advanceUntilIdle();assertEquals(0,a.calls)
        r.committed(t,s);r.committed(t,s)
        assertEquals(0,a.calls,"Hook must return before networking")
        advanceUntilIdle();assertEquals(1,a.calls);assertEquals(ProfileChange.DISPLAY,h.patches.single().change)
        assertEquals("octocat",h.rows[t.entryId]!!.accountLabel)
        assertEquals("label_lookup",h.patches.single().binding.associationKind);assertEquals(1,h.patches.single().binding.schemaVersion)
    }
    @Test fun `refresh only uses existing due nonpaused binding and same host`() = runTest {
        val a=Adapter();val h=Host(emptyList());val r=runtime(listOf(a),h,ProfilePolicy(ttl=100));r.session(allowed)
        val ignored=listOf(target(),target(binding=binding(at=1_000_001)),target(binding=binding(at=999_999)),
            target(binding=binding().copy(paused=true)),target(binding=binding().copy(provider="other")),target(binding=binding().copy(host="evil.example")))
        r.refresh(ignored);advanceUntilIdle();assertEquals(0,a.calls)
        val t=target(binding=binding());h.rows[t.entryId]=t;r.refresh(listOf(t));advanceUntilIdle()
        assertEquals(0,a.resolves);assertEquals(1,a.refreshes);assertEquals(ProfileChange.CHECKED,h.patches.single().change)
        assertEquals(1_000_000,h.patches.single().binding.fetchedAt)
    }
    @Test fun `rename keeps stable id while a different id cannot rebind`() = runTest {
        val t=target(binding=binding());val h=Host(listOf(t));val a=Adapter();val r=runtime(listOf(a),h,ProfilePolicy(ttl=1));r.session(allowed)
        a.answer={ProfileResult.Found("999","new-owner")};r.refresh(listOf(t));advanceUntilIdle();assertTrue(h.patches.isEmpty())
        a.answer={ProfileResult.Found("583231","new-handle")};r.refresh(listOf(t));advanceUntilIdle()
        val p=h.patches.single();assertEquals(t,p.expected);assertEquals("583231",p.binding.remoteId);assertEquals("new-handle",p.binding.login)
        assertEquals(ProfileChange.DISPLAY,p.change);assertEquals(t.accountLabel,h.rows[t.entryId]!!.accountLabel)
    }
    @Test fun `404 pauses existing binding and never falls back to a label lookup`() = runTest {
        val t=target(binding=binding());val h=Host(listOf(t));val a=Adapter();a.answer={ProfileResult.Missing}
        val r=runtime(listOf(a),h,ProfilePolicy(ttl=1));r.session(allowed);r.refresh(listOf(t));advanceUntilIdle()
        assertEquals(ProfileChange.PAUSED,h.patches.single().change);assertTrue(h.patches.single().binding.paused)
        r.refresh(h.rows.values);advanceUntilIdle();assertEquals(1,a.calls);assertEquals(0,a.resolves)
        val new=target("new");h.rows[new.entryId]=new;r.committed(new,scan(1_000_000));advanceUntilIdle();assertEquals(1,h.patches.size)
    }
    @Test fun `lock logout sync-off and identity change reject noncooperative late replies`() = runTest {
        for(session in listOf(allowed.copy(identity=null),allowed.copy(unlocked=false),allowed.copy(networkAllowed=false),allowed.copy(identity="other"))) {
            val t=target();val h=Host(listOf(t));val a=Adapter();a.answer={withContext(NonCancellable) { delay(100);ProfileResult.Found("583231","late") }}
            val r=runtime(listOf(a),h);r.session(allowed);r.committed(t,scan(1_000_000+testScheduler.currentTime));runCurrent();r.session(session)
            advanceUntilIdle();assertTrue(h.patches.isEmpty());r.close()
        }
    }
    @Test fun `delete revision change invalidation and close reject pending results`() = runTest {
        for(mode in 0..3) {
            val t=target();val h=Host(listOf(t));val a=Adapter();a.answer={delay(10);ProfileResult.Found("583231","new")}
            val r=runtime(listOf(a),h);r.session(allowed);r.committed(t,scan(1_000_000+testScheduler.currentTime));runCurrent()
            when(mode) {0->h.rows.clear();1->h.rows[t.entryId]=t.copy(revision=2);2->r.invalidate(t.entryId);3->r.close()}
            advanceUntilIdle();assertTrue(h.patches.isEmpty());r.close();r.close();r.session(allowed);r.committed(t,scan(1_000_000));r.refresh(listOf(t))
        }
    }
    @Test fun `unchanged session does not cancel and host compare rejects raced edits`() = runTest {
        val t=target();val h=Host(listOf(t));h.reject=true;val a=Adapter();a.answer={delay(10);ProfileResult.Found("583231","new")}
        val r=runtime(listOf(a),h);r.session(allowed);r.committed(t,scan(1_000_000));runCurrent();r.session(allowed);advanceUntilIdle()
        assertEquals(1,a.calls);assertTrue(h.patches.isEmpty());assertEquals(t,h.rows[t.entryId])
    }
    @Test fun `bounded retries honor retry-after and suppress repeated offers during backoff`() = runTest {
        val t=target();val h=Host(listOf(t));val a=Adapter();a.answer={ProfileResult.RetryAfter(200)}
        val r=runtime(listOf(a),h,ProfilePolicy(retryDelay=10));r.session(allowed);r.committed(t,scan(1_000_000));runCurrent()
        advanceTimeBy(199);runCurrent();assertEquals(1,a.calls)
        advanceUntilIdle();assertEquals(3,a.calls);assertTrue(h.patches.isEmpty())
        r.committed(t,scan(1_000_000));advanceTimeBy(199);runCurrent();assertEquals(3,a.calls)
        advanceTimeBy(1);a.answer={ProfileResult.Found("583231","ok")};r.committed(t,scan(1_000_000));advanceUntilIdle();assertEquals(4,a.calls)
    }
    @Test fun `timeouts and exceptions are isolated without unlimited attempts`() = runTest {
        for(timeout in listOf(false,true)) {
            val t=target();val h=Host(listOf(t));val a=Adapter();a.answer={if(timeout) delay(1000);error("private upstream details")}
            val r=runtime(listOf(a),h,ProfilePolicy(timeout=10,retryDelay=10));r.session(allowed)
            r.committed(t,scan(1_000_000+testScheduler.currentTime));advanceUntilIdle();assertEquals(3,a.calls);assertTrue(h.patches.isEmpty())
        }
    }
    @Test fun `long retry-after cannot extend first association window or overflow`() = runTest {
        val t=target();val h=Host(listOf(t));val a=Adapter();a.answer={ProfileResult.RetryAfter(Long.MAX_VALUE)}
        val r=runtime(listOf(a),h);r.session(allowed);r.committed(t,scan(1_000_000));advanceUntilIdle()
        r.committed(t,scan(1_000_000));advanceUntilIdle();assertEquals(1,a.calls);assertTrue(h.patches.isEmpty())
    }
    @Test fun `toggling network or lock does not evade same-identity backoff`() = runTest {
        val t=target();val h=Host(listOf(t));val a=Adapter();a.answer={ProfileResult.RetryAfter(100)}
        val r=runtime(listOf(a),h,ProfilePolicy(retryDelay=10));r.session(allowed);r.committed(t,scan(1_000_000));runCurrent()
        r.session(allowed.copy(networkAllowed=false));r.session(allowed);r.committed(t,scan(1_000_000));runCurrent()
        r.session(allowed.copy(unlocked=false));r.session(allowed);r.committed(t,scan(1_000_000));runCurrent()
        assertEquals(1,a.calls)
        advanceTimeBy(100);a.answer={ProfileResult.Found("583231","ok")};r.committed(t,scan(1_000_000));advanceUntilIdle()
        assertEquals(2,a.calls);assertEquals(1,h.patches.size)
    }
    @Test fun `two requests maximum and candidates expire while waiting for a slot`() = runTest {
        val rows=(1..3).map { target("e$it") };val h=Host(rows);val a=Adapter();var active=0;var peak=0
        a.answer={active++;peak=maxOf(peak,active);delay(100);active--;ProfileResult.Found("583231","ok")}
        val r=runtime(listOf(a),h,ProfilePolicy(candidateWindow=50));r.session(allowed);rows.forEach {r.committed(it,scan(1_000_000))}
        advanceUntilIdle();assertEquals(2,peak);assertEquals(2,a.calls);assertTrue(h.patches.isEmpty())
    }
    @Test fun `invalid adapter response unsupported and host read failures do not affect original rows`() = runTest {
        val t=target();val h=Host(listOf(t));val a=Adapter();val r=runtime(listOf(a),h);r.session(allowed)
        for(answer in listOf(ProfileResult.Unsupported,ProfileResult.Found("bad/id","ok"),ProfileResult.Found("583231","bad\nname"))) {
            a.answer={answer};r.committed(t,scan(1_000_000));advanceUntilIdle()
        }
        h.readFailure=true;r.committed(t,scan(1_000_000));advanceUntilIdle();assertTrue(h.patches.isEmpty());assertEquals(t,h.rows[t.entryId])
    }
    @Test fun `contract rejects malformed metadata and redacts diagnostic representations`() {
        val b=binding();val t=target(binding=b);val s=scan(0);val p=ProfilePatch(t,b,ProfileChange.DISPLAY)
        for(value in listOf(b,t,s,p,allowed,ProfileResult.Found("583231","octocat"))) assertFalse(value.toString().contains("octocat"))
        for(action in listOf<()->Unit>({b.copy(provider="Bad")},{b.copy(host="https://evil")},{b.copy(remoteId="")},{b.copy(login=" ")},{b.copy(fetchedAt=-1)},
            {t.copy(entryId="")},{t.copy(revision=-1)},{t.copy(issuer="\n")},{t.copy(accountLabel="")},{s.copy(committedAt=-1)},
            {ProfilePolicy(concurrency=3)},{ProfilePolicy(maxAttempts=0)},{ProfilePolicy(candidateWindow=0)})) assertFailsWith<IllegalArgumentException>(block=action)
    }
}
