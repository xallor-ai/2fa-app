package com.xallor.otp

import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import kotlin.test.*

class Base32Test {
    @TestFactory fun canonicalVectors() = listOf(
        "f" to "MY======", "fo" to "MZXQ====", "foo" to "MZXW6===",
        "foob" to "MZXW6YQ=", "fooba" to "MZXW6YTB", "foobar" to "MZXW6YTBOI======",
    ).map { (plain, encoded) -> dynamicTest("RFC4648 length ${plain.length}") {
        assertContentEquals(plain.toByteArray(), Base32.decode(encoded))
        assertContentEquals(plain.toByteArray(), Base32.decode(encoded.trimEnd('=').lowercase()))
        assertEquals(encoded.trimEnd('='), Base32.encode(plain.toByteArray()))
    } }

    @TestFactory fun malformedInputs() = listOf("", "A", "AAA", "AAAAAA", "MZ", "MY=", "MY======A", "MY=======" , "M0======", "MY ======", "MY======\n", "ＡＡ").mapIndexed { index, text ->
        dynamicTest("Malformed input $index") { assertFailsWith<IllegalArgumentException> { Base32.decode(text) } }
    }

    @Test fun `all bytes round trip`() {
        for (size in 1..128) {
            val bytes = ByteArray(size) { (it * 53).toByte() }
            assertContentEquals(bytes, Base32.decode(Base32.encode(bytes)))
        }
    }
}

