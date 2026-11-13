package com.xallor.server

import java.net.InetAddress

/** Only an explicitly allowlisted TCP peer may supply one literal X-Real-IP. */
class ClientAddressPolicy private constructor(private val proxies:Set<String>) {
    fun resolve(peer:String,realIp:List<String>?):String {
        if(proxies.isEmpty() || literal(peer) !in proxies || realIp==null) return peer
        if(realIp.size!=1) throw ApiError(400,"invalid_client_address")
        return literal(realIp.single()) ?: throw ApiError(400,"invalid_client_address")
    }
    override fun toString()="ClientAddressPolicy([REDACTED])"
    companion object {
        fun configured(tlsProxy:Boolean,addresses:String=""):ClientAddressPolicy {
            require(addresses.length<=2048) {"Invalid client IP proxy configuration"}
            val peers=if(addresses.isBlank()) emptySet() else {
                val entries=addresses.split(',');require(entries.size<=32) {"Too many client IP proxies"}
                entries.map {requireNotNull(literal(it)) {"Client IP proxies must be literal addresses"}}.toSet()
            }
            require(peers.isEmpty() || tlsProxy) {"Client IP proxies require explicit TLS proxy declaration"}
            return ClientAddressPolicy(peers)
        }
        internal fun literal(raw:String):String? {
            if(raw.length>64) return null
            val text=raw.trim()
            if(text.isEmpty()) return null
            if(':' !in text) {
                val parts=text.split('.')
                if(parts.size!=4 || parts.any {it.isEmpty() || it.length>3 || it.any {c->c !in '0'..'9'} ||
                    (it.length>1 && it[0]=='0') || it.toInt()>255}) return null
                return parts.joinToString(".")
            }
            // A colon and only IPv6 literal characters exclude host names,
            // brackets, zones, ports-with-brackets and forwarding chains.
            if(text.length>45 || !text.matches(Regex("[0-9a-fA-F:.]+"))) return null
            return runCatching {InetAddress.getByName(text).hostAddress}.getOrNull()
        }
    }
}
