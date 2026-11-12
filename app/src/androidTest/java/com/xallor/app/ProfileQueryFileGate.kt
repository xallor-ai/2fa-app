package com.xallor.app

import android.os.Process
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.WRITE

/** Standby same-UID process: locks the real journal only after the real lookup starts. */
object ProfileQueryFileGate {
    @JvmStatic fun main(args:Array<String>) {
        check(args.size==2)
        val home=File(args[0]).canonicalFile;val evidence=File(args[1]).canonicalFile
        check(home.name=="no_backup" && home.parentFile.name=="com.xallor.app.debug")
        check(evidence==home.parentFile.resolve("files/test-evidence").canonicalFile && evidence.isDirectory)
        fun marker(name:String,held:Boolean) = DeletionCutFiles.write(evidence.resolve("profile-gate-$name.json"),JSONObject()
            .put("pid",Process.myPid()).put("uid",Process.myUid()).put("held",held).put("at",SystemClock.elapsedRealtime()))
        val release=evidence.resolve("profile-gate-release.txt");val trigger=evidence.resolve("profile-gate-trigger.txt")
        marker("ready",false)
        val deadline=SystemClock.elapsedRealtime()+120000
        while(!trigger.isFile && !release.isFile) {check(SystemClock.elapsedRealtime()<deadline);Thread.sleep(10)}
        if(!release.isFile) {
            val lock=home.resolve("vault-state/state.bin.lock");check(lock.isFile && lock.canonicalFile==lock.absoluteFile)
            FileChannel.open(lock.toPath(),WRITE).use {channel->channel.lock().use {
                marker("held",true)
                while(!release.isFile) {check(SystemClock.elapsedRealtime()<deadline);Thread.sleep(10)}
            }}
        }
        marker("exited",false)
    }
}
