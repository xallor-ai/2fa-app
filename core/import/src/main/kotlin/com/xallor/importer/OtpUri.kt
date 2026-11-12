package com.xallor.importer

import com.xallor.model.*
import com.xallor.otp.Base32
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

enum class ImportError { INVALID_URI, TOO_LARGE, UNSUPPORTED_TYPE, INVALID_LABEL, INVALID_SECRET, INVALID_PARAMETERS, INVALID_BATCH }

/** Carries only safe error categories, never an exception cause containing a URI. */
class ImportException(val error: ImportError) : IllegalArgumentException(error.name)

object OtpUri {
    const val MAX_URI_LENGTH = 32768

    class Parsed(val token: TokenEntry, val labelIssuer: String?, val parameterIssuer: String?) {
        override fun toString() = "ParsedOtpUri([REDACTED])"
    }
    fun parse(text: String): TokenEntry = parseWithMetadata(text).token

    /** Caller owns token. Carries parsed provenance only, never retains the source URI. */
    fun parseWithMetadata(text: String): Parsed {
        val uri = checkedUri(text)
        if (uri.scheme != "otpauth" || uri.host != "totp") throw ImportException(ImportError.UNSUPPORTED_TYPE)
        if (uri.port != -1 || uri.rawUserInfo != null || uri.rawFragment != null) throw ImportException(ImportError.INVALID_URI)
        val params = queryParameters(uri.rawQuery ?: throw ImportException(ImportError.INVALID_PARAMETERS))
        val label = decode(uri.rawPath?.removePrefix("/") ?: "")
        val separator = label.indexOf(':')
        val prefix = if (separator >= 0) label.substring(0, separator).trim() else null
        val account = if (separator >= 0) label.substring(separator + 1).trim() else label.trim()
        val issuer = params["issuer"] ?: prefix ?: ""
        if (!validLabel(issuer, true) || !validLabel(account) || account.contains(':') || issuer.contains(':') ||
            (prefix != null && (prefix.isBlank() || prefix != issuer))) throw ImportException(ImportError.INVALID_LABEL)
        val otp = try {
            OtpParameters(
                OtpAlgorithm.valueOf(params["algorithm"] ?: "SHA1"),
                params["digits"]?.let { strictInteger(it) } ?: 6,
                params["period"]?.let { strictInteger(it) } ?: 30,
            )
        } catch (_: IllegalArgumentException) { throw ImportException(ImportError.INVALID_PARAMETERS) }
        if (params.containsKey("counter")) throw ImportException(ImportError.INVALID_PARAMETERS)
        val bytes = try { Base32.decode(params["secret"] ?: "") }
            catch (_: IllegalArgumentException) { throw ImportException(ImportError.INVALID_SECRET) }
        try {
            if (bytes.size !in 10..128) throw ImportException(ImportError.INVALID_SECRET)
            return Parsed(TokenEntry(issuer, account, SecretBytes(bytes), otp), prefix, params["issuer"])
        } finally { bytes.fill(0) }
    }

    fun export(entry: TokenEntry): String = entry.secret.useBytes { bytes ->
        val label = if (entry.issuer.isEmpty()) entry.accountLabel else "${entry.issuer}:${entry.accountLabel}"
        "otpauth://totp/${encode(label)}?secret=${Base32.encode(bytes)}&issuer=${encode(entry.issuer)}" +
            "&algorithm=${entry.parameters.algorithm.name}&digits=${entry.parameters.digits}&period=${entry.parameters.periodSeconds}"
    }

    internal fun checkedUri(text: String): URI {
        if (text.length > MAX_URI_LENGTH) throw ImportException(ImportError.TOO_LARGE)
        return try { URI(text) } catch (_: Exception) { throw ImportException(ImportError.INVALID_URI) }
    }

    internal fun queryParameters(raw: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        for (part in raw.split('&')) {
            val split = part.indexOf('=')
            if (split <= 0) throw ImportException(ImportError.INVALID_PARAMETERS)
            val key = decode(part.substring(0, split))
            if (result.put(key, decode(part.substring(split + 1))) != null) throw ImportException(ImportError.INVALID_PARAMETERS)
        }
        return result
    }

    private fun strictInteger(value: String): Int {
        require(value.isNotEmpty() && value.all { it in '0'..'9' })
        return value.toInt()
    }

    internal fun decode(raw: String): String = try {
        val bytes = ByteArrayOutputStream()
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '%') {
                require(i + 2 < raw.length)
                bytes.write(raw.substring(i + 1, i + 3).toInt(16)); i += 3
            } else {
                val cp = raw.codePointAt(i)
                bytes.write(String(Character.toChars(cp)).toByteArray(Charsets.UTF_8))
                i += Character.charCount(cp)
            }
        }
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    } catch (_: Exception) { throw ImportException(ImportError.INVALID_URI) }

    private fun encode(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val n = byte.toInt() and 255
            if (n.toChar() in 'A'..'Z' || n.toChar() in 'a'..'z' || n.toChar() in '0'..'9' || n.toChar() in "-._~") append(n.toChar())
            else append("%%%02X".format(n))
        }
    }
}
