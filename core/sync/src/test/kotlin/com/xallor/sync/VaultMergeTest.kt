package com.xallor.sync

import com.xallor.model.*
import com.xallor.vault.*
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import kotlin.test.*

class VaultMergeTest {
    private fun id(n: Int) = UUID(0, n.toLong()).toString()
    private fun token(n: Int, label: String = "account-$n", seed: Int = n, group: Int? = null,
        alias: String? = null, icon: String? = null, issuer: String = "GitHub", parameters: OtpParameters = OtpParameters()) =
        TokenEntry(issuer, label, SecretBytes(ByteArray(20) { seed.toByte() }), parameters, id(n), alias, group?.let(::id), icon)
    private fun doc(vararg tokens: TokenEntry, groups: List<TokenGroup> = emptyList(),
        deleted: List<TokenDeletion> = emptyList(), deadGroups: Set<String> = emptySet(),
        extensions: JsonObject = JsonObject(emptyMap())) = SyncDocument(VaultDocument(tokens.toList(), groups, extensions, deleted), deadGroups)
    private fun deletion(n: Int, op: Int = n + 1000, at: Long = 10) = TokenDeletion(id(n), id(op), at)
    private fun plan(b: SyncDocument, l: SyncDocument, r: SyncDocument) = VaultMergePlan.create(b, l, r, 100, id(9999))
    private fun complete(b: SyncDocument, l: SyncDocument, r: SyncDocument): SyncDocument =
        plan(b, l, r).use { p -> p.resolve().use { it.finish() } }
    private fun encoded(doc: SyncDocument) = SyncDocumentCodec.encode(doc).toString(Charsets.UTF_8)

    @Test fun `independent edits additions and extensions converge without mutating inputs`() {
        doc(token(1), token(2), extensions = buildJsonObject { put("old", 1) }).use { b ->
            doc(token(1, "left"), token(2), token(3), extensions = buildJsonObject { put("old", 1); put("left", true) }).use { l ->
                doc(token(1), token(2, "right"), token(4), extensions = buildJsonObject { put("old", 2) }).use { r ->
                    complete(b, l, r).use { result ->
                        assertEquals(listOf("left", "right", "account-3", "account-4"), result.vault.entries.map { it.accountLabel })
                        assertEquals(buildJsonObject { put("left", true); put("old", 2) }, result.vault.extensions)
                        complete(b, r, l).use { assertEquals(encoded(result), encoded(it)) }
                        complete(result, result, result).use { assertEquals(encoded(result), encoded(it)) }
                    }
                    assertEquals("account-1", b.vault.entries.first().accountLabel)
                    assertEquals("left", l.vault.entries.first().accountLabel)
                }
            }
        }
    }

    @Test fun `same identity conflicts retain both and require explicit metadata choice`() {
        doc(token(1)).use { b -> doc(token(1, "left", seed = 3)).use { l -> doc(token(1, "right", seed = 4)).use { r ->
            plan(b, l, r).use { p ->
                val key = MergeKey(MergeKind.TOKEN, id(1))
                assertEquals(listOf(MergeConflict(key, true)), p.conflicts)
                assertFailsWith<IllegalArgumentException> { p.resolve() }
                assertFailsWith<IllegalArgumentException> { p.resolve(mapOf(MergeKey(MergeKind.TOKEN, id(2)) to MergeChoice.LOCAL)) }
                for ((choice, label) in listOf(MergeChoice.LOCAL to "left", MergeChoice.REMOTE to "right")) {
                    p.resolve(mapOf(key to choice)).use { c -> c.finish().use { assertEquals(label, it.vault.entries.single().accountLabel) } }
                }
                p.resolve(mapOf(key to MergeChoice.BOTH)).use { c -> c.finish().use { result ->
                    assertEquals(setOf("left", "right"), result.vault.entries.map { it.accountLabel }.toSet())
                    assertEquals(2, result.vault.entries.map { it.id }.toSet().size)
                    p.resolve(mapOf(key to MergeChoice.BOTH)).use { again -> again.finish().use { assertEquals(encoded(result), encoded(it)) } }
                } }
                p.copySide(MergeSide.LOCAL).use { assertEquals("left", it.vault.entries.single().accountLabel) }
                p.copySide(MergeSide.REMOTE).use { assertEquals("right", it.vault.entries.single().accountLabel) }
            }
        } } }
    }

