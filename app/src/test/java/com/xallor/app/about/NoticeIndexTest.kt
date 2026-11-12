package com.xallor.app.about

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NoticeIndexTest {
    private val entry = """{"coordinate":"example:library:1.0","name":"library","license":"Apache-2.0","documents":[{"id":"${"a".repeat(64)}","label":"License"}]}"""
    private fun index(entries: String = entry) = """{"version":1,"components":[$entries]}"""
    @Test fun retainsExactVersionAndEveryDocumentReference() {
        val result = parseNotices(index()).single()
        assertEquals("example:library:1.0", result.coordinate)
        assertEquals(NoticeDocument("a".repeat(64), "License"), result.documents.single())
    }
    @Test fun rejectsTraversalDuplicateCoordinatesAndMissingDocuments() {
        for (bad in listOf(index(entry.replace("a".repeat(64), "../../private")),index("$entry,$entry"),index(entry.replace(Regex("\\[\\{\\\"id\\\".*}]"),"[]")))) {
            assertThrows(Exception::class.java) { parseNotices(bad) }
        }
    }
    @Test fun rejectsUnknownOrStringVersionsAndUnboundedIndex() {
        for (bad in listOf(index().replace("\"version\":1", "\"version\":2"),index().replace("\"version\":1", "\"version\":\"1\"")," ".repeat(524_289), index(List(501) { entry }.joinToString(",")))) {
            assertThrows(Exception::class.java) { parseNotices(bad) }
        }
    }
}
