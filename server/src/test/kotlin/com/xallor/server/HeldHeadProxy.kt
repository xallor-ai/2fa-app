package com.xallor.server

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Test classpath only. Forwards to CIO/SQLite; holds one real head or committed-write response. */
internal class HeldHeadProxy(targetPort: Int) : Closeable {
    private val target = "http://127.0.0.1:$targetPort"
    private val pool = Executors.newCachedThreadPool()
    private val client = HttpClient.newBuilder().executor(pool).connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER).build()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private class Gate(val target: String) {
        val id = java.util.UUID.randomUUID().toString()
        val release = CountDownLatch(1)
        @Volatile var preparedAt = 0L
        @Volatile var releasedAt = 0L
        @Volatile var downstreamWritten = false
        @Volatile var head: JsonObject? = null
        @Volatile var prepared = false
        @Volatile var completed = false
        @Volatile var timedOut = false
        @Volatile var status = 0
        @Volatile var operationId: String? = null
        @Volatile var requestSha256: String? = null
    }
    private val next = AtomicReference<Gate?>()
    @Volatile private var latest: Gate? = null
    private val auditEvents = java.util.ArrayDeque<JsonObject>()
    private var auditSequence = 0L
    private val requestEntries=java.util.ArrayDeque<JsonObject>()
    private var requestSequence=0L
    @Synchronized private fun started(method:String,path:String) {
        if(!path.startsWith("/v1/sync/")) return
        requestEntries.addLast(buildJsonObject {put("sequence",++requestSequence);put("method",method);put("path",path)})
        while(requestEntries.size>256) requestEntries.removeFirst()
    }
    /** Test-only metadata. Never retain headers, request bodies or ciphertext. */
    private fun requestMetadata(method:String,path:String,body:ByteArray):JsonObject? {
        if(method!="PUT" || path!="/v1/sync/snapshot") return null
        val id=runCatching {Json.parseToJsonElement(body.toString(Charsets.UTF_8)).jsonObject["operationId"]?.jsonPrimitive?.content}.getOrNull()
        if(id==null || !Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matches(id)) return null
        return buildJsonObject {put("operationId",id);put("requestSha256",java.security.MessageDigest.getInstance("SHA-256").digest(body).joinToString("") {"%02x".format(it)})}
    }
    @Synchronized private fun record(method:String,path:String,status:Int,bytes:ByteArray,metadata:JsonObject?) {
        if(!path.startsWith("/v1/sync/")) return
        val error=if(status>=400) runCatching {Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject["error"]?.jsonPrimitive?.content}.getOrNull() else null
        val safe=error?.takeIf {it in setOf("sync_reauthentication_required","reauthentication_required","sync_epoch_conflict",
            "revision_conflict","sync_confirmation_required","sync_not_authorized","invalid_credentials","invalid_request","unavailable")}
        auditEvents.addLast(buildJsonObject {
            put("sequence",++auditSequence);put("method",method);put("path",path);put("status",status)
            put("error",if(status<400) JsonNull else JsonPrimitive(safe ?: "other"))
            metadata?.forEach {(key,value)->put(key,value)}
        })
        while(auditEvents.size>256) auditEvents.removeFirst()
    }
    @Synchronized fun audit():JsonObject=buildJsonObject {
        put("lastSequence",auditSequence);put("events",JsonArray(auditEvents.toList()))
        put("lastRequestSequence",requestSequence);put("requests",JsonArray(requestEntries.toList()))
    }
    val port get() = server.address.port
    @Synchronized fun arm(target: String = "head") {
        require(target in setOf("head","write"))
        check(latest == null || latest!!.completed) { "A held response is already pending" }
        val gate = Gate(target); latest = gate; check(next.compareAndSet(null, gate))
    }
    @Synchronized fun release() { latest?.let { gate ->
        if(gate.release.count>0) {gate.releasedAt=System.nanoTime();gate.release.countDown()}
    } }
    fun status(): JsonObject = latest.let { gate -> buildJsonObject {
        put("armed", gate != null); put("prepared", gate?.prepared ?: false)
        put("released", gate?.release?.count == 0L); put("completed", gate?.completed ?: false)
        put("timedOut", gate?.timedOut ?: false); put("upstreamStatus", gate?.status ?: 0)
        put("requestId",gate?.id?.let(::JsonPrimitive) ?: JsonNull)
        put("head",gate?.head ?: JsonNull);put("downstreamWritten",gate?.downstreamWritten ?: false)
        put("target",gate?.target?.let(::JsonPrimitive) ?: JsonNull)
        put("operationId",gate?.operationId?.let(::JsonPrimitive) ?: JsonNull)
        put("requestSha256",gate?.requestSha256?.let(::JsonPrimitive) ?: JsonNull)
        put("preparedAgeMillis",if(gate!=null && gate.preparedAt>0) TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-gate.preparedAt) else -1)
        put("heldMillis",if(gate!=null && gate.preparedAt>0 && gate.releasedAt>=gate.preparedAt)
            TimeUnit.NANOSECONDS.toMillis(gate.releasedAt-gate.preparedAt) else -1)
    } }
    init {
        require(targetPort in 1..65535)
        server.executor = pool
        server.createContext("/") { exchange ->
            started(exchange.requestMethod,exchange.requestURI.path)
            val candidate=next.get()
            val matches=candidate!=null && when(candidate.target) {
                "head" -> exchange.requestMethod=="GET" && exchange.requestURI.path=="/v1/sync/head"
                "write" -> exchange.requestMethod=="PUT" && exchange.requestURI.path=="/v1/sync/snapshot"
                else -> false
            }
            val gate=if(matches && next.compareAndSet(candidate,null)) candidate else null
            try {
                val path = exchange.requestURI.toASCIIString()
                require(path.startsWith("/") && !path.startsWith("//") && exchange.requestURI.host == null)
                val body = exchange.requestBody.use { it.readNBytes(8 * 1024 * 1024 + 1) }
                require(body.size <= 8 * 1024 * 1024)
                val request = HttpRequest.newBuilder(URI.create(target + path)).timeout(Duration.ofSeconds(20))
                    .method(exchange.requestMethod, if (body.isEmpty()) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofByteArray(body))
                for (name in listOf("Authorization", "Content-Type", "Accept"))
                    exchange.requestHeaders.getFirst(name)?.let { request.header(name, it) }
                val response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream())
                val bytes = response.body().use { it.readNBytes(8 * 1024 * 1024 + 1) }
                require(bytes.size <= 8 * 1024 * 1024)
                val metadata=requestMetadata(exchange.requestMethod,exchange.requestURI.path,body)
                record(exchange.requestMethod,exchange.requestURI.path,response.statusCode(),bytes,metadata)
                if (gate != null) {
                    gate.status = response.statusCode()
                    val reply=if(gate.status==200) runCatching {Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject}.getOrNull() else null
                    gate.head=if(gate.target=="head") reply else reply?.get("head")?.jsonObject
                    gate.operationId=metadata?.get("operationId")?.jsonPrimitive?.content
                    gate.requestSha256=metadata?.get("requestSha256")?.jsonPrimitive?.content
                    gate.preparedAt = System.nanoTime();gate.prepared = true
                    if (!gate.release.await(45, TimeUnit.SECONDS)) { gate.timedOut = true; error("Held response not released") }
                }
                response.headers().firstValue("Content-Type").ifPresent { exchange.responseHeaders.add("Content-Type", it) }
                exchange.sendResponseHeaders(response.statusCode(), if (bytes.isEmpty()) -1 else bytes.size.toLong())
                if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes);it.flush() }
                if(gate!=null) gate.downstreamWritten=true
            } catch (_: Exception) {
                // Closing the app cancels its socket; a later write may legitimately fail.
                runCatching { exchange.sendResponseHeaders(502, -1) }
            } finally { exchange.close(); if (gate != null) gate.completed = true }
        }
        server.start()
    }
    override fun close() {
        release(); server.stop(0); pool.shutdownNow(); check(pool.awaitTermination(10, TimeUnit.SECONDS))
    }
}