    @Test fun `deletion beats unchanged copy and edit versus deletion can only restore under fresh identity`() {
        doc(token(1)).use { b -> doc(deleted = listOf(deletion(1))).use { l ->
            complete(b, l, b).use { assertTrue(it.vault.entries.isEmpty()); assertEquals(listOf(deletion(1)), it.vault.deletions) }
            doc(token(1, "edited")).use { r -> plan(b, l, r).use { p ->
                val key = p.conflicts.single().key
                assertFalse(p.conflicts.single().allowsBoth)
                assertFailsWith<IllegalArgumentException> { p.resolve(mapOf(key to MergeChoice.BOTH)) }
                p.resolve(mapOf(key to MergeChoice.LOCAL)).use { c -> c.finish().use { assertTrue(it.vault.entries.isEmpty()) } }
                p.resolve(mapOf(key to MergeChoice.REMOTE)).use { c -> c.finish().use { result ->
                    assertNotEquals(id(1), result.vault.entries.single().id)
                    assertEquals("edited", result.vault.entries.single().accountLabel)
                    assertEquals(id(1), result.vault.deletions.single().tokenId)
                    // A third device with the original pre-deletion copy cannot resurrect that ID.
                    complete(b, b, result).use { assertEquals(encoded(result), encoded(it)) }
                } }
            } }
        } }
    }

    @Test fun `concurrent deletes choose deterministic marker without trusting wall clocks`() {
        doc(token(1)).use { b -> doc(deleted = listOf(deletion(1, 3000, Long.MAX_VALUE))).use { l ->
            doc(deleted = listOf(deletion(1, 2000, 0))).use { r -> complete(b, l, r).use { result ->
                assertEquals(deletion(1, 2000, 0), result.vault.deletions.single())
                complete(b, r, l).use { assertEquals(encoded(result), encoded(it)) }
                complete(result, result, result).use { assertEquals(encoded(result), encoded(it)) }
            } }
        } }
    }

    @Test fun `unmarked removal and loss or reuse of tombstones are rejected`() {
        doc(token(1), groups = listOf(TokenGroup(id(20), "Work"))).use { b -> doc().use { empty ->
            assertFailsWith<MergeInputException> { plan(b, empty, b) }
            doc(token(1)).use { missingGroup -> assertFailsWith<MergeInputException> { plan(b, b, missingGroup) } }
        } }
        doc(deleted = listOf(deletion(1)), deadGroups = setOf(id(20))).use { b ->
            doc(deleted = listOf(deletion(1))).use { lostGroup -> assertFailsWith<MergeInputException> { plan(b, lostGroup, b) } }
            doc(deadGroups = setOf(id(20))).use { lostToken -> assertFailsWith<MergeInputException> { plan(b, b, lostToken) } }
        }
        doc().use { b -> doc(deleted = listOf(deletion(1, 100))).use { l -> doc(deleted = listOf(deletion(2, 100))).use { r ->
            assertFailsWith<MergeInputException> { plan(b, l, r) }
        } } }
    }

    @Test fun `group delete ungroups surviving tokens while rename conflict preserves references`() {
        val group = TokenGroup(id(20), "Work", 2)
        doc(token(1, group = 20), groups = listOf(group)).use { b ->
            doc(token(1), deadGroups = setOf(id(20))).use { l ->
                complete(b, l, b).use { assertNull(it.vault.entries.single().groupId); assertTrue(it.vault.groups.isEmpty()) }
                doc(token(1, group = 20), groups = listOf(group.copy(name = "Renamed"))).use { r -> plan(b, l, r).use { p ->
                    assertEquals(MergeKind.GROUP, p.conflicts.single().key.kind)
                    p.resolve(mapOf(p.conflicts.single().key to MergeChoice.REMOTE)).use { c -> c.finish().use { result ->
                        assertNotEquals(id(20), result.vault.groups.single().id)
                        // Local token was explicitly ungrouped; group restoration must not undo that edit.
                        assertNull(result.vault.entries.single().groupId)
                        assertEquals(setOf(id(20)), result.deletedGroups)
                    } }
                } }
            }
            doc(token(1, group = 20), groups = listOf(group.copy(name = "Local"))).use { l ->
                doc(token(1, "edited", group = 20), groups = listOf(group.copy(name = "Remote"))).use { r -> plan(b, l, r).use { p ->
                    p.resolve(mapOf(p.conflicts.single().key to MergeChoice.BOTH)).use { c -> c.finish().use { result ->
                        assertEquals(2, result.vault.groups.size)
                        val remoteGroup = result.vault.groups.single { it.name == "Remote" }
                        assertEquals(remoteGroup.id, result.vault.entries.single().groupId)
                    } }
                } }
            }
        }
    }

