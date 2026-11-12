package com.xallor.app.profile

import java.io.Closeable

/** App-owned hook surface. Core and UI compile without the optional implementation or provider. */
interface ProfileHooks : Closeable {
    fun attach(key: ByteArray)
    fun policy(identity: String?, unlocked: Boolean, networkAllowed: Boolean)
    fun refresh()
    fun prepareCommit(): (String,String?,Long) -> Unit
    fun invalidate(entryId: String)
    fun detach()
}
