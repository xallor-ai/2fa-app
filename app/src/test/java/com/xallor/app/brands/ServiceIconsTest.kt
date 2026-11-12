package com.xallor.app.brands

import java.util.Locale
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class ServiceIconsTest {
    @Test fun knownAliasesAreExactAndLocaleIndependent() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("github", ServiceIcons.match("  GITHUB  ")?.id)
            assertEquals("github", ServiceIcons.match("https://www.github.com/settings/security")?.id)
            assertEquals("proton", ServiceIcons.match("Proton Mail")?.id)
            assertEquals("amazonwebservices", ServiceIcons.match("AWS")?.id)
            assertEquals("google", ServiceIcons.match("accounts.google.com")?.id)
        } finally { Locale.setDefault(previous) }
    }
    @Test fun unrelatedNamesAndHostsNeverMatchBySubstring() {
        for (issuer in listOf("not-github", "github.com.example.test", "https://github.com@evil.test/", "https://bad host/", "")) {
            assertNull(ServiceIcons.match(issuer), issuer)
        }
    }
    @Test fun explicitChoiceAndLetterOverrideAutomaticAndUnknownIdsStayFallback() {
        assertEquals("figma", ServiceIcons.resolve("GitHub", "figma")?.id)
        assertEquals("github", ServiceIcons.resolve("GitHub", null)?.id)
        assertNull(ServiceIcons.resolve("GitHub", "letter"))
        assertNull(ServiceIcons.resolve("GitHub", "future-icon"))
        assertEquals("#", ServiceIcons.letter("  "))
        assertEquals("🔐", ServiceIcons.letter(" 🔐service"))
        assertEquals(13, ServiceIcons.all.map { it.id }.toSet().size)
    }
}