    @Test fun `extension deletion conflicts preserve json null and never allow both`() {
        doc(extensions = buildJsonObject { put("hook", 1) }).use { b ->
            doc().use { l -> doc(extensions = buildJsonObject { put("hook", JsonNull) }).use { r -> plan(b, l, r).use { p ->
                val key = p.conflicts.single().key
                assertEquals(MergeKind.EXTENSION, key.kind)
                assertFailsWith<IllegalArgumentException> { p.resolve(mapOf(key to MergeChoice.BOTH)) }
                p.resolve(mapOf(key to MergeChoice.LOCAL)).use { c -> c.finish().use { assertFalse("hook" in it.vault.extensions) } }
                p.resolve(mapOf(key to MergeChoice.REMOTE)).use { c -> c.finish().use { assertEquals(JsonNull, it.vault.extensions["hook"]) } }
            } } }
        }
    }

    @Test fun `independently imported equal credentials require explicit deduplication not label guesses`() {
        doc().use { b -> doc(token(1, "local", seed = 8)).use { l -> doc(token(2, "remote", seed = 8), token(3, "local", seed = 9)).use { r ->
            plan(b, l, r).use { p -> p.resolve().use { c ->
                val collision = c.collisions.single()
                assertEquals(MergeCollision(CollisionKind.CREDENTIAL, setOf(id(1), id(2))), collision)
                assertFailsWith<IllegalArgumentException> { c.finish() }
                assertFailsWith<IllegalArgumentException> { c.finish(mapOf(collision to CollisionChoice(id(99)))) }
                c.copyForDisplay().use { assertEquals(3, it.entries.size) }
                c.finish(mapOf(collision to CollisionChoice(id(2)))).use { result ->
                    assertEquals(setOf(id(2), id(3)), result.vault.entries.map { it.id }.toSet())
                    assertEquals(id(1), result.vault.deletions.single().tokenId)
                    assertEquals(100, result.vault.deletions.single().deletedAtMillis)
                    SyncDocumentCodec.decode(SyncDocumentCodec.encode(result)).use { assertEquals(encoded(result), encoded(it)) }
                }
                c.finish(mapOf(collision to CollisionChoice())).use { result ->
                    assertEquals(3, result.vault.entries.size)
                    complete(result, result, result).use { assertEquals(encoded(result), encoded(it)) }
                }
            } }
        } } }
    }

    @Test fun `duplicate group names require a choice and remap all memberships`() {
        doc().use { b ->
            doc(token(1, group = 20), groups = listOf(TokenGroup(id(20), "Work"))).use { l ->
                doc(token(2, group = 21), groups = listOf(TokenGroup(id(21), "work"))).use { r -> plan(b, l, r).use { p -> p.resolve().use { c ->
                    val collision = c.collisions.single()
                    assertEquals(CollisionKind.GROUP_NAME, collision.kind)
                    c.finish(mapOf(collision to CollisionChoice(id(21)))).use { result ->
                        assertEquals(listOf(id(21)), result.vault.groups.map { it.id })
                        assertTrue(result.vault.entries.all { it.groupId == id(21) })
                        assertEquals(setOf(id(20)), result.deletedGroups)
                    }
                    c.finish(mapOf(collision to CollisionChoice())).use { assertEquals(2, it.vault.groups.size) }
                } } }
            }
        }
    }

    @Test fun `every credential and presentation field participates in conflict detection`() {
        doc(token(1)).use { b ->
            val variants = listOf(token(1, alias = "alias"), token(1, icon = "icon"), token(1, issuer = "Other"),
                token(1, parameters = OtpParameters(OtpAlgorithm.SHA256, 8, 60)), token(1, seed = 9))
            variants.forEach { variant -> doc(variant).use { l -> doc(token(1, "other")).use { r ->
                plan(b, l, r).use { assertEquals(1, it.conflicts.size) }
            } } }
            doc(token(1, "same")).use { same -> complete(b, same, same).use { assertEquals("same", it.vault.entries.single().accountLabel) } }
        }
    }

