package com.xallor.model

import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Display metadata only. Exact matches precede word matches, then service-name typos. */
class TokenSearch(query: String) {
    private val query = normalize(query.take(257))
    private val terms = this.query.split(whitespace)
    private val canMatchTypo = this.query.matches(latinQuery)
    private val typoLimit = if (this.query.length >= 9) 2 else 1
    // Only service-name edit distance is shared. Account/alias matches are still
    // evaluated for every row, before consulting this query-local cache.
    private val serviceTypos = ConcurrentHashMap<String, Boolean>()

    fun rank(issuer: String, account: String, alias: String? = null, automatic: String? = null): Int? {
        if (query.isEmpty()) return 0
        if (query.length > 256) return null
        val service = normalize(issuer)
        val original = normalize(account)
        val display = normalize(alias.orEmpty())
        val cached = normalize(automatic.orEmpty())
        if (query == service || query == original || query == display || query == cached) return 0
        val combined = "$service $original $display $cached"
        if (terms.all { it in combined }) return 1
        // Do not guess usernames, short queries, or non-Latin identifiers.
        if (!canMatchTypo) return null
        val matches = serviceTypos.getOrPut(service) {
            val words = service.split(serviceSeparators) + service.replace(serviceNonLatin, "")
            words.any { it.length >= 4 && abs(it.length - query.length) <= typoLimit && distance(query, it) <= typoLimit }
        }
        return if (matches) 2 else null
    }

    private fun distance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) current[j] = minOf(current[j - 1] + 1, previous[j] + 1,
                previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            previous = current
        }
        return previous[b.length]
    }

    private fun normalize(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)

    companion object {
        private val whitespace = Regex("\\s+")
        private val latinQuery = Regex("[a-z0-9]{4,24}")
        private val serviceSeparators = Regex("[^a-z0-9]+")
        private val serviceNonLatin = Regex("[^a-z0-9]")
    }
}
