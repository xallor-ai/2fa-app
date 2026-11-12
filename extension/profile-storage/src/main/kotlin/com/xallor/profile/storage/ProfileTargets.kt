package com.xallor.profile.storage

import com.xallor.model.TokenEntry
import com.xallor.profile.ProfileBinding
import com.xallor.profile.ProfileTarget
import com.xallor.vault.*
import kotlinx.serialization.json.JsonElement
import java.io.Closeable
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Host-private per-entry guards. Neither keyed fingerprints nor seed bytes cross the adapter API.
 * Fresh session key, in-memory only. Closing/invalidation erases guards; no persistent format changes. */
internal class ProfileTargets : Closeable {
    private class Guard(val revision: Long,val fingerprint: ByteArray,val metadata: JsonElement?)
    private val entries=mutableMapOf<String,Guard>()
    private var nextRevision=0L
    private var latestSnapshot=-1L
    private var closed=false
    private val mac=Mac.getInstance("HmacSHA256").also { value ->
        val key=ByteArray(32).also {SecureRandom().nextBytes(it)}
        try {value.init(SecretKeySpec(key,"HmacSHA256"))} finally {key.fill(0)}
    }

    @Synchronized fun target(revision: Long,doc: VaultDocument,id: String,
                             checkedAt: (String,ProviderProfile)->Long): ProfileTarget? {
        if (!snapshot(revision,doc)) return null
        val entry=doc.entries.find {it.id==id} ?: return null
        return observe(doc,entry,checkedAt)
    }
    @Synchronized fun targets(revision: Long,doc: VaultDocument,
                              checkedAt: (String,ProviderProfile)->Long,onlyBound: Boolean=false): List<ProfileTarget> {
        if (!snapshot(revision,doc)) return emptyList()
        return doc.entries.filter { !onlyBound || ProfileMetadata.key(it.id) in doc.extensions }
            .mapNotNull {observe(doc,it,checkedAt)}
    }
    private fun snapshot(revision: Long,doc: VaultDocument): Boolean {
        if (closed || revision<latestSnapshot) return false
        if (revision>latestSnapshot) {
            latestSnapshot=revision
            val live=doc.entries.map {it.id}.toSet()
            entries.keys.filterNot {it in live}.forEach(::invalidate)
        }
        return true
    }
    private fun observe(doc: VaultDocument,entry: TokenEntry,checkedAt: (String,ProviderProfile)->Long): ProfileTarget? {
        val raw=doc.extensions[ProfileMetadata.key(entry.id)]
        val profile=ProfileMetadata.read(doc,entry)
        if (raw!=null && profile==null) {invalidate(entry.id);return null}
        val fingerprint=fingerprint(entry)
        val old=entries[entry.id]
        val guard=if (old!=null && old.metadata==raw && MessageDigest.isEqual(old.fingerprint,fingerprint)) {
            fingerprint.fill(0);old
        } else {
            check(nextRevision<Long.MAX_VALUE)
            old?.fingerprint?.fill(0)
            Guard(++nextRevision,fingerprint,raw).also {entries[entry.id]=it}
        }
        return descriptor(guard,entry,profile,checkedAt)
    }
    /** Called under the real vault transaction lock, using the latest decrypted document. */
    @Synchronized fun matches(expected: ProfileTarget,doc: VaultDocument,
                              checkedAt: (String,ProviderProfile)->Long): Boolean {
        if (closed) return false
        val guard=entries[expected.entryId] ?: return false
        if (guard.revision!=expected.revision) return false
        val entry=doc.entries.find {it.id==expected.entryId} ?: return false
        if (guard.metadata!=doc.extensions[ProfileMetadata.key(entry.id)]) return false
        val fingerprint=fingerprint(entry)
        val same=try {MessageDigest.isEqual(guard.fingerprint,fingerprint)} finally {fingerprint.fill(0)}
        return same && descriptor(guard,entry,ProfileMetadata.read(doc,entry),checkedAt)==expected
    }
    private fun descriptor(guard: Guard,entry: TokenEntry,profile: ProviderProfile?,checkedAt: (String,ProviderProfile)->Long) =
        ProfileTarget(entry.id,guard.revision,entry.issuer,entry.accountLabel,profile?.let {
            ProfileBinding(it.provider,it.host,it.remoteId,it.login,maxOf(it.fetchedAt,checkedAt(entry.id,it)),it.paused)
        })

    private fun fingerprint(entry: TokenEntry): ByteArray {
        mac.reset()
        fun length(value: Int) {mac.update(ByteBuffer.allocate(4).putInt(value).array())}
        fun text(value: String?) {
            if (value==null) {length(-1);return}
            val bytes=value.toByteArray(Charsets.UTF_8)
            try {length(bytes.size);mac.update(bytes)} finally {bytes.fill(0)}
        }
        text(entry.id);text(entry.issuer);text(entry.accountLabel);text(entry.accountAlias)
        text(entry.groupId);text(entry.iconId);text(entry.parameters.algorithm.name)
        length(entry.parameters.digits);length(entry.parameters.periodSeconds)
        entry.secret.useBytes {length(it.size);mac.update(it)}
        return mac.doFinal()
    }
    @Synchronized fun invalidate(id: String) {entries.remove(id)?.fingerprint?.fill(0)}
    @Synchronized override fun close() {
        closed=true;entries.values.forEach {it.fingerprint.fill(0)};entries.clear()
        mac.init(SecretKeySpec(ByteArray(32),"HmacSHA256"))
    }
    override fun toString()="ProfileTargets([REDACTED])"
}
