package com.xallor.app

import java.util.Base64

/** Public, synthetic protobuf fixtures; not evidence of official-app interoperability. */
internal object MigrationFixtures {
    private fun integer(field: Int, value: Int) = byteArrayOf((field * 8).toByte(), value.toByte())
    private fun field(field: Int, bytes: ByteArray): ByteArray {
        val size = if (bytes.size < 128) byteArrayOf(bytes.size.toByte()) else byteArrayOf(((bytes.size and 127) or 128).toByte(), (bytes.size shr 7).toByte())
        return byteArrayOf((field * 8 + 2).toByte()) + size + bytes
    }
    private fun entry(name: String, secret: String = "12345678901234567890", type: Int = 2) =
        field(1, secret.toByteArray()) + field(2, name.toByteArray()) + field(3, "GitHub".toByteArray()) + integer(4, 1) + integer(5, 1) + integer(6, type)
    fun page(index: Int, batch: Int = 42): String {
        val entries = if (index == 0) listOf(entry("first"), entry("hotp", type = 1))
            else listOf(entry("second", "ABCDEFGHIJ1234567890"), entry("duplicate"))
        val bytes = entries.fold(byteArrayOf()) { all, item -> all + field(1, item) } + integer(2, 1) + integer(3, 2) + integer(4, index) + integer(5, batch)
        return "otpauth-migration://offline?data=" + Base64.getEncoder().encodeToString(bytes)
    }
}
