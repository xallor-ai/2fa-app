package com.xallor.protocol

import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlin.test.*
import org.junit.jupiter.api.Test

class SyncProtocolTest {
    private val id="11111111-1111-4111-8111-111111111111"
    private val scope=AccountScope(id,"22222222-2222-4222-8222-222222222222")
    private val version=SyncVersion(id,1,0)
    private val proof=WireBytes.encode(ByteArray(32))
    @Test fun `mutations reserve a representable successor and authorize uses the same epoch range`() {
        val payload = SyncPayload.encode(ByteArray(58))
        val lastWrite = SyncWrite(version.copy(revision = MAX_JSON_SAFE_INTEGER - 1), id, payload)
        assertEquals(lastWrite, AuthJson.json.decodeFromString<SyncWrite>(AuthJson.json.encodeToString(lastWrite)))
        assertFailsWith<IllegalArgumentException> { SyncWrite(version.copy(revision = MAX_JSON_SAFE_INTEGER), id, payload) }
        val lastClear = SyncClear(version.copy(epoch = MAX_JSON_SAFE_INTEGER - 1), id, proof)
        assertEquals(lastClear, AuthJson.json.decodeFromString<SyncClear>(AuthJson.json.encodeToString(lastClear)))
        assertFailsWith<IllegalArgumentException> { SyncClear(version.copy(epoch = MAX_JSON_SAFE_INTEGER), id, proof) }
        assertEquals(MAX_JSON_SAFE_INTEGER, SyncAuthorize(id, MAX_JSON_SAFE_INTEGER, proof).epoch)
        assertFailsWith<IllegalArgumentException> { SyncAuthorize(id, MAX_JSON_SAFE_INTEGER + 1, proof) }
    }

    @Test fun `wire states round trip and ciphertext and proof strings are redacted`() {
        val empty=SyncSnapshot(SyncHead(scope,version,false))
        assertEquals(empty,AuthJson.json.decodeFromString<SyncSnapshot>(AuthJson.json.encodeToString(empty)))
        val payload=SyncPayload.encode(ByteArray(58))
        val snapshot=SyncSnapshot(empty.head.copy(version=version.copy(revision=1),enabled=true),payload)
        assertEquals(snapshot,AuthJson.json.decodeFromString<SyncSnapshot>(AuthJson.json.encodeToString(snapshot)))
        val authorize=SyncAuthorize(id,1,proof)
        val write=SyncWrite(version,id,payload)
        val clear=SyncClear(version,id,proof)
        val receipt=SyncReceipt(snapshot.head,id)
        assertEquals(authorize,AuthJson.json.decodeFromString<SyncAuthorize>(AuthJson.json.encodeToString(authorize)))
        assertEquals(write,AuthJson.json.decodeFromString<SyncWrite>(AuthJson.json.encodeToString(write)))
        assertEquals(clear,AuthJson.json.decodeFromString<SyncClear>(AuthJson.json.encodeToString(clear)))
        assertEquals(receipt,AuthJson.json.decodeFromString<SyncReceipt>(AuthJson.json.encodeToString(receipt)))
        listOf(snapshot,authorize,write,clear).forEach { assertTrue(it.toString().endsWith("([REDACTED])")) }
    }
    @Test fun `bounds overflow noncanonical payload and contradictory statuses are rejected`() {
        assertFails { SyncVersion("bad",1,0) }; assertFails { version.copy(epoch=0) }; assertFails { version.copy(revision=-1) }
        assertFails { SyncHead(scope,version,true,true) }
        assertFails { SyncSnapshot(SyncHead(scope,version.copy(revision=1),true)) }
        assertFails { SyncSnapshot(SyncHead(scope,version,true),SyncPayload.encode(ByteArray(58))) }
        assertFails { SyncAuthorize(id,0,proof) }; assertFails { SyncAuthorize(id,1,"bad") }
        assertFails { SyncClear(version.copy(epoch=Long.MAX_VALUE),id,proof) }
        assertFails { SyncWrite(version.copy(revision=Long.MAX_VALUE),id,SyncPayload.encode(ByteArray(58))) }
        assertFails { SyncVersion(id,MAX_JSON_SAFE_INTEGER+1,0) }
        assertFails { SyncVersion(id,1,MAX_JSON_SAFE_INTEGER+1) }
        assertEquals(MAX_JSON_SAFE_INTEGER,SyncVersion(id,MAX_JSON_SAFE_INTEGER,MAX_JSON_SAFE_INTEGER).revision)
        assertFails { SyncReceipt(SyncHead(scope,version,false),"bad") }
        for(payload in listOf("", "@".repeat(78),"A".repeat(77)+"B","A".repeat(77)+"=")) assertFails { SyncPayload.decode(payload) }
        assertFails { SyncPayload.encode(ByteArray(57)) }; assertFails { SyncPayload.encode(ByteArray(SyncPayload.MAX_CIPHERTEXT+1)) }
        val largest=ByteArray(SyncPayload.MAX_CIPHERTEXT) { 1 }
        assertContentEquals(largest,SyncPayload.decode(SyncPayload.encode(largest)))
        assertFails { SyncPayload.decode(SyncPayload.encode(largest)+"A") }
        assertFails { AuthJson.json.decodeFromString<SyncVersion>("{\"generation\":\"$id\",\"epoch\":1,\"revision\":0,\"secret\":\"bad\"}") }
    }
}
