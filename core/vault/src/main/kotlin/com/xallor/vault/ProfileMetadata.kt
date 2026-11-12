package com.xallor.vault

import com.xallor.model.TokenEntry
import com.xallor.model.validLabel
import kotlinx.serialization.json.*
import java.util.UUID

/** Portable display cache inside the existing opaque extension container. No adapter/HTTP dependency. */
data class ProviderProfile(val provider: String, val host: String, val remoteId: String, val login: String,
                           val issuer: String, val account: String, val fetchedAt: Long, val paused: Boolean = false) {
    init {
        require(provider.matches(Regex("[a-z][a-z0-9-]{0,63}")))
        require(host.length <= 253 && host.matches(Regex("[a-z0-9]+(?:[.-][a-z0-9]+)*")))
        require(remoteId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        require(validLabel(login) && validLabel(issuer, true) && validLabel(account) && fetchedAt >= 0)
    }
    override fun toString() = "ProviderProfile([REDACTED])"
}

object ProfileMetadata {
    private const val PREFIX = "xallor.profile."
    private val fields = setOf("version","associationKind","provider","host","remoteId","login","issuer","account","fetchedAt","paused")
    fun key(id: String): String { UUID.fromString(id); return PREFIX+id }
    fun entryId(key: String): String? = key.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)
        ?.takeIf { runCatching { UUID.fromString(it); true }.getOrDefault(false) }
    fun read(document: VaultDocument, token: TokenEntry): ProviderProfile? = decode(document.extensions[key(token.id)])
        ?.takeIf { it.issuer == token.issuer && it.account == token.accountLabel }
    fun display(document: VaultDocument, token: TokenEntry): String =
        token.accountAlias?.takeIf { it.isNotBlank() } ?: read(document,token)?.login ?: token.accountLabel
    fun decode(value: JsonElement?): ProviderProfile? {
        val obj = value as? JsonObject ?: return null
        return runCatching {
        fun text(name:String) = obj.getValue(name).jsonPrimitive.let { require(it.isString);it.content }
        fun number(name:String) = obj.getValue(name).jsonPrimitive.let { require(!it.isString);it.long }
        require(number("version")==1L && text("associationKind")=="label_lookup")
        val paused=obj.getValue("paused").jsonPrimitive.let { require(!it.isString);it.boolean }
        ProviderProfile(text("provider"),text("host"),text("remoteId"),text("login"),text("issuer"),text("account"),number("fetchedAt"),paused)
        }.getOrNull()
    }
    private fun encode(value: ProviderProfile) = buildJsonObject {
        put("version",1);put("associationKind","label_lookup");put("provider",value.provider);put("host",value.host)
        put("remoteId",value.remoteId);put("login",value.login);put("issuer",value.issuer);put("account",value.account)
        put("fetchedAt",value.fetchedAt);put("paused",value.paused)
    }
    /** Unknown versions and existing identities cannot be replaced by an automatic lookup. */
    fun put(document: VaultDocument, id: String, value: ProviderProfile): VaultDocument {
        val token=requireNotNull(document.entries.find { it.id==id })
        require(value.issuer==token.issuer && value.account==token.accountLabel)
        val old=document.extensions[key(id)]
        if(old!=null) {
            val parsed=requireNotNull(decode(old))
            require(parsed.provider==value.provider && parsed.host==value.host && parsed.remoteId==value.remoteId &&
                parsed.issuer==value.issuer && parsed.account==value.account)
        }
        val payload=JsonObject((old?.jsonObject.orEmpty())+encode(value))
        return document.copyOwned(extensions=JsonObject(document.extensions+(key(id) to payload)))
    }
    fun keep(extensions: JsonObject, ids: Set<String>) = JsonObject(extensions.filter { (k,_) -> entryId(k)?.let { it in ids } ?: true })
    /** Import only selected metadata and remap opaque future-version payloads without interpreting them. */
    fun restored(current: JsonObject,incoming: JsonObject,mapping: Map<String,String>): JsonObject {
        val next=(incoming.filterKeys { entryId(it)==null }+current).toMutableMap()
        mapping.forEach { (old,new) -> incoming[key(old)]?.let { if(key(new) !in current) next[key(new)]=it } }
        return JsonObject(next)
    }
    data class Automatic(val value: JsonElement?)
    /** Cache conflicts must not ask users to choose a username. Unknown fields retain normal conflict handling. */
    fun automatic(base: JsonElement?,local: JsonElement?,remote: JsonElement?): Automatic? {
        fun known(value:JsonElement?) = value==null || (value is JsonObject && value.keys==fields && decode(value)!=null)
        if(!known(base)||!known(local)||!known(remote)) return null
        if(local==null||remote==null) return Automatic(null)
        val l=checkNotNull(decode(local));val r=checkNotNull(decode(remote))
        if(l.provider!=r.provider||l.host!=r.host||l.remoteId!=r.remoteId||l.issuer!=r.issuer||l.account!=r.account) return Automatic(null)
        val winner=listOf(l,r).maxWith(compareBy<ProviderProfile> { it.fetchedAt }.thenBy { it.paused }.thenBy { it.login })
        return Automatic(encode(winner))
    }
}
