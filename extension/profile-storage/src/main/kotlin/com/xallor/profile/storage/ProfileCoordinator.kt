package com.xallor.profile.storage

import com.xallor.model.SecretBytes
import com.xallor.profile.*
import com.xallor.vault.ProfileMetadata
import com.xallor.vault.VaultDocument
import kotlinx.coroutines.*
import java.io.Closeable
import java.nio.file.Path

/** Main/event-loop confined host. Snapshot is borrowed only on that loop, never captured by I/O. */
class ProfileCoordinator(private val scope: CoroutineScope, private val root: Path,
                         adapters: List<ProfileAdapter>, private val snapshot: () -> Pair<Long,VaultDocument>?,
                         private val changed: () -> Unit, private val now: () -> Long = System::currentTimeMillis,
                         private val io: CoroutineDispatcher = Dispatchers.IO) : Closeable {
    private var key: SecretBytes? = null
    private var writer: ProfileStorage? = null
    private var guards=ProfileTargets()
    private var opening: Job? = null
    private var epoch = 0L
    private var session = ProfileSession(null,false,false)
    private var closed = false
    private val enabled = adapters.isNotEmpty()
    private data class Candidate(val target: ProfileTarget, val scan: ScanContext)
    private val candidates = mutableListOf<Candidate>()
    private val runtime = ProfileRuntime(scope, adapters, object : ProfileHost {
        override fun current(entryId: String): ProfileTarget? {
            val active = writer ?: return null
            val (revision,doc) = snapshot() ?: return null
            return active.target(revision,doc,entryId)
        }
        override suspend fun applyIfCurrent(patch: ProfilePatch): Boolean {
            val active = writer ?: return false
            val started = epoch
            val applied = withContext(io) { ensureActive(); active.apply(patch) }
            if (applied && started == epoch && active === writer && session.allowed && patch.change != ProfileChange.CHECKED) changed()
            return applied
        }
    }, now)

    fun attach(material: ByteArray) {
        check(!closed)
        detach()
        if (enabled) key = SecretBytes(material)
    }
    fun policy(value: ProfileSession) {
        if (closed || value == session) return
        session = value
        runtime.session(value)
        stopWriter()
        openWriter()
    }
    private fun stopWriter() {
        epoch++; opening?.cancel(); opening=null
        writer?.close();writer=null;candidates.clear()
        guards.close();guards=ProfileTargets()
    }
    private fun openWriter() {
        if (!enabled || closed || !session.allowed || writer != null || opening != null) return
        val material = key ?: return
        val started = epoch
        val activeGuards=guards
        opening = scope.launch {
            var created: ProfileStorage? = null
            var owned: ByteArray? = null
            try {
                owned=material.useBytes { it.copyOf() }
                withContext(io) { try { created=ProfileStorage.open(root,checkNotNull(owned),activeGuards) } finally { owned?.fill(0) } }
                ensureActive()
                if (closed || epoch != started || !session.allowed) return@launch
                writer=created;created=null
                val queued=candidates.toList();candidates.clear()
                queued.forEach { runtime.committed(it.target,it.scan) }
                refresh()
            } catch (_: Exception) { /* Optional failure never changes vault/UI state. */ }
            finally { owned?.fill(0);created?.close(); if (epoch == started) opening=null }
        }
    }
    fun refresh() {
        if (!session.allowed || closed) return
        val active=writer ?: return
        val (revision,doc)=snapshot() ?: return
        runtime.refresh(active.targets(revision,doc))
    }
    /** Capture permission before save; a policy transition invalidates it even when toggled back on. */
    fun prepareCommit(): (String,String?,Long) -> Unit {
        val started=epoch
        val allowed=session.allowed && enabled && !closed
        return { id,prefix,time -> if (allowed && started==epoch) committed(id,prefix,time) }
    }
    private fun committed(entryId: String, labelIssuer: String?, committedAt: Long) {
        if (!enabled || !session.allowed || closed) return
        val (revision,doc)=snapshot() ?: return
        val entry=doc.entries.find { it.id==entryId } ?: return
        if (ProfileMetadata.key(entryId) in doc.extensions) return
        val target=guards.target(revision,doc,entry.id) {_,value->value.fetchedAt} ?: return
        val candidate=Candidate(target,
            ScanContext(ProfileSource.STANDARD_QR,labelIssuer,true,committedAt,true))
        if (writer != null) runtime.committed(candidate.target,candidate.scan)
        else if (opening != null && candidates.size < 10000) candidates += candidate
    }
    fun invalidate(entryId: String) {
        candidates.removeAll { it.target.entryId==entryId };runtime.invalidate(entryId)
        guards.invalidate(entryId)
    }
    fun detach() {
        session=ProfileSession(null,false,false);runtime.session(session)
        stopWriter();key?.close();key=null
    }
    override fun close() { detach();closed=true;guards.close();runtime.close() }
}
