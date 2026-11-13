package com.xallor.server

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Shared owned process for actual installed production JAR tests. */
internal class DistributionServerProcess(database: Path, secret: Path, smtp: Int, proxyEnvironment:Map<String,String> = emptyMap()): AutoCloseable {
    init {require(proxyEnvironment.keys.all {it in setOf("XALLOR_TRUST_TLS_PROXY","XALLOR_CLIENT_IP_PROXIES")})}
    private val output=ByteArrayOutputStream()
    private val distribution=Path.of(System.getProperty("xallor.server.distribution"))
    private val executable=Path.of(System.getProperty("java.home"),"bin",if(System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java").toString()
    val process: Process=ProcessBuilder(executable,"-Xmx256m","-cp",distribution.resolve("lib").toString()+File.separator+"*","com.xallor.server.ServerMainKt")
        .redirectErrorStream(true).apply {
            // Never borrow an operator's SMTP credentials, origin or JVM agents.
            environment().keys.removeIf { key -> key.startsWith("XALLOR_",ignoreCase=true) ||
                listOf("JAVA_TOOL_OPTIONS","_JAVA_OPTIONS","JDK_JAVA_OPTIONS","CLASSPATH").any {it.equals(key,ignoreCase=true)} }
            environment().putAll(mapOf("XALLOR_DATABASE" to database.toString(),"XALLOR_SERVER_SECRET_FILE" to secret.toString(),
                "XALLOR_SMTP_HOST" to "127.0.0.1","XALLOR_SMTP_PORT" to smtp.toString(),"XALLOR_SMTP_FROM" to "support@example.test",
                "XALLOR_SMTP_STARTTLS" to "false","XALLOR_ALLOW_LOCAL_SMTP" to "true","XALLOR_BIND" to "127.0.0.1","XALLOR_PORT" to "0"))
            environment().putAll(proxyEnvironment)
        }.start()
    private val reader=Thread({process.inputStream.use { input ->
        val bytes=ByteArray(2048)
        while(true) {val n=input.read(bytes);if(n<0) break;if(output.size()+n<262144) output.write(bytes,0,n)}
    }},"distribution-main-output").apply {isDaemon=true;start()}
    fun ready(checkHealth:Boolean=true): ApiClient {
        repeat(300) {
            assertTrue(process.isAlive,"Production process exited before readiness")
            Regex("Xallor server ready on 127\\.0\\.0\\.1:([0-9]+)").find(output.toString(Charsets.UTF_8))?.let {
                return ApiClient(it.groupValues[1].toInt()).also { api -> if(checkHealth) api.raw("GET","/health").ok() }
            }
            Thread.sleep(100)
        }
        error("Production process readiness timed out")
    }
    override fun close() {
        if(process.isAlive) process.destroyForcibly()
        assertTrue(process.waitFor(10,TimeUnit.SECONDS));reader.join(5000);assertFalse(reader.isAlive)
    }
}
