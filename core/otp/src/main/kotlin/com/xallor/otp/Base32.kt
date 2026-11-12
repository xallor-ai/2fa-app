package com.xallor.otp

import java.io.ByteArrayOutputStream

/** Canonical RFC 4648 Base32, accepting lowercase and optional correct padding. */
object Base32 {
    private const val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun decode(text: String): ByteArray {
        require(text.isNotEmpty() && text.length <= 256) { "Invalid Base32 length" }
        val firstPad = text.indexOf('=').let { if (it < 0) text.length else it }
        val body = text.substring(0, firstPad)
        val remainder = body.length % 8
        require(remainder in listOf(0, 2, 4, 5, 7)) { "Invalid Base32 length" }
        if (firstPad != text.length) {
            require(text.length % 8 == 0 && text.length - firstPad in 1..6 && text.substring(firstPad).all { it == '=' }) {
                "Invalid Base32 padding"
            }
        }
        var buffer = 0
        var bits = 0
        val result = ByteArrayOutputStream()
        body.forEach { char ->
            val upper = if (char in 'a'..'z') char.uppercaseChar() else char
            val n = alphabet.indexOf(upper)
            require(n >= 0) { "Invalid Base32 character" }
            buffer = (buffer shl 5) or n
            bits += 5
            if (bits >= 8) {
                bits -= 8
                result.write((buffer shr bits) and 255)
            }
            buffer = buffer and ((1 shl bits) - 1)
        }
        require(buffer == 0) { "Noncanonical Base32 tail" }
        return result.toByteArray()
    }

    fun encode(bytes: ByteArray): String {
        var buffer = 0
        var bits = 0
        return buildString {
            for (byte in bytes) {
                buffer = (buffer shl 8) or (byte.toInt() and 255)
                bits += 8
                while (bits >= 5) {
                    bits -= 5
                    append(alphabet[(buffer shr bits) and 31])
                }
                buffer = buffer and ((1 shl bits) - 1)
            }
            if (bits > 0) append(alphabet[(buffer shl (5 - bits)) and 31])
        }
    }
}

