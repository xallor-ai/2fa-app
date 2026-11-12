package com.xallor.app.profile

import com.xallor.vault.VaultDocument
import kotlinx.coroutines.CoroutineScope
import java.nio.file.Path

object ProfileFactory {
    fun create(scope: CoroutineScope, root: Path, snapshot: () -> Pair<Long,VaultDocument>?, changed: () -> Unit): ProfileHooks = object : ProfileHooks {
        override fun attach(key: ByteArray) {}
        override fun policy(identity: String?, unlocked: Boolean, networkAllowed: Boolean) {}
        override fun refresh() {}
        override fun prepareCommit(): (String,String?,Long) -> Unit = { _,_,_ -> }
        override fun invalidate(entryId: String) {}
        override fun detach() {}
        override fun close() {}
    }
}
