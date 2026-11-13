package com.xallor.server

import org.junit.jupiter.api.Test
import kotlin.test.*

class ClientAddressPolicyTest {
    @Test fun `default and nonallowlisted peers cannot rotate identity with headers`() {
        for(policy in listOf(ClientAddressPolicy.configured(false),ClientAddressPolicy.configured(true,"192.0.2.1"))) {
            assertEquals("127.0.0.1",policy.resolve("127.0.0.1",listOf("198.51.100.9")))
            assertEquals("127.0.0.1",policy.resolve("127.0.0.1",listOf("bad","chain")))
        }
    }
    @Test fun `proxy declaration alone trusts no headers and missing identity retains peer for probes`() {
        assertEquals("127.0.0.1",ClientAddressPolicy.configured(true).resolve("127.0.0.1",listOf("198.51.100.9")))
        assertEquals("127.0.0.1",ClientAddressPolicy.configured(true,"127.0.0.1").resolve("127.0.0.1",null))
    }
    @Test fun `trusted values are literal normalized and IPv4 mapped forms share a bucket`() {
        val policy=ClientAddressPolicy.configured(true,"127.0.0.1, ::1")
        assertEquals("192.0.2.1",policy.resolve("127.0.0.1",listOf(" 192.0.2.1 ")))
        assertEquals("192.0.2.1",policy.resolve("::1",listOf("::ffff:192.0.2.1")))
        assertEquals(policy.resolve("::1",listOf("2001:DB8::1")),policy.resolve("::1",listOf("2001:db8:0:0:0:0:0:1")))
    }
    @Test fun `trusted malformed duplicate host port zone and chain values are rejected`() {
        val policy=ClientAddressPolicy.configured(true,"127.0.0.1")
        for(values in listOf(emptyList(),listOf("192.0.2.1","192.0.2.2"))+
            listOf("", "localhost","2130706433","127.1","0177.0.0.1","256.0.0.1","192.0.2.1:80","[::1]","::1%eth0","1::2::3","2001:db8::1, ::1","a".repeat(65)).map {listOf(it)}) {
            val error=assertFailsWith<ApiError> {policy.resolve("127.0.0.1",values)}
            assertEquals(400,error.status);assertEquals("invalid_client_address",error.code)
        }
    }
    @Test fun `configuration requires explicit trust and literal bounded exact peers`() {
        assertFails {ClientAddressPolicy.configured(false,"127.0.0.1")}
        for(value in listOf("localhost","127.0.0.0/8",",","127.0.0.1,",List(33) {"127.0.0.1"}.joinToString(","),"a".repeat(2049))) {
            assertFails {ClientAddressPolicy.configured(true,value)}
        }
    }
}
