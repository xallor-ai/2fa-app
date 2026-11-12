package com.xallor.app

import android.content.ClipboardManager
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Read-only diagnostics of the real OS clipboard. No contents, OTP, URI,
 * label text or content digest are written; the digest is an in-memory equality guard only. */
internal class ClipboardObservations(private val manager:ClipboardManager,private val output:File):Closeable {
    private val events=JSONArray()
    private val guard=Any()
    @Volatile private var closed=false
    private var lastOwned:ByteArray?=null
    private val listener=ClipboardManager.OnPrimaryClipChangedListener {observe("changed")}
    init {manager.addPrimaryClipChangedListener(listener)}
    private fun observe(reason:String) {
        if(closed) return
        val event=JSONObject().put("reason",reason).put("uptimeMillis",android.os.SystemClock.elapsedRealtime())
        try {
            val clip=manager.primaryClip
            val snapshot=clip?.description;val lightweight=manager.primaryClipDescription
            fun description(d:android.content.ClipDescription?):JSONObject {
                val label=d?.label?.toString()
                return JSONObject().put("present",d!=null).put("extrasPresent",d?.extras!=null)
                    .put("sensitive",d?.extras?.getBoolean("android.content.extra.IS_SENSITIVE",false) ?: false)
                    .put("labelClass",when {label==null->"none";label.startsWith("xallor-")->"xallor";label=="host clipboard"->"host clipboard";else->"other"})
            }
            event.put("clipDescription",description(snapshot)).put("lightweightDescription",description(lightweight))
            val text=clip?.takeIf {it.itemCount>0}?.getItemAt(0)?.text
            event.put("textPresent",text!=null).put("uriPresent",clip?.takeIf {it.itemCount>0}?.getItemAt(0)?.uri!=null)
            if(text!=null && text.length<=4096) {
                val raw=text.toString().toByteArray()
                val digest=try {MessageDigest.getInstance("SHA-256").digest(raw)} finally {raw.fill(0)}
                try {
                    synchronized(guard) {
                        if(!closed) {
                            event.put("matchesLastOwnedText",lastOwned?.let {MessageDigest.isEqual(it,digest)} ?: false)
                            if(snapshot?.label?.toString()?.startsWith("xallor-")==true) {lastOwned?.fill(0);lastOwned=digest.copyOf()}
                        }
                    }
                } finally {digest.fill(0)}
            }
        } catch(e:Exception) {event.put("errorType",e.javaClass.simpleName)}
        synchronized(guard) {if(!closed && events.length()<64) events.put(event)}
    }
    fun sample(reason:String) {observe(reason);synchronized(guard) {output.writeText(JSONObject().put("events",events).put("contentsRecorded",false).toString(2))}}
    override fun close() {
        // Do not hold our buffer lock while entering ClipboardManager's listener lock.
        synchronized(guard) {closed=true}
        manager.removePrimaryClipChangedListener(listener)
        synchronized(guard) {
            lastOwned?.fill(0);lastOwned=null
            output.writeText(JSONObject().put("events",events).put("contentsRecorded",false).toString(2))
        }
    }
}
