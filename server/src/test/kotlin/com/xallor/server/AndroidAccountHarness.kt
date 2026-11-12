package com.xallor.server

import com.xallor.protocol.WireBytes
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/** Test classpath only: real local backend/SMTP receiver and ephemeral test identity. */
fun main(args: Array<String>) {
    require(args.size==1)
    val directory = Path.of(args[0]); require(Files.isDirectory(directory))
    val raw = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
    val secrets = try { ServerSecrets(raw) } finally { raw.fill(0) }
    val inbox = SmtpInbox()
    val store = AccountStore(directory.resolve("device-test.db"),secrets)
    val server = XallorServer(AccountService(store,secrets,inbox.sender))
    val port = server.start()
    val heldHead = HeldHeadProxy(port)
    val controlToken=secrets.token()
    val controls=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
    val executor=Executors.newCachedThreadPool()
    controls.executor=executor
    controls.createContext("/head-gate") { exchange ->
        try {
            if(exchange.requestHeaders.getFirst("Authorization")!="Bearer $controlToken") exchange.sendResponseHeaders(403,-1)
            else {
                when (exchange.requestMethod) {
                    "POST" -> heldHead.arm(if(exchange.requestURI.rawQuery=="target=write") "write" else {
                        require(exchange.requestURI.rawQuery==null);"head"
                    })
                    "DELETE" -> heldHead.release()
                    "GET" -> Unit
                    else -> error("Unsupported gate command")
                }
                val bytes=heldHead.status().toString().toByteArray()
                exchange.responseHeaders.add("Content-Type","application/json")
                exchange.sendResponseHeaders(200,bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
            }
        } catch (_: Exception) { runCatching { exchange.sendResponseHeaders(409,-1) } }
        finally { exchange.close() }
    }
    controls.createContext("/sync-count") { exchange ->
        try {
            if(exchange.requestMethod!="GET" || exchange.requestHeaders.getFirst("Authorization")!="Bearer $controlToken") exchange.sendResponseHeaders(403,-1)
            else {
                val bytes=buildJsonObject { put("requests",server.syncRequestCount) }.toString().toByteArray()
                exchange.responseHeaders.add("Content-Type","application/json")
                exchange.sendResponseHeaders(200,bytes.size.toLong()); exchange.responseBody.use { it.write(bytes) }
            }
        } finally { exchange.close() }
    }
    controls.createContext("/sync-audit") { exchange ->
        try {
            if(exchange.requestMethod!="GET" || exchange.requestHeaders.getFirst("Authorization")!="Bearer $controlToken") exchange.sendResponseHeaders(403,-1)
            else {
                val bytes=heldHead.audit().toString().toByteArray()
                exchange.responseHeaders.add("Content-Type","application/json")
                exchange.sendResponseHeaders(200,bytes.size.toLong());exchange.responseBody.use {it.write(bytes)}
            }
        } finally {exchange.close()}
    }
    controls.createContext("/next-code") { exchange ->
        try {
            if(exchange.requestMethod!="GET" || exchange.requestHeaders.getFirst("Authorization")!="Bearer $controlToken") {
                exchange.sendResponseHeaders(403,-1)
            } else {
                val message=inbox.receive()
                val bytes=buildJsonObject { put("email",message.recipient); put("code",message.code) }.toString().toByteArray()
                exchange.responseHeaders.add("Content-Type","application/json")
                exchange.sendResponseHeaders(200,bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        } finally { exchange.close() }
    }
    controls.start()
    register(ApiClient(port),inbox,"android-client@example.test").use { user ->
        val recovery = user.enrollment.recoveryKey.export()
        val snapshot = user.enrollment.vaultKey.sealSnapshot("Android transport interoperability".toByteArray(),1,1)
        try {
            Files.writeString(directory.resolve("input.json"),buildJsonObject {
                put("port",port); put("heldHeadPort",heldHead.port); put("email",user.email); put("password",ServiceFixture.PASSWORD)
                put("recovery",String(recovery)); put("snapshot",WireBytes.encode(snapshot))
                put("controlPort",controls.address.port); put("controlToken",controlToken)
            }.toString())
        } finally { recovery.fill('\u0000'); snapshot.fill(0) }
    }
    Runtime.getRuntime().addShutdownHook(Thread { controls.stop(0); executor.shutdownNow(); heldHead.close(); server.close(); store.close(); inbox.close(); secrets.close() })
    println("Xallor device account harness ready")
    CountDownLatch(1).await()
}
