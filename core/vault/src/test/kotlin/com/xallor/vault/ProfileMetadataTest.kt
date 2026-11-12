package com.xallor.vault

import com.xallor.model.*
import com.xallor.otp.Totp
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.*

class ProfileMetadataTest {
    private fun id(n:Int)=UUID(0,n.toLong()).toString()
    private fun doc(alias:String?=null)=VaultDocument(listOf(TokenEntry("GitHub","original",SecretBytes(ByteArray(20){7}),id=id(1),accountAlias=alias)))
    private fun profile(login:String="latest",at:Long=100)=ProviderProfile("github","api.github.com","123",login,"GitHub","original",at)
    @Test fun `portable cache changes display but not credential or alias`() {
        for(alias in listOf(null,"","my alias")) doc(alias).use { original ->
            ProfileMetadata.put(original,id(1),profile()).use { updated ->
                val before=original.entries.single();val after=updated.entries.single()
                assertEquals(alias?.takeIf {it.isNotBlank()} ?: "latest",ProfileMetadata.display(updated,after))
                assertEquals(before.id,after.id);assertEquals(before.accountLabel,after.accountLabel);assertEquals(before.accountAlias,after.accountAlias)
                assertEquals(before.parameters,after.parameters);assertEquals(Totp.generate(before.secret,before.parameters,123),Totp.generate(after.secret,after.parameters,123))
                val raw=VaultCodec.encode(updated)
                try {VaultCodec.decode(raw).use {assertEquals(profile(),ProfileMetadata.read(it,it.entries.single()))}} finally {raw.fill(0)}
                assertFalse(profile().toString().contains("latest"))
            }
        }
    }
    @Test fun `legacy unknown and mismatched cache fall back without dropping opaque data`() {
        doc().use { original ->
            assertEquals("original",ProfileMetadata.display(original,original.entries.single()))
            ProfileMetadata.put(original,id(1),profile()).use { valid ->
                val key=ProfileMetadata.key(id(1));val value=valid.extensions.getValue(key).jsonObject
                for(change in listOf("version" to JsonPrimitive(2),"version" to JsonPrimitive("1"),"paused" to JsonPrimitive("false"),
                    "login" to JsonPrimitive("bad\nname"),"issuer" to JsonPrimitive("Other"),"associationKind" to JsonPrimitive("owner"))) {
                    val unknown=JsonObject(value+change)
                    original.copyOwned(extensions=JsonObject(mapOf(key to unknown))).use { altered ->
                        assertEquals("original",ProfileMetadata.display(altered,altered.entries.single()))
                        VaultCodec.decode(VaultCodec.encode(altered)).use {assertEquals(unknown,it.extensions[key])}
                        assertFailsWith<IllegalArgumentException> {ProfileMetadata.put(altered,id(1),profile())}
                    }
                }
                val extended=JsonObject(value+("future" to buildJsonObject {put("v",1)}))
                valid.copyOwned(extensions=JsonObject(mapOf(key to extended))).use { old ->
                    ProfileMetadata.put(old,id(1),profile("changed",200)).use {assertEquals(extended["future"],it.extensions[key]!!.jsonObject["future"])}
                }
                assertFailsWith<IllegalArgumentException> {ProfileMetadata.put(valid,id(1),profile().copy(remoteId="456"))}
            }
        }
        assertNull(ProfileMetadata.decode(JsonPrimitive("bad")));assertNull(ProfileMetadata.decode(null))
        assertNull(ProfileMetadata.entryId("other"));assertNull(ProfileMetadata.entryId("xallor.profile.bad"))
    }
    @Test fun `selection and id remapping preserve only applicable opaque profiles`() {
        val one=ProfileMetadata.key(id(1));val two=ProfileMetadata.key(id(2));val three=ProfileMetadata.key(id(3))
        val incoming=buildJsonObject {put(one,buildJsonObject {put("version",99)});put(two,JsonPrimitive("unselected"));put("unknown",1)}
        val current=buildJsonObject {put(two,JsonPrimitive("current"));put("unknown",2)}
        val restored=ProfileMetadata.restored(current,incoming,mapOf(id(1) to id(3)))
        assertFalse(one in restored);assertEquals(incoming[one],restored[three]);assertEquals(current[two],restored[two]);assertEquals(JsonPrimitive(2),restored["unknown"])
        assertEquals(current[two],ProfileMetadata.restored(current,incoming,mapOf(id(1) to id(2)))[two])
        val kept=ProfileMetadata.keep(restored,setOf(id(3)));assertFalse(two in kept);assertTrue(three in kept);assertTrue("unknown" in kept)
    }
    @Test fun `known cache collisions converge while unknown fields need normal conflict handling`() {
        doc().use { d -> ProfileMetadata.put(d,id(1),profile()).use { a ->
            ProfileMetadata.put(d,id(1),profile("renamed",200)).use { b ->
                val key=ProfileMetadata.key(id(1));val first=a.extensions[key];val last=b.extensions[key]
                assertEquals(last,ProfileMetadata.automatic(null,first,last)!!.value)
                assertEquals(last,ProfileMetadata.automatic(null,last,first)!!.value)
                assertNull(ProfileMetadata.automatic(first,null,last)!!.value)
                val other=JsonObject(last!!.jsonObject+("remoteId" to JsonPrimitive("456")))
                assertNull(ProfileMetadata.automatic(first,first,other)!!.value)
                val future=JsonObject(last.jsonObject+("future" to JsonPrimitive(1)))
                assertNull(ProfileMetadata.automatic(first,first,future))
                assertNull(ProfileMetadata.automatic(JsonPrimitive(1),first,last))
            }
        } }
    }
    @Test fun `delete undo expiry and replacing undo window clean the right cache`() {
        doc().use { d -> ProfileMetadata.put(d,id(1),profile()).use { source ->
            DeletionHistory.delete(source,id(1),VaultTime(100,100,"boot")).use { deleted ->
                assertTrue(ProfileMetadata.key(id(1)) in deleted.extensions)
                DeletionHistory.undo(deleted,deleted.pendingUndo!!.operationId,VaultTime(101,101,"boot")).use { restored ->
                    assertEquals("latest",ProfileMetadata.display(restored,restored.entries.single()))
                }
                DeletionHistory.expire(deleted,VaultTime(10101,10101,"boot")).use {assertFalse(ProfileMetadata.key(id(1)) in it.extensions)}
            }
        } }
    }
    @Test fun `metadata constructors reject invalid identity and timestamps`() {
        for(change in listOf<()->Unit>({profile().copy(provider="Bad")},{profile().copy(host="https://evil")},{profile().copy(remoteId="../")},
            {profile().copy(login="")},{profile().copy(fetchedAt=-1)})) assertFailsWith<IllegalArgumentException>(block=change)
        doc().use {d->assertFailsWith<IllegalArgumentException>{ProfileMetadata.put(d,id(1),profile().copy(account="other"))}}
    }
    @Test fun `profile keys use the same UUID representations accepted by tokens`() {
        for (entryId in listOf("DEADBEEF-0000-0000-0000-000000000001","1-1-1-1-1")) {
            val key=ProfileMetadata.key(entryId)
            assertEquals(entryId,ProfileMetadata.entryId(key))
            val extra=buildJsonObject {put(key,JsonPrimitive("opaque"))}
            assertEquals(extra,ProfileMetadata.keep(extra,setOf(entryId)))
            assertTrue(ProfileMetadata.keep(extra,emptySet()).isEmpty())
            assertEquals(JsonPrimitive("opaque"),ProfileMetadata.restored(JsonObject(emptyMap()),extra,mapOf(entryId to id(2)))[ProfileMetadata.key(id(2))])
        }
    }
}
