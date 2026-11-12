package com.xallor.sync

import com.xallor.model.*
import com.xallor.vault.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.Files
import java.util.UUID
import kotlin.test.*

class ProfileSyncTest {
    @TempDir lateinit var root:Path
    private val key=ByteArray(32){5}
    private fun id(n:Int)=UUID(0,n.toLong()).toString()
    private fun doc(alias:String?=null)=VaultDocument(listOf(TokenEntry("GitHub","original",SecretBytes(ByteArray(20){7}),id=id(1),accountAlias=alias)))
    private fun profile(login:String="latest",time:Long=1)=ProviderProfile("github","api.github.com","123",login,"GitHub","original",time)
    @Test fun `metadata compare update rejects stale revision without a disk commit`() {
        LocalVaultRepository(root,key).use { store ->
            store.initialize();store.updateLocal {doc()};val revision=store.readLocalWithRevision().let {it.second.close();it.first}
            val manifest=root.resolve("vault-state/state.bin");val before=Files.readAllBytes(manifest)
            assertFalse(store.tryUpdateLocal(revision-1){error("Must not invoke stale change")});assertContentEquals(before,Files.readAllBytes(manifest))
            assertFalse(store.tryUpdateLocal(revision){null});assertContentEquals(before,Files.readAllBytes(manifest))
            assertTrue(store.tryUpdateLocal(revision){ProfileMetadata.put(it,id(1),profile())})
            store.readLocal().use {assertEquals("latest",ProfileMetadata.read(it,it.entries.single())!!.login)}
            assertFalse(store.tryUpdateLocal(revision){doc("wrong")})
        }
        LocalVaultRepository(root,key).use {it.initialize();it.readLocal().use {d->assertEquals("latest",ProfileMetadata.display(d,d.entries.single()))}}
    }
    @Test fun `profile concurrent refreshes converge independently of user alias`() {
        SyncDocument(doc()).use {base ->
            ProfileMetadata.put(base.vault,id(1),profile("old",1)).use {first ->
                ProfileMetadata.put(base.vault,id(1),profile("new",2)).use {second ->
                    SyncDocument(first.copyOwned()).use { source ->
                    CloudEdits.edit(source,id(1),"GitHub","user alias",null,null).use {local ->
                        SyncDocument(second.copyOwned()).use {remote ->
                            VaultMergePlan.create(base,local,remote,100).use {plan ->
                                assertTrue(plan.conflicts.isEmpty());plan.resolve().use {candidates->candidates.finish().use {merged->
                                    val token=merged.vault.entries.single();assertEquals("user alias",token.accountAlias)
                                    assertEquals("new",ProfileMetadata.read(merged.vault,token)!!.login)
                                    SyncDocumentCodec.decode(SyncDocumentCodec.encode(merged)).use {assertEquals(merged.vault.extensions,it.vault.extensions)}
                                }}
                            }
                        }
                    } }
                }
            }
        }
    }
    @Test fun `both choice remaps profiles and deletion removes profile cache`() {
        SyncDocument(doc()).use {base->
            CloudEdits.edit(base,id(1),"GitHub","local alias",null,null).use {left->
                ProfileMetadata.put(left.vault,id(1),profile()).use {profiled->SyncDocument(profiled.copyOwned()).use {local->
                    CloudEdits.edit(base,id(1),"GitHub","remote alias",null,null).use {right->
                        ProfileMetadata.put(right.vault,id(1),profile()).use {p->SyncDocument(p.copyOwned()).use {remote->
                            VaultMergePlan.create(base,local,remote,100).use {plan->
                                plan.resolve(plan.conflicts.associate {it.key to MergeChoice.BOTH}).use {candidate->
                                    candidate.finish(candidate.collisions.associateWith {CollisionChoice()}).use {merged->
                                        assertEquals(2,merged.vault.entries.size)
                                        merged.vault.entries.forEach {assertEquals("latest",ProfileMetadata.read(merged.vault,it)!!.login)}
                                        val deletedId=merged.vault.entries.last().id
                                        CloudEdits.delete(merged,deletedId,101).use {assertFalse(ProfileMetadata.key(deletedId) in it.vault.extensions)}
                                    }
                                }
                            }
                        }}
                    }
                }}
            }
        }
    }
}
