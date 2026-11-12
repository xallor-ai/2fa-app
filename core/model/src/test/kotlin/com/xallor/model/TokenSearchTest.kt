package com.xallor.model

import java.util.Locale
import kotlin.test.*

class TokenSearchTest {
    @Test fun `matches normalized account alias platform and words without changing data`() {
        assertEquals(0, TokenSearch("  ＧＩＴＨＵＢ ").rank("GitHub", "alex@example.com"))
        assertEquals(0, TokenSearch("ALEX@EXAMPLE.COM").rank("GitHub", "alex@example.com"))
        assertEquals(0, TokenSearch("工作").rank("GitHub", "alex", "工作"))
        assertEquals(1, TokenSearch("github alex").rank("GitHub", "alex@example.com", "工作"))
        assertEquals(1, TokenSearch("EXAMPLE").rank("GitHub", "alex@example.com"))
        assertEquals(0, TokenSearch(" \t ").rank("GitHub", "alex"))
        assertNull(TokenSearch("not present").rank("GitHub", "alex"))
    }

    @Test fun `only service names get bounded approximate matches`() {
        assertEquals(2, TokenSearch("gitlhub").rank("GitHub", "alex"))
        assertNull(TokenSearch("clodflar").rank("Cloudflare", "alex"))
        assertEquals(2, TokenSearch("clodflarx").rank("Cloudflare", "alex"))
        assertEquals(2, TokenSearch("cloudflarr").rank("Cloudflare", "alex"))
        assertEquals(2, TokenSearch("workspacr").rank("Google Workspace", "alex"))
        assertNull(TokenSearch("alexx").rank("GitHub", "alex"))
        assertNull(TokenSearch("git").rank("Notion", "alex"))
        assertNull(TokenSearch("gitlubzz").rank("GitHub", "alex"))
        assertNull(TokenSearch("邮箱名称错").rank("邮箱名称", "alex"))
        assertNull(TokenSearch("x".repeat(257)).rank("GitHub", "alex"))
    }

    @Test fun `normalization does not depend on device locale`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(0, TokenSearch("GITHUB").rank("GitHub", "alex"))
        } finally { Locale.setDefault(before) }
    }
    @Test fun `search includes automatic name even when user alias hides it`() {
        assertEquals(0, TokenSearch("NEW-HANDLE").rank("GitHub","old-handle","Personal","new-handle"))
        assertEquals(0, TokenSearch("Personal").rank("GitHub","old-handle","Personal","new-handle"))
        assertEquals(0, TokenSearch("old-handle").rank("GitHub","old-handle","Personal","new-handle"))
        assertEquals(1, TokenSearch("github new-handle").rank("GitHub","old-handle","Personal","new-handle"))
        assertNull(TokenSearch("new-handlr").rank("GitHub","old-handle","Personal","new-handle"))
    }

    @Test fun `repeated platform typo never replaces per-account exact and word ranks`() {
        val search=TokenSearch("gitlhub")
        repeat(3) {
            assertEquals(2,search.rank("GitHub","ordinary"))
            assertEquals(0,search.rank("GitHub","gitlhub"))
            assertEquals(1,search.rank("GitHub","prefix-gitlhub-suffix"))
            assertEquals(0,search.rank("GitHub","ordinary","gitlhub"))
            assertEquals(0,search.rank("GitHub","ordinary",null,"gitlhub"))
            assertEquals(2,search.rank("  ＧＩＴＨＵＢ  ","ordinary"))
            assertNull(search.rank("Dropbox","ordinary"))
            assertEquals(0,search.rank("Dropbox","gitlhub"))
            assertEquals(2,search.rank("GitHub","ordinary"))
        }
    }

    @Test fun `negative service result and different queries remain independent`() {
        val first=TokenSearch("alexx")
        assertNull(first.rank("GitHub","alex"))
        assertEquals(0,first.rank("GitHub","alexx"))
        assertNull(first.rank("GitHub","alex"))
        assertEquals(2,TokenSearch("gitlhub").rank("GitHub","alex"))
        assertNull(TokenSearch("gitlubzz").rank("GitHub","alex"))
        assertEquals(2,TokenSearch("workspacr").rank("Google Workspace","alex"))
        assertNull(TokenSearch("workspacr").rank("Google","alex"))
    }

    @Test fun `one query can safely serve concurrent readers with different accounts`() {
        val search=TokenSearch("gitlhub")
        val pool=java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val jobs=(0 until 100).map {index->pool.submit<Int?> {
                when(index%4) {
                    0 -> search.rank("GitHub","ordinary")
                    1 -> search.rank("GitHub","gitlhub")
                    2 -> search.rank("Dropbox","ordinary")
                    else -> search.rank("GitHub","prefix-gitlhub-suffix")
                }
            }}
            jobs.forEachIndexed {index,job->assertEquals(listOf(2,0,null,1)[index%4],job.get(10,java.util.concurrent.TimeUnit.SECONDS))}
        } finally {pool.shutdownNow()}
    }
}
