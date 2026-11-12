package com.xallor.app

import com.xallor.importer.ManualToken
import com.xallor.importer.OtpUri
import com.xallor.model.OtpAlgorithm
import com.xallor.otp.Totp
import com.xallor.sync.LocalVaultRepository
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.Assertions.*
import java.nio.file.Path

/** Real file integration on the JVM, not Compose or Android Keystore acceptance. */
class ManualPersistenceTest {
    @TempDir lateinit var root: Path
    @Test fun selectedParametersSurviveEncryptedReopenAndOriginalUriExport() {
        val key=ByteArray(32){4}
        val seed="GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        val ids=mutableListOf<String>()
        LocalVaultRepository(root,key).use {store->
            store.initialize()
            for(algorithm in OtpAlgorithm.entries) for(digits in listOf(6,8)) {
                ManualToken.create("Example","user",seed,algorithm,digits,"45").use {token->
                    ids+=token.id;store.updateLocal {it.copyOwned(entries=it.entries+token)}
                }
            }
        }
        LocalVaultRepository(root,key).use {store->
            store.initialize();store.readLocal().use {doc->
                assertEquals(ids,doc.entries.map {it.id})
                assertEquals(6,doc.entries.map {it.parameters}.toSet().size)
                for(token in doc.entries) {
                    assertEquals(45,token.parameters.periodSeconds)
                    OtpUri.parse(OtpUri.export(token)).use {copy->
                        assertEquals(token.parameters,copy.parameters)
                        assertEquals(Totp.generate(token.secret,token.parameters,90),Totp.generate(copy.secret,copy.parameters,90))
                    }
                }
            }
        }
        key.fill(0)
    }
}
