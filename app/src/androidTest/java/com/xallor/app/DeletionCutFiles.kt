package com.xallor.app

import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest

internal data class CutFingerprint(val bytes:Long,val sha256:String)

internal object DeletionCutFiles {
    fun digest(file:File)=MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {"%02x".format(it)}
    fun snapshot(home:File):Map<String,CutFingerprint> {
        val journal=home.resolve("vault-state");check(journal.isDirectory)
        val files=journal.listFiles()!!.filter {it.name!="objects"}+journal.resolve("objects").listFiles()!!.toList()
        return files.sortedBy {it.absolutePath}.associate {file->
            check(file.isFile && !Files.isSymbolicLink(file.toPath()))
            val name=file.relativeTo(journal).invariantSeparatorsPath
            check(name.matches(Regex("(?:state[.]bin(?:[.]lock)?|ready[.]bin(?:[.]lock)?|[.]state[.]bin-[A-Za-z0-9_.-]+[.]tmp|objects/[a-f0-9-]{36}[.]bin)")))
            name to CutFingerprint(file.length(),digest(file))
        }
    }
    fun json(map:Map<String,CutFingerprint>)=JSONObject().also {out->map.forEach {(name,value)->out.put(name,JSONObject().put("bytes",value.bytes).put("sha256",value.sha256))}}
    fun decode(json:JSONObject)=json.keys().asSequence().associate {name->name to json.getJSONObject(name).let {CutFingerprint(it.getLong("bytes"),it.getString("sha256"))}}
    fun write(file:File,json:JSONObject) {
        val tmp=file.resolveSibling(file.name+".tmp")
        tmp.outputStream().use {it.write(json.toString(2).toByteArray());it.fd.sync()}
        Files.move(tmp.toPath(),file.toPath(),ATOMIC_MOVE)
    }
}
