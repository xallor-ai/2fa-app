package com.xallor.profile.storage

import com.xallor.model.*
import com.xallor.vault.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.*

class ProfileTargetsTest {
    private val id=UUID(0,1).toString()
    private val group=UUID(0,2).toString()
    private fun doc(seed: Byte=7,issuer: String="GitHub",account: String="original",alias: String?=null,
                    parameters: OtpParameters=OtpParameters(),groupId: String?=null,icon: String?=null,
                    extra: JsonObject=JsonObject(emptyMap())) = VaultDocument(listOf(TokenEntry(issuer,account,
        SecretBytes(ByteArray(20){seed}),parameters,id,alias,groupId,icon)),
        groups=listOf(TokenGroup(group,"Work")),extensions=extra)
    private val checked: (String,ProviderProfile)->Long = {_,value->value.fetchedAt}

    @Test fun `stable token revision ignores document revision but checks every credential and display field`() {
        ProfileTargets().use { guards -> doc().use { source ->
            val target=checkNotNull(guards.target(1,source,id,checked))
            source.copyOwned(extensions=buildJsonObject {put("other",true)}).use { same ->
                assertEquals(target,guards.target(9,same,id,checked));assertTrue(guards.matches(target,same,checked))
            }
            val changes=listOf(doc(seed=8),doc(issuer="Other"),doc(account="other"),doc(alias="mine"),doc(alias=""),
                doc(parameters=OtpParameters(OtpAlgorithm.SHA256)),doc(parameters=OtpParameters(digits=8)),
                doc(parameters=OtpParameters(periodSeconds=60)),doc(groupId=group),doc(icon="github"))
            try { changes.forEach { assertFalse(guards.matches(target,it,checked)) } }
            finally {changes.forEach {it.close()}}
            assertNull(guards.target(8,source,id,checked))
            assertEquals(listOf(target),guards.targets(10,source,checked))
            assertFalse(guards.matches(target.copy(revision=target.revision+1),source,checked))
            guards.invalidate(id);assertFalse(guards.matches(target,source,checked))
            val renewed=checkNotNull(guards.target(10,source,id,checked));assertNotEquals(target.revision,renewed.revision)
            assertFalse(guards.toString().contains("original"))
            guards.close();assertNull(guards.target(11,source,id,checked));assertTrue(guards.targets(11,source,checked).isEmpty())
            assertFalse(guards.matches(renewed,source,checked))
        } }
    }
    @Test fun `deletion invalidates guards and unknown profile versions never become candidates`() {
        ProfileTargets().use { guards -> doc().use { source ->
            val original=checkNotNull(guards.target(1,source,id,checked))
            VaultDocument().use { empty ->
                assertNull(guards.target(2,empty,id,checked));assertFalse(guards.matches(original,empty,checked))
            }
            val restored=checkNotNull(guards.target(3,source,id,checked));assertNotEquals(original.revision,restored.revision)
            val unknown=buildJsonObject {put(ProfileMetadata.key(id),buildJsonObject {put("version",999)})}
            doc(extra=unknown).use { future ->
                assertFalse(guards.matches(restored,future,checked));assertNull(guards.target(4,future,id,checked))
            }
            assertFalse(guards.matches(restored,source,checked))
        } }
    }
    @Test fun `binding and local checked timestamp participate without exporting fingerprints`() {
        ProfileTargets().use { guards -> doc().use { source ->
            val profile=ProviderProfile("github","api.github.com","123","renamed","GitHub","original",100)
            ProfileMetadata.put(source,id,profile).use { bound ->
                val target=checkNotNull(guards.target(1,bound,id,checked))
                assertEquals("123",target.binding!!.remoteId)
                assertFalse(guards.matches(target,bound) {_,_->200})
                val fresh=checkNotNull(guards.target(2,bound,id) {_,_->200})
                assertEquals(target.revision,fresh.revision);assertEquals(200,fresh.binding!!.fetchedAt)
                ProfileMetadata.put(bound,id,profile.copy(login="newer",fetchedAt=300)).use { updated ->
                    assertFalse(guards.matches(target,updated,checked))
                    val next=checkNotNull(guards.target(3,updated,id,checked))
                    assertNotEquals(target.revision,next.revision)
                }
            }
        } }
    }
}
