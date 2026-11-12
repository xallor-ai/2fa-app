package com.xallor.profile.storage

import com.xallor.profile.*
import com.xallor.sync.LocalVaultRepository
import com.xallor.vault.*
import kotlinx.serialization.json.*
import java.io.Closeable
import java.nio.file.Path
import java.security.MessageDigest
import java.util.UUID

/** Optional writer with its own closeable key/commit gates. All I/O must run off the UI thread.
 * Close on logout, lock or network-policy changes, even if the adapter ignores cancellation.
 * The main vault repository remains usable. The freshness file is derived, encrypted, and never synced. */
class ProfileStorage private constructor(root: Path, key: ByteArray, beforeVaultCommit: () -> Unit,
                     beforeFreshnessCommit: () -> Unit,private val guards: ProfileTargets) : Closeable {
    constructor(root: Path,key: ByteArray,beforeVaultCommit: ()->Unit = {},beforeFreshnessCommit: ()->Unit = {}) :
        this(root,key,beforeVaultCommit,beforeFreshnessCommit,ProfileTargets())
    companion object {
        internal fun open(root: Path,key: ByteArray,guards: ProfileTargets) = ProfileStorage(root,key,{},{},guards)
    }
    private val vault = LocalVaultRepository(root, key, beforeMigrationCommit = beforeVaultCommit)
    private val freshness = EncryptedFileStore(root.resolve("profile-freshness.bin"), key,
        "xallor:profile-freshness:v1", beforeAtomicReplace = beforeFreshnessCommit)
    private data class Stamp(val fingerprint: String, val checkedAt: Long)
    @Volatile private var stamps: Map<String, Stamp> = emptyMap()
    @Volatile private var closed = false

    init {
        try {
            vault.initialize()
            stamps = freshness.inspect { decode(it) }
        } catch (failure: Exception) { close(); throw failure }
    }

    /** No I/O; a borrowed UI snapshot. Unknown metadata cannot become a new lookup candidate. */
    fun target(revision: Long, document: VaultDocument, entryId: String): ProfileTarget? {
        if (closed) return null
        return guards.target(revision,document,entryId,::checkedAt)
    }
    fun targets(revision: Long,document: VaultDocument): List<ProfileTarget> =
        if (closed) emptyList() else guards.targets(revision,document,::checkedAt,onlyBound=true)
    private fun checkedAt(id: String,value: ProviderProfile): Long =
        stamps[id]?.takeIf {it.fingerprint==fingerprint(value)}?.checkedAt ?: value.fetchedAt

    /** Atomic revision/source/binding check. Returns false silently for obsolete or invalid work. */
    fun apply(patch: ProfilePatch): Boolean {
        if (closed || !valid(patch)) return false
        return try {
            if (patch.change == ProfileChange.CHECKED) {
                vault.journal.inspectLocalWithRevision { _, doc ->
                    if (!guards.matches(patch.expected,doc,::checkedAt)) false
                    else {
                        val profile = checkNotNull(ProfileMetadata.read(doc, doc.entries.first { it.id == patch.expected.entryId }))
                        val liveIds = doc.entries.map { it.id }.toSet()
                        var committed: Map<String, Stamp>? = null
                        freshness.update { raw ->
                            val current = decode(raw).filterKeys { it in liveIds }
                            val digest = fingerprint(profile)
                            val previous = current[patch.expected.entryId]?.takeIf { it.fingerprint == digest }?.checkedAt ?: 0
                            val stamp = Stamp(digest, maxOf(previous, patch.binding.fetchedAt))
                            committed = current + (patch.expected.entryId to stamp)
                            encode(checkNotNull(committed))
                        }
                        stamps = checkNotNull(committed)
                        !closed
                    }
                }
            } else {
                vault.journal.updateLocalIf { doc ->
                    if (!guards.matches(patch.expected,doc,::checkedAt)) null
                    else with(patch.binding) {
                        ProfileMetadata.put(doc, patch.expected.entryId, ProviderProfile(provider, host, remoteId, login,
                            patch.expected.issuer, patch.expected.accountLabel, fetchedAt, paused))
                    }
                }
            }
        } catch (_: Exception) { false }
    }

    private fun valid(patch: ProfilePatch): Boolean {
        val old = patch.expected.binding
        val next = patch.binding
        if (old == null) return patch.change == ProfileChange.DISPLAY && !next.paused
        if (old.provider != next.provider || old.host != next.host || old.remoteId != next.remoteId ||
            next.fetchedAt < old.fetchedAt || (old.paused && !next.paused)) return false
        return when (patch.change) {
            ProfileChange.CHECKED -> old.login == next.login && old.paused == next.paused && next.fetchedAt > old.fetchedAt
            ProfileChange.DISPLAY -> old.login != next.login && old.paused == next.paused
            ProfileChange.PAUSED -> !old.paused && next == old.copy(paused = true)
        }
    }

    private fun fingerprint(profile: ProviderProfile): String {
        val bytes = buildJsonArray {
            add(profile.provider); add(profile.host); add(profile.remoteId); add(profile.login)
            add(profile.issuer); add(profile.account); add(profile.fetchedAt); add(profile.paused)
        }.toString().toByteArray(Charsets.UTF_8)
        return try { MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } }
        finally { bytes.fill(0) }
    }

    private fun decode(raw: ByteArray?): Map<String, Stamp> {
        if (raw == null) return emptyMap()
        require(raw.size <= 2 * 1024 * 1024)
        val obj = Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject
        require(obj.keys == setOf("version", "entries") && obj.getValue("version") == JsonPrimitive(1))
        val entries = obj.getValue("entries").jsonObject
        require(entries.size <= 10000)
        return entries.mapValues { (id, value) ->
            UUID.fromString(id) // Same accepted ID representation as TokenEntry; preserve the exact key.
            val row = value.jsonObject
            require(row.keys == setOf("fingerprint", "checkedAt"))
            val digest = row.getValue("fingerprint").jsonPrimitive
            val time = row.getValue("checkedAt").jsonPrimitive
            require(digest.isString && digest.content.matches(Regex("[0-9a-f]{64}")) && !time.isString && time.long >= 0)
            Stamp(digest.content, time.long)
        }
    }
    private fun encode(value: Map<String, Stamp>): ByteArray = buildJsonObject {
        put("version", 1)
        put("entries", buildJsonObject {
            value.forEach { (id, stamp) -> put(id, buildJsonObject {
                put("fingerprint", stamp.fingerprint); put("checkedAt", stamp.checkedAt)
            }) }
        })
    }.toString().toByteArray(Charsets.UTF_8)

    override fun close() {
        closed = true
        guards.close()
        vault.close(); freshness.close(); stamps = emptyMap()
    }
    override fun toString() = "ProfileStorage([REDACTED])"
}
