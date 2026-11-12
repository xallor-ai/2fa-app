package com.xallor.app

import android.os.Process
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.WRITE

/** Android-test APK only, launched as a separate run-as/app_process lock holder. */
object RecoveryFileGate {
    @JvmStatic fun main(args:Array<String>) {
        check(args.size==3)
        val root=File(args[0]).canonicalFile
        val evidence=File(args[1]).canonicalFile
        val phase=args[2]
        check(root.name=="no_backup" && root.parentFile.name=="com.xallor.app.debug")
        check(evidence==root.parentFile.resolve("files/test-evidence").canonicalFile)
        check(phase in setOf("recovery-before","recovery-after"))
        check(root.resolve("active-vault.lock").isFile && evidence.isDirectory)
        val held=evidence.resolve("$phase-held.json").toPath()
        check(!Files.exists(held))
        FileChannel.open(root.resolve("active-vault.lock").toPath(),WRITE).use { channel -> channel.lock().use {
            val temporary=held.resolveSibling(held.fileName.toString()+".tmp")
            temporary.toFile().writeText(JSONObject().put("phase",phase).put("stage","held")
                .put("pid",Process.myPid()).put("uid",Process.myUid()).put("heldAt",SystemClock.elapsedRealtime()).toString())
            Files.move(temporary,held,ATOMIC_MOVE)
            val deadline=SystemClock.elapsedRealtime()+90000
            while(!evidence.resolve("$phase-release.txt").exists()) {
                check(SystemClock.elapsedRealtime()<deadline) {"Host did not release owned recovery lock"}
                Thread.sleep(20)
            }
        } }
        evidence.resolve("$phase-gate-exited.json").writeText(JSONObject().put("passed",true).put("pid",Process.myPid()).toString())
    }
}
