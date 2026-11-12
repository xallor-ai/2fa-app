package com.xallor.app.about

import java.net.URI
import kotlinx.serialization.json.*

internal const val SUPPORT_EMAIL = "support@xallor.com"
internal data class ReviewListing(val applicationId: String, val webUrl: String, val storePackage: String?)
internal data class CommunityChannel(val id: String, val title: String, val kind: String, val link: String?, val qrAsset: String?)
internal data class AboutConfiguration(val review: ReviewListing?, val communities: List<CommunityChannel>) {
    companion object {
        fun pending() = AboutConfiguration(null, listOf(
            CommunityChannel("wechat", "微信群", "qr", null, null),
            CommunityChannel("douyin", "抖音", "link", null, null),
        ))

        /** Bundled, versioned configuration. No remote fetch when opening the page. */
        fun parse(text: String): AboutConfiguration = try {
            require(text.length <= 16_384)
            val root = Json.parseToJsonElement(text).jsonObject
            require(root.keys == setOf("version", "review", "communities"))
            root.getValue("version").jsonPrimitive.let { require(!it.isString && it.int == 1) }
            fun JsonObject.string(name: String): String = getValue(name).jsonPrimitive.let { require(it.isString); it.content }
            fun JsonObject.optional(name: String): String? = get(name)?.takeUnless { it == JsonNull }?.jsonPrimitive?.let { require(it.isString); it.content }
            fun https(value: String): String {
                require(value.length in 1..2048 && value.none { it.isWhitespace() || it.isISOControl() })
                val uri = URI(value)
                require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port in listOf(-1, 443))
                return value
            }
            fun packageName(value: String): String {
                require(value.length <= 256 && value.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")))
                return value
            }
            val listing = root.getValue("review").takeUnless { it == JsonNull }?.jsonObject?.let {
                require(it.keys == setOf("applicationId", "webUrl", "storePackage"))
                ReviewListing(packageName(it.string("applicationId")), https(it.string("webUrl")), it.optional("storePackage")?.let(::packageName))
            }
            val channels = root.getValue("communities").jsonArray.also { require(it.size <= 12) }.map { item ->
                val obj = item.jsonObject
                require(obj.keys == setOf("id", "title", "kind", "link", "qrAsset"))
                val id = obj.string("id").also { require(it.matches(Regex("[a-z][a-z0-9-]{0,31}"))) }
                val title = obj.string("title").also { require(it.isNotBlank() && it.length <= 40 && it.none(Char::isISOControl)) }
                val kind = obj.string("kind").also { require(it in setOf("link", "qr")) }
                val link = obj.optional("link")?.let(::https)
                val qr = obj.optional("qrAsset")?.also { require(it.matches(Regex("community-[a-z0-9-]{1,40}\\.png"))) }
                require(if (kind == "link") qr == null else link == null)
                CommunityChannel(id, title, kind, link, qr)
            }
            require(channels.map { it.id }.distinct().size == channels.size)
            AboutConfiguration(listing, channels)
        } catch (_: Exception) { throw IllegalArgumentException("Invalid application information configuration") }
    }
}

internal data class ExternalDestination(val uri: String, val packageName: String? = null)
internal enum class ReviewOpenResult { NOT_CONFIGURED, OPENED, NO_HANDLER }

/** Only explicit owner-supplied listings are launched; never infer a published app ID. */
internal fun openReview(listing: ReviewListing?, launch: (ExternalDestination) -> Boolean): ReviewOpenResult {
    if (listing == null) return ReviewOpenResult.NOT_CONFIGURED
    if (launch(ExternalDestination("market://details?id=${listing.applicationId}", listing.storePackage))) return ReviewOpenResult.OPENED
    return if (launch(ExternalDestination(listing.webUrl))) ReviewOpenResult.OPENED else ReviewOpenResult.NO_HANDLER
}
