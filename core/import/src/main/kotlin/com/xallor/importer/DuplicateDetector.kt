package com.xallor.importer

import com.xallor.model.TokenEntry
import java.security.MessageDigest

/** In-memory identity only. Names/aliases never decide whether two seeds are identical. */
object DuplicateDetector {
    fun sameCredential(left: TokenEntry, right: TokenEntry): Boolean {
        if (left.parameters != right.parameters) return false
        return left.secret.useBytes { a -> right.secret.useBytes { b -> MessageDigest.isEqual(a, b) } }
    }
}
