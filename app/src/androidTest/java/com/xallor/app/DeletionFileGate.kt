package com.xallor.app

import android.os.Process
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.WRITE

/** Separate test-APK app_process; owns a real production journal FileChannel lock only. */
object DeletionFileGate {
    @JvmStatic fun main(args:Array<String>) {
        check(args.size==2)
        val home=File(args[0]).canonicalFile;val evidence=File(args[1]).canonicalFile
        check(home.name=="no_backup" && home.parentFile.name=="com.xallor.app.debug")
        check(evidence==home.parentFile.resolve("files/test-evidence").canonicalFile && evidence.isDirectory)
        val lock=home.resolve("vault-state/state.bin.lock")
        check(lock.isFile && lock.canonicalFile==lock.absoluteFile)
        check(!evidence.resolve("delete-before-lock-held.json").exists())
        FileChannel.open(lock.toPath(),WRITE).use { channel->channel.lock().use {
            val held=evidence.resolve("delete-before-lock-held.json").toPath()
            val temporary=held.resolveSibling(held.fileName.toString()+".tmp")
            temporary.toFile().writeText(JSONObject().put("pid",Process.myPid()).put("uid",Process.myUid())
                .put("lockRelative","vault-state/state.bin.lock").put("heldAt",SystemClock.elapsedRealtime()).toString())
            Files.move(temporary,held,ATOMIC_MOVE)
            val deadline=SystemClock.elapsedRealtime()+90000
            while(!evidence.resolve("delete-before-lock-release.txt").exists()) {
                check(SystemClock.elapsedRealtime()<deadline) {"Owned deletion file gate timed out"}
                Thread.sleep(20)
            }
        } }
        evidence.resolve("delete-before-lock-gate-exited.json").writeText(JSONObject().put("passed",true).put("pid",Process.myPid()).toString())
    }
}