    @Test fun `owned copies survive source closure and closing plans and candidates rejects reuse`() {
        val b = doc(); val l = doc(token(1)); val r = doc()
        val p = plan(b, l, r)
        b.close(); l.close(); r.close()
        assertFalse(p.toString().contains("account-1"))
        val c = p.resolve(); p.close()
        assertFailsWith<IllegalStateException> { p.resolve() }
        assertFailsWith<IllegalStateException> { p.copySide(MergeSide.LOCAL) }
        val result = c.finish(); c.close()
        assertFailsWith<IllegalStateException> { c.finish() }
        assertFailsWith<IllegalStateException> { c.copyForDisplay() }
        assertFalse(c.toString().contains("account-1"))
        result.use { assertEquals(1.toByte(), it.vault.entries.single().secret.useBytes { raw -> raw.first() }) }
    }

    @Test fun `bad inputs and union limits fail without consuming caller secrets`() {
        doc().use { b -> doc(token(1)).use { l ->
            assertFailsWith<IllegalArgumentException> { VaultMergePlan.create(b, l, b, -1) }
            assertFailsWith<IllegalArgumentException> { VaultMergePlan.create(b, l, b, 0, "invalid") }
            l.vault.entries.single().secret.close()
            assertFailsWith<IllegalStateException> { plan(b, l, b) }
        } }
        doc().use { b ->
            doc(groups = (1..60).map { TokenGroup(id(it + 100), "group-$it") }).use { l ->
                doc(token(1), groups = (61..120).map { TokenGroup(id(it + 100), "group-$it") }).use { r -> plan(b, l, r).use { p ->
                    assertFailsWith<IllegalArgumentException> { p.resolve() }
                    assertEquals(1.toByte(), r.vault.entries.single().secret.useBytes { it.first() })
                } }
            }
        }
    }

    @Test fun `thousand entry divergent histories converge deterministically and preserve all credentials`() {
        fun unique(n: Int, label: String = "entry-$n"): TokenEntry {
            val raw = java.nio.ByteBuffer.allocate(20).putInt(n).array()
            return try { TokenEntry("Platform", label, SecretBytes(raw), id = id(n)) } finally { raw.fill(0) }
        }
        SyncDocument(VaultDocument((1..1000).map { unique(it) })).use { b ->
            val localEntries = (1..1000).filter { it % 4 != 2 }.map { unique(it, if (it % 4 == 0) "left-$it" else "entry-$it") } +
                (1001..1050).map { unique(it) }
            val remoteEntries = (1..1000).filter { it % 4 != 3 }.map { unique(it, if (it % 4 == 1) "right-$it" else "entry-$it") } +
                (1051..1100).map { unique(it) }
            SyncDocument(VaultDocument(localEntries, deletions = (1..1000).filter { it % 4 == 2 }.map { deletion(it, it + 5000) })).use { l ->
                SyncDocument(VaultDocument(remoteEntries, deletions = (1..1000).filter { it % 4 == 3 }.map { deletion(it, it + 6000) })).use { r ->
                    complete(b, l, r).use { merged ->
                        assertEquals(600, merged.vault.entries.size); assertEquals(500, merged.vault.deletions.size)
                        val expected = (1..1000).filter { it % 4 <= 1 } + (1001..1100)
                        assertEquals(expected.map(::id).toSet(), merged.vault.entries.map { it.id }.toSet())
                        merged.vault.entries.forEach { entry ->
                            val n = UUID.fromString(entry.id).leastSignificantBits.toInt()
                            assertEquals(n, entry.secret.useBytes { java.nio.ByteBuffer.wrap(it).int })
                            assertEquals(when { n > 1000 -> "entry-$n"; n % 4 == 0 -> "left-$n"; else -> "right-$n" }, entry.accountLabel)
                        }
                        complete(b, r, l).use { assertEquals(encoded(merged), encoded(it)) }
                        complete(merged, merged, merged).use { assertEquals(encoded(merged), encoded(it)) }
                    }
                    assertEquals(1000, b.vault.entries.size)
                }
            }
        }
    }
}
