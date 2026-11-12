package com.xallor.app

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

/** Public poison bytes: deliberately not a path and never used to resolve a directory. */
internal object RecoverySelectorFixture {
    fun state():String=(InstrumentationRegistry.getArguments().getString("selectorState") ?: "legacy").also {
        check(it in setOf("legacy","damaged","missing"))
    }
    fun damagedBytes()="corrupt-selector/../../outside".toByteArray(Charsets.US_ASCII)+byteArrayOf(-1)
    fun retained(bytes:ByteArray)="XALLOR-RETAINED-SELECTOR-1\n".toByteArray(Charsets.US_ASCII)+byteArrayOf(1)+bytes
    fun missingRecord()="XALLOR-RETAINED-SELECTOR-1\n".toByteArray(Charsets.US_ASCII)+byteArrayOf(0)
    data class Sample(val exists:Boolean,val bytes:ByteArray) {
        fun same(other:Sample)=exists==other.exists && bytes.contentEquals(other.bytes)
    }
    fun sample(home:File):Sample {
        val path=home.resolve("active-vault").toPath()
        check(home.isDirectory)
        val attributes=try {Files.readAttributes(path,BasicFileAttributes::class.java,NOFOLLOW_LINKS)}
            catch(_:NoSuchFileException) {return Sample(false,byteArrayOf())}
        check(attributes.isRegularFile && !attributes.isSymbolicLink)
        return Sample(true,Files.readAllBytes(path))
    }
}
