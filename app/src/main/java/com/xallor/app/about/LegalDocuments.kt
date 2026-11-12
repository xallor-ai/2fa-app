package com.xallor.app.about

import android.content.res.AssetManager
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.serialization.json.*

internal data class NoticeDocument(val id: String, val label: String)
internal data class ComponentNotice(val coordinate: String, val name: String, val license: String, val documents: List<NoticeDocument>)

internal fun parseNotices(text: String): List<ComponentNotice> {
    require(text.length <= 524_288)
    val root = Json.parseToJsonElement(text).jsonObject
    root.getValue("version").jsonPrimitive.let { require(!it.isString && it.int == 1) }
    val components = root.getValue("components").jsonArray.also { require(it.size in 1..500) }.map { value ->
        val item = value.jsonObject
        fun field(key: String) = item.getValue(key).jsonPrimitive.let {
            require(it.isString && it.content.length in 1..512 && it.content.none(Char::isISOControl)); it.content
        }
        val docs = item.getValue("documents").jsonArray.also { require(it.size in 1..30) }.map {
            val doc = it.jsonObject
            val id = doc.getValue("id").jsonPrimitive.content.also { require(it.matches(Regex("[a-f0-9]{64}"))) }
            val label = doc.getValue("label").jsonPrimitive.content.also { require(it.length in 1..512 && it.none(Char::isISOControl)) }
            NoticeDocument(id, label)
        }
        ComponentNotice(field("coordinate"), field("name"), field("license"), docs)
    }
    require(components.map { it.coordinate }.distinct().size == components.size)
    return components
}

internal fun AssetManager.noticeIndex(): List<ComponentNotice> = open("legal/notices.json").use {
    val bytes = it.noticeBytes(524_288)
    parseNotices(bytes.toString(Charsets.UTF_8))
}
internal fun AssetManager.noticeText(document: NoticeDocument): String = open("legal/texts/${document.id}.txt").use {
    val bytes = it.noticeBytes(131_072)
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { b -> "%02x".format(b) }
    require(digest == document.id)
    bytes.toString(Charsets.UTF_8)
}

private fun InputStream.noticeBytes(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        val count = read(buffer)
        if (count < 0) return output.toByteArray()
        require(output.size() + count <= limit)
        output.write(buffer, 0, count)
    }
}
