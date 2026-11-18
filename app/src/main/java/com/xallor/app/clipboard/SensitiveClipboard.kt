package com.xallor.app.clipboard

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.provider.Settings
import java.util.UUID

/** No copied text/URI is stored on disk. Stopped/background execution has no hard expiry guarantee. */
internal class SensitiveClipboard(context:Context) {
    private val app=context.applicationContext
    private val clipboard=app.getSystemService(ClipboardManager::class.java)
    private val preferences=app.getSharedPreferences("clipboard-attribution",Context.MODE_PRIVATE)
    private val handler=Handler(Looper.getMainLooper())
    private val clockEpoch=runCatching {"boot-${Settings.Global.getInt(app.contentResolver,Settings.Global.BOOT_COUNT)}"}.getOrElse {sessionEpoch}
    private val checkExpiry=Runnable {reconcile()}
    private fun storedOwner()=runCatching {preferences.getString("owner",null)}.getOrNull()?.takeIf(ClipboardLifetime::canonicalId)
    // Attribution publication must reject commit=false. KTX edit(commit=true) returns Unit.
    @SuppressLint("UseKtx")
    private fun owner():String=ClipboardLifetime.establish(::storedOwner,{owner,proof ->
        preferences.edit().putString("owner",owner).putString("write-generation",proof).commit()
    })
    fun publish(clip:ClipData) {
        check(Looper.myLooper()==Looper.getMainLooper())
        check(clip.description.label?.toString()?.let {it.startsWith("xallor-") && ClipboardLifetime.canonicalId(it.removePrefix("xallor-"))}==true)
        val attribution=owner()
        val created=SystemClock.elapsedRealtime()
        val deadline=Math.addExact(created,ClipboardLifetime.TTL_MILLIS)
        clip.description.extras=PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE",true)
            putString(OWNER,attribution);putInt(VERSION,1);putString(EPOCH,clockEpoch)
            putLong(CREATED,created);putLong(EXPIRES,deadline)
        }
        clipboard.setPrimaryClip(clip)
        handler.removeCallbacks(checkExpiry);handler.postDelayed(checkExpiry,(deadline-SystemClock.elapsedRealtime()).coerceAtLeast(0))
    }
    fun onForeground() {
        // Post-resume can precede focus, particularly when a dialog owns this UID's
        // window. Recheck once after focus settles as well as on real focus gain.
        handler.removeCallbacks(checkExpiry);handler.post(checkExpiry);handler.postDelayed(checkExpiry,200)
    }
    fun close() {handler.removeCallbacks(checkExpiry)}
    private fun reconcile() {
        val attribution=storedOwner() ?: return
        val description=runCatching {clipboard.primaryClipDescription}.getOrNull() ?: return
        val extras=description.extras
        val metadata=extras?.let {ClipboardLifetime.Metadata(it.getString(OWNER),it.getInt(VERSION,0),it.getString(EPOCH),
            it.getLong(CREATED,Long.MIN_VALUE),it.getLong(EXPIRES,Long.MIN_VALUE))}
        when(val action=ClipboardLifetime.evaluate(attribution,description.label?.toString(),metadata,clockEpoch,SystemClock.elapsedRealtime())) {
            ClipboardLifetime.Action.Leave -> Unit
            ClipboardLifetime.Action.Clear -> runCatching {clipboard.clearPrimaryClip()}
            is ClipboardLifetime.Action.Recheck -> {
                handler.removeCallbacks(checkExpiry);handler.postDelayed(checkExpiry,action.remainingMillis)
            }
        }
    }
    private companion object {
        const val OWNER="com.xallor.clipboard.owner"
        const val VERSION="com.xallor.clipboard.version"
        const val EPOCH="com.xallor.clipboard.clock"
        const val CREATED="com.xallor.clipboard.created"
        const val EXPIRES="com.xallor.clipboard.expires"
        // When BOOT_COUNT is unavailable this is an uncertain clock epoch, not
        // evidence of reboot. A new process cannot safely retain the old clip.
        val sessionEpoch="uncertain-process-${UUID.randomUUID()}"
    }
}
