package com.xallor.profile.storage

import com.xallor.model.*
import com.xallor.importer.OtpUri
import com.xallor.profile.*
import com.xallor.sync.LocalVaultRepository
import com.xallor.vault.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

class ProfileStorageTest {
    @TempDir lateinit var root: Path
    private val key = ByteArray(32) { 3 }
    private val id = UUID(0, 1).toString()
    private fun seed(): LocalVaultRepository = LocalVaultRepository(root,key).also {
        it.initialize()
        it.updateLocal { VaultDocument(listOf(TokenEntry("GitHub","original-handle",SecretBytes(ByteArray(20) { 7 }),
            id=id,accountAlias="My own alias"))) }
    }
    private fun binding(login: String = "latest-handle", time: Long = 100) = ProfileBinding("github","api.github.com","123",login,time)
    private fun target(main: LocalVaultRepository, storage: ProfileStorage): ProfileTarget = main.readLocalWithRevision().let { (rev,doc) ->
        doc.use { checkNotNull(storage.target(rev,it,id)) }
    }
    private fun bind(main: LocalVaultRepository, storage: ProfileStorage) {
        assertTrue(storage.apply(ProfilePatch(target(main,storage),binding(),ProfileChange.DISPLAY)))
    }
    private fun bytes() = Files.readAllBytes(root.resolve("vault-state/state.bin"))

    @Test fun `real encrypted write preserves original URI aliases parameters and unknown metadata`() {
        seed().use { main ->
            main.updateLocal { it.copyOwned(extensions=buildJsonObject { put("other",true) }) }
            val uri=main.readLocal().use { OtpUri.export(it.entries.single()) }
            ProfileStorage(root,key).use { store ->
                bind(main,store)
                main.readLocal().use { doc ->
                    val entry=doc.entries.single()
                    assertEquals(uri,OtpUri.export(entry));assertEquals("My own alias",entry.accountAlias)
                    assertEquals("My own alias",ProfileMetadata.display(doc,entry))
                    assertEquals("latest-handle",ProfileMetadata.read(doc,entry)!!.login)
                    assertEquals(JsonPrimitive(true),doc.extensions["other"])
                }
                val old=target(main,store)
                assertTrue(store.apply(ProfilePatch(old,binding("renamed-handle",200),ProfileChange.DISPLAY)))
                assertFalse(store.apply(ProfilePatch(old,binding("stale",300),ProfileChange.DISPLAY)))
                assertFalse(store.toString().contains("handle"))
            }
            main.readLocal().use { assertEquals("renamed-handle",ProfileMetadata.read(it,it.entries.single())!!.login) }
            Files.walk(root).use { paths -> paths.filter(Files::isRegularFile).forEach {
                val raw=Files.readAllBytes(it).toString(Charsets.ISO_8859_1)
                assertFalse(raw.contains("renamed-handle"));assertFalse(raw.contains("My own alias"))
            } }
        }
    }

    @Test fun `unchanged check persists locally without changing manifest revision or portable cache`() {
        seed().use { main ->
            ProfileStorage(root,key).use { store ->
                bind(main,store);val original=target(main,store);val before=bytes()
                assertTrue(store.apply(ProfilePatch(original,binding(time=500),ProfileChange.CHECKED)))
                assertContentEquals(before,bytes())
                assertEquals(original.revision,target(main,store).revision)
                assertEquals(500,target(main,store).binding!!.fetchedAt)
                main.readLocal().use { assertEquals(100,ProfileMetadata.read(it,it.entries.single())!!.fetchedAt) }
                assertFalse(store.apply(ProfilePatch(original,binding(time=600),ProfileChange.CHECKED)))
                assertContentEquals(before,bytes())
            }
            ProfileStorage(root,key).use { reopened ->
                assertEquals(500,target(main,reopened).binding!!.fetchedAt)
                val previous=target(main,reopened)
                assertTrue(reopened.apply(ProfilePatch(previous,binding("changed",600),ProfileChange.DISPLAY)))
                assertEquals(600,target(main,reopened).binding!!.fetchedAt)
            }
        }
    }

    @Test fun `deleted edited rebound and opaque targets reject stale patches`() {
        seed().use { main -> ProfileStorage(root,key).use { store ->
            val original=target(main,store)
            main.updateLocal { doc ->
                TokenEntry("GitHub","original-handle",SecretBytes(ByteArray(20){7}),id=id,accountAlias="edited").use { replacement ->
                    doc.copyOwned(entries=listOf(replacement))
                }
            }
            assertFalse(store.apply(ProfilePatch(original,binding(),ProfileChange.DISPLAY)))
            bind(main,store)
            val bound=target(main,store)
            main.updateLocal { it.copyOwned(entries=emptyList()) }
            assertNull(main.readLocal().use { store.target(0,it,id) })
            assertFalse(store.apply(ProfilePatch(bound,binding(time=1000),ProfileChange.CHECKED)))
        } }
        // An unknown or source-mismatched payload remains opaque, not an unbound lookup candidate.
        seed().use { main -> ProfileStorage(root,key).use { store ->
            main.updateLocal { it.copyOwned(extensions=buildJsonObject { put(ProfileMetadata.key(id),buildJsonObject { put("version",2) }) }) }
            main.readLocalWithRevision().let { (revision,doc) -> doc.use { assertNull(store.target(revision,it,id)) } }
            val guessed=ProfileTarget(id,main.readLocalWithRevision().let {it.second.close();it.first},"GitHub","original-handle")
            assertFalse(store.apply(ProfilePatch(guessed,binding(),ProfileChange.DISPLAY)))
        } }
    }

