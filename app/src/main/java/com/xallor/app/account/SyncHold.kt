package com.xallor.app.account

/** A completion may run on any thread, including after its controller session was replaced. */
internal class SyncHold {
    private var current: Token? = null
    val held: Boolean get() = synchronized(this) { current != null }

    @Synchronized fun acquire(): Token = Token().also { current = it }
    @Synchronized fun clear() { current = null }

    inner class Token internal constructor() {
        /** True only for the first release of the currently owning operation. */
        fun release(): Boolean = synchronized(this@SyncHold) {
            if (current !== this) false else { current = null; true }
        }
    }
}
