package com.xallor.importer

import com.xallor.model.*
import com.xallor.otp.Base32

/** Local manual entry; no synthetic scan provenance and no intermediate URI containing the seed. */
object ManualToken {
    fun parameters(algorithm: OtpAlgorithm, digits: Int, period: String): OtpParameters = try {
        require(period.isNotEmpty() && period.length <= 5 && period.all { it in '0'..'9' })
        OtpParameters(algorithm, digits, period.toInt())
    } catch (_: IllegalArgumentException) { throw ImportException(ImportError.INVALID_PARAMETERS) }

    /** Caller owns the returned secret. UI strings are not a wipeable secret container. */
    fun create(issuer: String, account: String, secret: String, algorithm: OtpAlgorithm = OtpAlgorithm.SHA1,
               digits: Int = 6, period: String = "30"): TokenEntry {
        if (issuer.length > 256 || account.length > 256) throw ImportException(ImportError.INVALID_LABEL)
        val service = issuer.trim()
        val label = account.trim()
        if (!validLabel(service, true) || !validLabel(label) || ':' in service || ':' in label)
            throw ImportException(ImportError.INVALID_LABEL)
        val parameters = parameters(algorithm, digits, period)
        if (secret.length > 512) throw ImportException(ImportError.INVALID_SECRET)
        // Allow grouping whitespace from manual/pasted Base32, not punctuation or arbitrary Unicode.
        val bytes = try { Base32.decode(secret.filterNot { it in " \t\r\n" }) }
            catch (_: IllegalArgumentException) { throw ImportException(ImportError.INVALID_SECRET) }
        try {
            if (bytes.size !in 10..128) throw ImportException(ImportError.INVALID_SECRET)
            val owned = SecretBytes(bytes)
            try { return TokenEntry(service, label, owned, parameters) }
            catch (error: Exception) { owned.close(); throw error }
        } finally { bytes.fill(0) }
    }
}
