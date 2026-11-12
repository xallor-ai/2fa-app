package com.xallor.importer

import com.xallor.model.*
import com.xallor.otp.Base32
import com.xallor.otp.Totp
import kotlin.test.*

class ManualTokenTest {
    private val seed="GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    @Test fun `manual defaults and grouped lowercase input match URI without fabricating scan provenance`() {
        ManualToken.create(" GitHub "," alex+work@example.com ",seed.lowercase().chunked(4).joinToString(" \t\r\n")).use {token->
            assertEquals(OtpParameters(),token.parameters)
            assertEquals("GitHub",token.issuer);assertEquals("alex+work@example.com",token.accountLabel)
            assertEquals("287082",Totp.generate(token.secret,token.parameters,59))
            OtpUri.parse(OtpUri.export(token)).use {copy->
                assertEquals(token.parameters,copy.parameters);assertEquals(token.accountLabel,copy.accountLabel)
                assertEquals(Totp.generate(token.secret,token.parameters,59),Totp.generate(copy.secret,copy.parameters,59))
            }
        }
        ManualToken.create("","用户 & ? # / % +",seed).use {token->
            OtpUri.parse(OtpUri.export(token)).use {copy->assertEquals(token.accountLabel,copy.accountLabel)}
        }
    }
    @Test fun `all algorithms use selected digits and period with RFC vectors and export round trip`() {
        val ascii="1234567890123456789012345678901234567890123456789012345678901234"
        val vectors=listOf(Triple(OtpAlgorithm.SHA1,20,"94287082"),Triple(OtpAlgorithm.SHA256,32,"46119246"),Triple(OtpAlgorithm.SHA512,64,"90693936"))
        vectors.forEach {(algorithm,length,expected)->
            for(digits in listOf(6,8)) ManualToken.create("服务","account",Base32.encode(ascii.take(length).toByteArray()),algorithm,digits,"30").use {token->
                assertEquals(expected.takeLast(digits),Totp.generate(token.secret,token.parameters,59))
                OtpUri.parse(OtpUri.export(token)).use {assertEquals(token.parameters,it.parameters)}
            }
        }
        for(period in listOf(1,45,60,86400)) ManualToken.create("","user",seed,period=period.toString()).use {token->
            assertEquals(period,token.parameters.periodSeconds)
            // Counter 1 equals the independently known SHA1 RFC counter-1 value.
            assertEquals("287082",Totp.generate(token.secret,token.parameters,period.toLong()))
        }
    }
    @Test fun `bad input never falls back to defaults and errors contain no submitted material`() {
        fun reject(error: ImportError,block: ()->Unit) {
            val failure=assertFailsWith<ImportException>(block=block)
            assertEquals(error,failure.error);assertEquals(error.name,failure.message);assertNull(failure.cause)
        }
        for(period in listOf("","0","86401","-1","+30","30.0"," 30","３０","1e3","999999999"))
            reject(ImportError.INVALID_PARAMETERS) {ManualToken.create("Service","user",seed,period=period)}
        reject(ImportError.INVALID_PARAMETERS) {ManualToken.create("Service","user",seed,digits=7)}
        for(label in listOf("", "  ", "u:ser", "u\nser", "u".repeat(257)))
            reject(ImportError.INVALID_LABEL) {ManualToken.create("Service",label,seed)}
        for(issuer in listOf("Ser:vice","Ser\nvice","s".repeat(257)))
            reject(ImportError.INVALID_LABEL) {ManualToken.create(issuer,"user",seed)}
        for(secret in listOf("", "MY", "not-a-secret", seed+"!", seed+"\u200B", "A".repeat(513), Base32.encode(ByteArray(129))))
            reject(ImportError.INVALID_SECRET) {ManualToken.create("Service","user",secret)}
    }
}