    @Test fun `patch whitelist rejects identity changes unpausing and false unchanged results`() {
        seed().use { main -> ProfileStorage(root,key).use { store ->
            val empty=target(main,store)
            assertFalse(store.apply(ProfilePatch(empty,binding(),ProfileChange.CHECKED)))
            assertFalse(store.apply(ProfilePatch(empty,binding().copy(paused=true),ProfileChange.DISPLAY)))
            bind(main,store);val current=target(main,store);val before=bytes()
            listOf(binding().copy(provider="other"),binding().copy(host="example.com"),binding().copy(remoteId="999"),
                binding(time=99),binding("wrong")).forEach {
                assertFalse(store.apply(ProfilePatch(current,it,ProfileChange.CHECKED)))
            }
            assertFalse(store.apply(ProfilePatch(current,binding(),ProfileChange.CHECKED)))
            assertFalse(store.apply(ProfilePatch(current,binding(),ProfileChange.DISPLAY)))
            assertFalse(store.apply(ProfilePatch(current,binding().copy(paused=true,fetchedAt=200),ProfileChange.PAUSED)))
            assertContentEquals(before,bytes())
            assertTrue(store.apply(ProfilePatch(current,binding().copy(paused=true),ProfileChange.PAUSED)))
            val paused=target(main,store)
            assertFalse(store.apply(ProfilePatch(paused,binding("unpause",300),ProfileChange.DISPLAY)))
        } }
    }

    @Test fun `close before atomic commit rejects optional write while main vault stays usable`() {
        for (checked in listOf(false,true)) {
            seed().use { main ->
                ProfileStorage(root,key).use { bind(main,it) }
                val reached=CountDownLatch(1);val resume=CountDownLatch(1)
                val hook={ reached.countDown();check(resume.await(10,TimeUnit.SECONDS));Unit }
                val store=ProfileStorage(root,key,beforeVaultCommit=if(checked) ({}) else hook,
                    beforeFreshnessCommit=if(checked) hook else ({}))
                val current=target(main,store);val before=bytes()
                val executor=Executors.newSingleThreadExecutor()
                try {
                    val work=executor.submit<Boolean> { store.apply(ProfilePatch(current,
                        binding(if(checked) "latest-handle" else "must-not-commit",500),
                        if(checked) ProfileChange.CHECKED else ProfileChange.DISPLAY)) }
                    assertTrue(reached.await(10,TimeUnit.SECONDS));store.close();resume.countDown()
                    assertFalse(work.get(10,TimeUnit.SECONDS));assertContentEquals(before,bytes())
                    assertNull(main.readLocal().use { store.target(current.revision,it,id) })
                    assertFalse(store.apply(ProfilePatch(current,binding("closed"),ProfileChange.DISPLAY)))
                    main.updateLocal { it.copyOwned() }
                } finally { resume.countDown();store.close();executor.shutdownNow() }
            }
        }
    }

    @Test fun `corrupt optional cache fails closed without damaging core vault`() {
        seed().use { main ->
            val before=bytes()
            Files.write(root.resolve("profile-freshness.bin"),byteArrayOf(1,2,3))
            assertFails { ProfileStorage(root,key) };assertContentEquals(before,bytes())
            main.readLocal().use { assertEquals("original-handle",it.entries.single().accountLabel) }
        }
    }
    @Test fun `changed seed on disk is rejected even if UI snapshot was never refreshed`() {
        seed().use { main -> ProfileStorage(root,key).use { store ->
            val stale=target(main,store)
            main.updateLocal { doc -> TokenEntry("GitHub","original-handle",SecretBytes(ByteArray(20){9}),
                id=id,accountAlias="My own alias").use {doc.copyOwned(entries=listOf(it))} }
            val before=bytes()
            assertFalse(store.apply(ProfilePatch(stale,binding(),ProfileChange.DISPLAY)))
            assertContentEquals(before,bytes())
            main.readLocal().use { doc ->
                assertTrue(doc.extensions.isEmpty());doc.entries.single().secret.useBytes {assertContentEquals(ByteArray(20){9},it)}
            }
        } }
    }

    @Test fun `invalid freshness schema and fields are rejected`() {
        seed().use {
            val validStamp=buildJsonObject { put("fingerprint","a".repeat(64));put("checkedAt",500) }
            val invalid=listOf("{}","{\"version\":2,\"entries\":{}}","{\"version\":1,\"entries\":[]}",
                buildJsonObject {put("version",1);put("entries",buildJsonObject {put("bad-id",validStamp)})}.toString(),
                buildJsonObject {put("version",1);put("entries",buildJsonObject {put(id,buildJsonObject {put("fingerprint","bad");put("checkedAt",1)})})}.toString(),
                buildJsonObject {put("version",1);put("entries",buildJsonObject {put(id,buildJsonObject {put("fingerprint","a".repeat(64));put("checkedAt",-1)})})}.toString())
            invalid.forEach { raw ->
                EncryptedFileStore(root.resolve("profile-freshness.bin"),key,"xallor:profile-freshness:v1").use { file -> file.update {raw.toByteArray()} }
                assertFails {ProfileStorage(root,key)}
            }
        }
    }
}
