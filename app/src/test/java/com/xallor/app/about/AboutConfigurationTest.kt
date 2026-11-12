package com.xallor.app.about

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class AboutConfigurationTest {
    private val pending = """{"version":1,"review":null,"communities":[{"id":"wechat","title":"微信群","kind":"qr","link":null,"qrAsset":null},{"id":"douyin","title":"抖音","kind":"link","link":null,"qrAsset":null}]}"""
    private fun listing(url: String = "https://example.com/listing") = """{"applicationId":"org.example.authenticator","webUrl":"$url","storePackage":"org.example.store"}"""

    @Test fun unconfiguredChannelsRemainVisibleWithoutInventedTargets() {
        val config = AboutConfiguration.parse(pending)
        assertEquals(AboutConfiguration.pending(), config)
        assertEquals(ReviewOpenResult.NOT_CONFIGURED, openReview(config.review) { throw AssertionError("Unconfigured listing must not launch") })
    }

    @Test fun configuredStoreIsTriedBeforeItsExplicitWebFallback() {
        val config = AboutConfiguration.parse(pending.replace("\"review\":null", "\"review\":${listing()}"))
        val calls = mutableListOf<ExternalDestination>()
        assertEquals(ReviewOpenResult.OPENED, openReview(config.review) { calls += it; calls.size == 2 })
        assertEquals(listOf(ExternalDestination("market://details?id=org.example.authenticator", "org.example.store"),
            ExternalDestination("https://example.com/listing")), calls)
    }

    @Test fun nativeSuccessDoesNotLaunchSecondDestinationAndMissingHandlersAreReported() {
        val value = AboutConfiguration.parse(pending.replace("\"review\":null", "\"review\":${listing()}"))
        var count = 0
        assertEquals(ReviewOpenResult.OPENED, openReview(value.review) { count++; true })
        assertEquals(1, count)
        assertEquals(ReviewOpenResult.NO_HANDLER, openReview(value.review) { false })
    }

    @Test fun externalUrlsRejectUnsafeSchemesCredentialsAndNonDefaultPorts() {
        for (url in listOf("http://example.com", "javascript:alert(1)", "https://user:password@example.com", "https://example.com:8443", "https://example.com/has space", "https:///missing-host")) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                AboutConfiguration.parse(pending.replace("\"review\":null", "\"review\":${listing(url)}"))
            }
            assertEquals("Invalid application information configuration", error.message)
        }
    }

    @Test fun configuredCommunityLinkAndBundledQrRemainDistinct() {
        val value = AboutConfiguration.parse(pending
            .replace("\"qrAsset\":null}", "\"qrAsset\":\"community-wechat.png\"}")
            .replace("\"kind\":\"link\",\"link\":null,\"qrAsset\":\"community-wechat.png\"", "\"kind\":\"link\",\"link\":\"https://example.com/community\",\"qrAsset\":null"))
        assertEquals("community-wechat.png", value.communities[0].qrAsset)
        assertEquals("https://example.com/community", value.communities[1].link)
        assertNull(value.communities[1].qrAsset)
    }

    @Test fun invalidSchemaDuplicatesAndAssetTraversalFailClosed() {
        val invalid = listOf(pending.replace("\"version\":1", "\"version\":2"), pending.replace("\"version\":1", "\"version\":\"1\""), pending.replace("\"id\":\"douyin\"", "\"id\":\"wechat\""),
            pending.replace("\"qrAsset\":null", "\"qrAsset\":\"../secret.png\""),
            pending.replace("\"kind\":\"qr\",\"link\":null", "\"kind\":\"qr\",\"link\":\"https://example.com\""),
            pending.replace("\"version\":1", "\"unexpected\":true,\"version\":1"), " ".repeat(16_385), "{}")
        for (text in invalid) assertThrows(IllegalArgumentException::class.java) { AboutConfiguration.parse(text) }
    }
}
