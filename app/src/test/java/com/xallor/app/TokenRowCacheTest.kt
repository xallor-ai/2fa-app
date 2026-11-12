package com.xallor.app

import com.xallor.model.*
import com.xallor.otp.Totp
import com.xallor.vault.*
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class TokenRowCacheTest {
    private fun id(n:Int)=UUID(0,n.toLong()).toString()
    private fun token(n:Int=1,parameters:OtpParameters=OtpParameters(),seed:ByteArray="12345678901234567890".toByteArray(),alias:String?=null)=
        TokenEntry("GitHub","original-$n",SecretBytes(seed),parameters,id(n),accountAlias=alias)
    private fun actual(token:TokenEntry,time:Long)=Totp.generate(token.secret,token.parameters,time)

    @Test fun sameCounterReusesOtpButCountdownAndBoundaryStayCorrect() {
        var calls=0
        val cache=TokenRowCache {token,time->calls++;actual(token,time)}
        VaultDocument(listOf(token())).use {doc->
            val first=cache.render(doc,59).single()
            assertEquals("287082",first.code);assertEquals(1,first.remaining)
            assertSame(first,cache.render(doc,59).single());assertEquals(1,calls)
            val next=cache.render(doc,60).single()
            assertEquals("359152",next.code);assertEquals(30,next.remaining);assertEquals(2,calls)
            assertEquals(29,cache.render(doc,61).single().remaining);assertEquals(2,calls)
        }
        cache.clear()
    }

    @Test fun mixedPeriodsAndAlgorithmsOnlyRecomputeChangedCounters() {
        val calls=mutableMapOf<String,Int>()
        val cache=TokenRowCache {token,time->calls[token.id]=(calls[token.id]?:0)+1;actual(token,time)}
        VaultDocument(listOf(token(1),token(2,OtpParameters(OtpAlgorithm.SHA256,8,45)),token(3,OtpParameters(OtpAlgorithm.SHA512,8,60)))).use {doc->
            cache.render(doc,29);cache.render(doc,30)
            assertEquals(mapOf(id(1) to 2,id(2) to 1,id(3) to 1),calls)
            cache.render(doc,45)
            assertEquals(mapOf(id(1) to 2,id(2) to 2,id(3) to 1),calls)
            val rows=cache.render(doc,60)
            assertEquals(mapOf(id(1) to 3,id(2) to 2,id(3) to 2),calls)
            doc.entries.zip(rows).forEach {(entry,row)->assertEquals(actual(entry,60),row.code)}
        }
        cache.clear()
    }

    @Test fun backwardsAndLargeForwardTimeNeverReuseWrongWindow() {
        val cache=TokenRowCache()
        VaultDocument(listOf(token())).use {doc->
            for(time in listOf(60L,59L,0L,20_000_000_000L,30L,29L)) {
                val row=cache.render(doc,time).single()
                assertEquals(actual(doc.entries.single(),time),row.code)
                assertEquals(30-(time%30).toInt(),row.remaining)
            }
            assertThrows(IllegalArgumentException::class.java) {cache.render(doc,-1)}
        }
        cache.clear()
    }

    @Test fun sameIdNewSnapshotInvalidatesSeedAndAllParameters() {
        val cache=TokenRowCache()
        VaultDocument(listOf(token())).use {doc->cache.render(doc,59)}
        val variants=listOf(token(seed=ByteArray(20){7}),token(parameters=OtpParameters(OtpAlgorithm.SHA256,8,30)),
            token(parameters=OtpParameters(digits=8,periodSeconds=45)))
        variants.forEach {entry->VaultDocument(listOf(entry)).use {doc->
            val row=cache.render(doc,59).single()
            assertEquals(actual(entry,59),row.code);assertEquals(entry.parameters.periodSeconds,row.period)
            assertEquals(entry.parameters.digits,row.code.length)
        }}
        cache.clear()
    }

    @Test fun profileAliasGroupAndIconFollowNewSnapshotEvenWithinSameCounter() {
        val cache=TokenRowCache()
        VaultDocument(listOf(token())).use {doc->
            assertEquals("original-1",cache.render(doc,59).single().account)
            val profile=ProviderProfile("github","api.github.com","123","renamed","GitHub","original-1",100)
            ProfileMetadata.put(doc,id(1),profile).use {updated->
                assertEquals("renamed",cache.render(updated,59).single().account)
                val entry=TokenEntry("GitHub","original-1",SecretBytes(ByteArray(20){7}),id=id(1),
                    accountAlias="My work",groupId=id(2),iconId="github")
                VaultDocument(listOf(entry),listOf(TokenGroup(id(2),"Work")),updated.extensions).use {aliased->
                    val row=cache.render(aliased,59).single()
                    assertEquals("My work",row.account);assertEquals("renamed",row.automaticAccount)
                    assertEquals("original-1",row.originalAccount);assertEquals(id(2),row.groupId);assertEquals("github",row.iconId)
                }
            }
        }
        cache.clear()
    }

    @Test fun deletionReorderingAndEmptySnapshotCannotLeakPreviousRows() {
        val cache=TokenRowCache()
        VaultDocument(listOf(token(1),token(2))).use {original->
            cache.render(original,59)
            original.copyOwned(entries=original.entries.reversed()).use {reordered->
                assertEquals(listOf(id(2),id(1)),cache.render(reordered,59).map {it.id})
            }
            DeletionHistory.delete(original,id(1),VaultTime(59_000,1000,"boot")).use {deleted->
                assertNotNull(deleted.pendingUndo)
                assertEquals(listOf(id(2)),cache.render(deleted,59).map {it.id})
            }
        }
        VaultDocument().use {assertTrue(cache.render(it,59).isEmpty())}
        cache.clear()
    }

    @Test fun clearingDropsCachedOtpAndRechecksOwnedSecret() {
        val cache=TokenRowCache()
        val doc=VaultDocument(listOf(token()))
        cache.render(doc,59);cache.clear();doc.close()
        assertThrows(IllegalStateException::class.java) {cache.render(doc,59)}
        VaultDocument(listOf(token(seed=ByteArray(20){9}))).use {fresh->
            assertEquals(actual(fresh.entries.single(),59),cache.render(fresh,59).single().code)
        }
        cache.clear()
    }

    @Test fun failedRefreshDoesNotAdvanceCountersOrPublishPartialSnapshot() {
        var fail=false
        val cache=TokenRowCache {entry,time->if(fail && entry.id==id(2)) error("controlled failure") else actual(entry,time)}
        VaultDocument(listOf(token(1),token(2))).use {doc->
            val before=cache.render(doc,59)
            fail=true
            assertThrows(IllegalStateException::class.java) {cache.render(doc,60)}
            assertEquals(before,cache.render(doc,59))
            fail=false
            val after=cache.render(doc,60)
            doc.entries.zip(after).forEach {(entry,row)->assertEquals(actual(entry,60),row.code)}
        }
        cache.clear()
    }

    @Test fun clipboardUsesCurrentTimeAndDeletionEvenWhenDisplayIsCached() {
        val cache=TokenRowCache()
        VaultDocument(listOf(token())).use {doc->
            assertEquals("287082",cache.render(doc,59).single().code)
            assertEquals("359152",currentTokenCode(doc,id(1),true,60_000))
            DeletionHistory.delete(doc,id(1),VaultTime(60_000,1000,"boot")).use {deleted->
                assertNull(currentTokenCode(deleted,id(1),true,60_000))
            }
            assertNull(currentTokenCode(doc,id(1),false,60_000))
        }
        cache.clear()
    }
}
