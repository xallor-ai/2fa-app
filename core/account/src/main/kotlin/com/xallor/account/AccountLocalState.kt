package com.xallor.account

import com.xallor.protocol.*
import kotlinx.serialization.json.*
import java.io.Closeable
import java.net.URI
import java.nio.ByteBuffer

/** Owned local state. Plaintext encoding must only be passed to the device encrypted store. */
class AccountLocalState(val origin: String = "", val session: SessionReply? = null,
    val bundle: AccountKeyBundle? = null, val root: AccountVaultKey? = null,
    val recovery: RecoveryKey? = null, val syncEnabled: Boolean = true) : Closeable {
    init {
        require((session==null)==(bundle==null)) { "Invalid local account state" }
        if (session==null) require(origin.isEmpty() && root==null && recovery==null) { "Invalid signed out state" }
        else {
            val uri = URI(origin)
            require(origin.length<=512 && uri.host!=null && uri.userInfo==null && uri.query==null && uri.fragment==null &&
                uri.path=="/" && (uri.scheme=="https" || uri.scheme=="http" && uri.host in setOf("127.0.0.1","[::1]"))) { "Invalid account origin" }
            require(bundle!!.scope==session.account.scope && session.account.keyRevision>0) { "Invalid account identity" }
            require(session.account.email==AccountInput.email(session.account.email) && session.account.nickname==AccountInput.nickname(session.account.nickname)) { "Invalid account identity" }
            WireBytes.decode(session.accessToken,32).fill(0); WireBytes.decode(session.refreshToken,32).fill(0)
            require(session.expiresAt>0 && session.refreshExpiresAt>=session.expiresAt) { "Invalid account expiry" }
            require(root==null || root.scope==bundle.scope) { "Invalid root identity" }
            require(recovery==null || root!=null) { "Recovery key without root" }
        }
    }
    fun copyOwned(origin: String = this.origin, session: SessionReply? = this.session, bundle: AccountKeyBundle? = this.bundle,
        root: AccountVaultKey? = this.root, recovery: RecoveryKey? = this.recovery, syncEnabled: Boolean = this.syncEnabled): AccountLocalState {
        val rootCopy = root?.useKey { AccountVaultKey(root.scope,it) }
        var recoveryCopy: RecoveryKey? = null
        try {
            recoveryCopy = recovery?.export()?.let { try { RecoveryKey.parse(it) } finally { it.fill('\u0000') } }
            return AccountLocalState(origin,session,bundle,rootCopy,recoveryCopy,syncEnabled)
        } catch (failure: Exception) { rootCopy?.close(); recoveryCopy?.close(); throw failure }
    }
    override fun close() { root?.close(); recovery?.close() }
    override fun toString() = "AccountLocalState([REDACTED])"
}

object AccountLocalCodec {
    const val MAX_BYTES = 12_288
    private val fields = setOf("version","origin","session","bundle","root","recovery","syncEnabled")
    fun encode(state: AccountLocalState): ByteArray = buildJsonObject {
        put("version",1); put("origin",state.origin); put("syncEnabled",state.syncEnabled)
        put("session",state.session?.let { AuthJson.json.encodeToJsonElement(it) } ?: JsonNull)
        put("bundle",state.bundle?.let { AuthJson.json.encodeToJsonElement(it) } ?: JsonNull)
        put("root",state.root?.useKey { JsonPrimitive(WireBytes.encode(it)) } ?: JsonNull)
        put("recovery",state.recovery?.export()?.let { try { JsonPrimitive(String(it)) } finally { it.fill('\u0000') } } ?: JsonNull)
    }.toString().toByteArray(Charsets.UTF_8).also { if (it.size>MAX_BYTES) { it.fill(0); throw IllegalArgumentException("Local account exceeds limit") } }

    fun decode(bytes: ByteArray): AccountLocalState {
        var root: AccountVaultKey? = null
        var recovery: RecoveryKey? = null
        try {
            require(bytes.size in 1..MAX_BYTES)
            val value = AuthJson.json.parseToJsonElement(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()).jsonObject
            val version=value.getValue("version").jsonPrimitive
            require(value.keys==fields && !version.isString && version.int==1)
            fun text(key: String): String { val item=value.getValue(key).jsonPrimitive; require(item.isString); return item.content }
            val session = value.getValue("session").takeUnless { it==JsonNull }?.let { AuthJson.json.decodeFromJsonElement<SessionReply>(it) }
            val bundle = value.getValue("bundle").takeUnless { it==JsonNull }?.let { AuthJson.json.decodeFromJsonElement<AccountKeyBundle>(it) }
            if (value.getValue("root")!=JsonNull) {
                val raw = WireBytes.decode(text("root"),32)
                root = try { AccountVaultKey(requireNotNull(bundle).scope,raw) } finally { raw.fill(0) }
            }
            if (value.getValue("recovery")!=JsonNull) {
                val chars = text("recovery").toCharArray()
                recovery = try { RecoveryKey.parse(chars) } finally { chars.fill('\u0000') }
            }
            val sync = value.getValue("syncEnabled").jsonPrimitive
            require(!sync.isString)
            return AccountLocalState(text("origin"),session,bundle,root,recovery,sync.boolean)
        } catch (_: Exception) {
            root?.close(); recovery?.close()
            throw IllegalArgumentException("Invalid local account state")
        }
    }
}
