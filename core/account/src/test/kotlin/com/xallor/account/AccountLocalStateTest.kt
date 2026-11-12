package com.xallor.account

import com.xallor.protocol.*
import com.xallor.vault.EncryptedFileStore
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

class AccountLocalStateTest {
    @TempDir lateinit var directory: Path
    private val scope=AccountScope("11111111-1111-4111-8111-111111111111","22222222-2222-4222-8222-222222222222")
    private val token=WireBytes.encode(ByteArray(32) { 7 })
    private fun session()=SessionReply(token,token,123,456,AccountInfo(scope,"local@example.test","Local",1))
    private fun enrollment()=AccountKeys.enroll(scope,"public local account password".toCharArray())

    @Test fun `signed out and email only states round trip without claiming decryption`() {
        AccountLocalState(syncEnabled=false).use { empty ->
            AccountLocalCodec.decode(AccountLocalCodec.encode(empty)).use { decoded ->
                assertNull(decoded.session); assertNull(decoded.root); assertFalse(decoded.syncEnabled)
                assertEquals("AccountLocalState([REDACTED])",decoded.toString())
            }
        }
        enrollment().use { enrolled ->
            AccountLocalState("https://api.example.test/",session(),enrolled.bundle).use { pending ->
                AccountLocalCodec.decode(AccountLocalCodec.encode(pending)).use { decoded ->
                    assertEquals(session(),decoded.session); assertNull(decoded.root); assertNull(decoded.recovery)
                }
            }
        }
    }

    @Test fun `owned local keys survive encrypted process style reopen and logout persists`() {
        enrollment().use { enrolled ->
            val local=AccountLocalState("https://api.example.test/",session(),enrolled.bundle).use {
                it.copyOwned(root=enrolled.vaultKey,recovery=enrolled.recoveryKey)
            }
            val encrypted=enrolled.vaultKey.sealSnapshot("public cloud data".toByteArray(),1,1)
            val file=directory.resolve("account.bin")
            val key=ByteArray(32) { 11 }
            val bytes=AccountLocalCodec.encode(local)
            EncryptedFileStore(file,key,"xallor:account-local:v1").use { it.update { bytes.copyOf() } }
            val disk=Files.readAllBytes(file)
            assertFalse(String(disk).contains("local@example.test")); assertFalse(String(disk).contains(token))
            local.close()
            assertFailsWith<IllegalStateException> { local.root!!.openSnapshot(encrypted,1,1) }
            EncryptedFileStore(file,key,"xallor:account-local:v1").use { store ->
                val decodedBytes=store.read()!!
                AccountLocalCodec.decode(decodedBytes).use { decoded ->
                    assertContentEquals("public cloud data".toByteArray(),decoded.root!!.openSnapshot(encrypted,1,1))
                    decoded.recovery!!.unlock(decoded.bundle!!).use { assertContentEquals("public cloud data".toByteArray(),it.openSnapshot(encrypted,1,1)) }
                    decoded.copyOwned(syncEnabled=false).use { assertFalse(it.syncEnabled) }
                }
                decodedBytes.fill(0)
                AccountLocalState(syncEnabled=false).use { loggedOut -> store.update { AccountLocalCodec.encode(loggedOut) } }
            }
            EncryptedFileStore(file,key,"xallor:account-local:v1").use { store ->
                val raw=store.read()!!
                try { AccountLocalCodec.decode(raw).use { assertNull(it.session); assertFalse(it.syncEnabled) } } finally { raw.fill(0) }
            }
            EncryptedFileStore(file,key,"wrong-context").use { assertFails { it.read() } }
            bytes.fill(0); key.fill(0)
        }
    }

    @Test fun `malformed local fields scope tokens origins and byte limits fail closed`() {
        enrollment().use { enrolled ->
            val valid=AccountLocalState("https://api.example.test/",session(),enrolled.bundle).use { AccountLocalCodec.encode(it).toString(Charsets.UTF_8) }
            for (text in listOf("", "null", "[]", "{}", valid.dropLast(1),valid.replace("\"version\":1","\"version\":2"),
                valid.replace("\"version\":1","\"version\":\"1\""),
                valid.replace("\"origin\":","\"unexpected\":0,\"origin\":"), valid.replace("https://api.example.test/","http://example.test/"),
                valid.replace("\"root\":null","\"root\":\"bad\""),valid.replace("\"recovery\":null","\"recovery\":\"bad\""),
                valid.replace("\"syncEnabled\":true","\"syncEnabled\":\"true\""),valid.replace("\"origin\":\"https://api.example.test/\"","\"origin\":1"))) {
                val error=assertFailsWith<IllegalArgumentException> { AccountLocalCodec.decode(text.toByteArray()) }
                assertEquals("Invalid local account state",error.message); assertNull(error.cause)
            }
            assertFails { AccountLocalCodec.decode(byteArrayOf(0xc0.toByte(),0xaf.toByte())) }
            assertFails { AccountLocalCodec.decode(ByteArray(AccountLocalCodec.MAX_BYTES+1)) }
            assertFails { AccountLocalState(origin="https://api.example.test/") }
            assertFails { AccountLocalState(session=session()) }
            assertFails { AccountLocalState("https://user:password@example.test/",session(),enrolled.bundle) }
            assertFails { AccountLocalState("https://example.test/",session().copy(accessToken="bad"),enrolled.bundle) }
            assertFails { AccountLocalState("https://example.test/",session().copy(expiresAt=500),enrolled.bundle) }
            assertFails { AccountLocalState("https://example.test/",session().copy(account=session().account.copy(nickname="")),enrolled.bundle) }
            assertFails { AccountLocalState("https://example.test/",session(),enrolled.bundle,recovery=enrolled.recoveryKey) }
            AccountLocalState("http://127.0.0.1:1234/",session(),enrolled.bundle).close()
            AccountLocalState("https://example.test/",session(),enrolled.bundle).use { local ->
                assertFails { local.copyOwned(origin="bad",root=enrolled.vaultKey,recovery=enrolled.recoveryKey) }
            }
        }
    }

    @Test fun `closing account store rejects a late credential commit without changing existing ciphertext`() {
        val path=directory.resolve("account.bin"); val key=ByteArray(32) { 2 }
        EncryptedFileStore(path,key,"account-test").use { store -> AccountLocalState().use { loggedOut -> store.update { AccountLocalCodec.encode(loggedOut) } } }
        val original=Files.readAllBytes(path)
        val ready=CountDownLatch(1); val release=CountDownLatch(1)
        val store=EncryptedFileStore(path,key,"account-test",beforeAtomicReplace={ready.countDown(); check(release.await(5,TimeUnit.SECONDS))})
        val pool=Executors.newSingleThreadExecutor()
        try {
            val task=pool.submit<Boolean> { runCatching { store.update { AccountLocalState(syncEnabled=false).use(AccountLocalCodec::encode) } }.isSuccess }
            assertTrue(ready.await(5,TimeUnit.SECONDS)); store.close(); release.countDown()
            assertFalse(task.get(5,TimeUnit.SECONDS)); assertContentEquals(original,Files.readAllBytes(path))
        } finally { release.countDown(); store.close(); pool.shutdownNow() }
    }
}
