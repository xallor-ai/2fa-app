package com.xallor.app.profile

import com.xallor.github.GitHubProfileAdapter
import com.xallor.profile.ProfileSession
import com.xallor.profile.storage.ProfileCoordinator
import com.xallor.vault.VaultDocument
import kotlinx.coroutines.CoroutineScope
import java.nio.file.Path

object ProfileFactory {
    fun create(scope: CoroutineScope, root: Path, snapshot: () -> Pair<Long,VaultDocument>?, changed: () -> Unit): ProfileHooks {
        val adapter=GitHubProfileAdapter()
        val host=ProfileCoordinator(scope,root,listOf(adapter),snapshot,changed)
        return object : ProfileHooks {
            override fun attach(key: ByteArray) = host.attach(key)
            override fun policy(identity: String?, unlocked: Boolean, networkAllowed: Boolean) = host.policy(ProfileSession(identity,unlocked,networkAllowed))
            override fun refresh() = host.refresh()
            override fun prepareCommit(): (String,String?,Long) -> Unit = host.prepareCommit()
            override fun invalidate(entryId: String) = host.invalidate(entryId)
            override fun detach() = host.detach()
            override fun close() { host.close();adapter.close() }
        }
    }
}
