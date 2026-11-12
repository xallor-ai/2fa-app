package com.xallor.app.clipboard

import java.util.UUID

/** Metadata-only attribution and elapsed-time policy; not an OS writer identity proof. */
internal object ClipboardLifetime {
    const val TTL_MILLIS=30000L
    data class Metadata(val owner:String?,val version:Int,val clockEpoch:String?,val created:Long,val expires:Long)
    sealed interface Action {
        data object Leave:Action
        data object Clear:Action
        data class Recheck(val remainingMillis:Long):Action
    }
    fun canonicalId(value:String?)=value!=null && runCatching {UUID.fromString(value).toString()==value}.getOrDefault(false)
    fun establish(read:()->String?,persist:(String,String)->Boolean,random:()->String={UUID.randomUUID().toString()}):String {
        val owner=read()?.takeIf(::canonicalId) ?: random().also {check(canonicalId(it))}
        // SharedPreferences can update its in-memory map despite a failed disk
        // commit. Force a changed generation on EVERY copy and confirm it before
        // publishing, rather than trusting the next cached read as durability.
        val proof=random();check(canonicalId(proof))
        check(persist(owner,proof)) {"Cannot establish clipboard attribution"}
        return owner
    }
    fun evaluate(expectedOwner:String?,label:String?,metadata:Metadata?,epoch:String,now:Long):Action {
        if(!canonicalId(expectedOwner) || metadata==null || metadata.owner!=expectedOwner || label==null ||
            !label.startsWith("xallor-") || !canonicalId(label.removePrefix("xallor-"))) return Action.Leave
        if(metadata.version!=1 || metadata.clockEpoch!=epoch || now<0 || metadata.created<0 ||
            metadata.created>Long.MAX_VALUE-TTL_MILLIS || metadata.expires!=metadata.created+TTL_MILLIS || now<metadata.created) return Action.Clear
        if(now>=metadata.expires) return Action.Clear
        return Action.Recheck(metadata.expires-now)
    }
}
