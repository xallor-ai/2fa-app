package com.xallor.app

import com.xallor.otp.Totp
import com.xallor.vault.VaultDocument

/** Resolve a live entry at activation time; rendered rows are display-only snapshots. */
internal fun currentTokenCode(document: VaultDocument?, id: String, available: Boolean, epochMillis: Long): String? {
    if (!available || epochMillis < 0) return null
    val token = document?.entries?.find { it.id == id } ?: return null
    return Totp.generate(token.secret, token.parameters, epochMillis / 1000)
}
