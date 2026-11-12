package com.xallor.app

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import com.xallor.account.AccountKeys
import com.xallor.account.AccountLocalCodec
import com.xallor.client.AccountClient
import com.xallor.client.AccountEndpoint
import com.xallor.protocol.*
import com.xallor.sync.CloudMutationStore
import com.xallor.sync.SyncEncryption
import com.xallor.vault.EncryptedFileStore
import org.json.JSONObject
import org.junit.Assert.*
import java.io.File
import java.security.MessageDigest

/** Uses the real backend's temporary public identity, never seeds a local account/session. */
internal class RecoveryAccountChecks(private val context: Context, private val rule: ComposeContentTestRule,
    private val model: () -> VaultViewModel) {
    private val fixture = JSONObject(context.filesDir.resolve("account-http-input.json").readText())

    fun waitFor(condition: () -> Boolean) = rule.waitUntil(60000, condition)
    fun tap(text: String) {
        waitFor { rule.onAllNodes(hasText(text) and hasClickAction()).fetchSemanticsNodes(atLeastOneRootRequired = false).size == 1 }
        val node = rule.onNode(hasText(text) and hasClickAction())
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().assertIsEnabled().performClick()
    }
    private fun field(name: String, value: String) {
        waitFor { rule.onAllNodesWithContentDescription(name).fetchSemanticsNodes(atLeastOneRootRequired = false).size == 1 }
        rule.onNodeWithContentDescription(name).performScrollTo().performTextReplacement(value)
    }
    private fun login() {
        tap("设置"); tap("登录/注册")
        waitFor { model().accounts.state.value.ready }
        field("邮箱", fixture.getString("email")); field("密码", fixture.getString("password")); tap("登录")
        current()
    }
    fun current() = waitFor {
        val state = model().accounts.state.value
        state.ready && state.unlocked && !state.busy && state.syncEnabled && state.syncStatus == "current"
    }
    private fun home() { rule.onNodeWithContentDescription("返回").performClick(); tap("令牌") }

    fun beforeLoss() {
        login()
        verifyRemote(mapOf("unavailable-original" to "unavailable-original"))
        home(); rule.awaitHomeToken("unavailable-original")
    }

    fun afterRecovery(key: ByteArray, selected: File, oldFiles: Map<String, String>) {
        assertFalse(model().accounts.state.value.unlocked)
        assertNull(model().accounts.state.value.info)
        login()
        waitFor { model().state.value.tokens.size == 2 }
        val scope = checkNotNull(model().accounts.state.value.info).scope
        EncryptedFileStore(selected.resolve("account.bin").toPath(), key, "xallor:account-local:v1").use { store ->
            val bytes = checkNotNull(store.read())
            try { AccountLocalCodec.decode(bytes).use { account ->
                assertEquals(fixture.getString("email"), account.session!!.account.email)
                assertEquals(scope, account.root!!.scope); assertTrue(account.syncEnabled)
            } } finally { bytes.fill(0) }
        }
        assertTrue("Old account must not be readable using the new local key", runCatching {
            EncryptedFileStore(context.noBackupFilesDir.resolve("account.bin").toPath(), key, "xallor:account-local:v1").use { it.read()?.fill(0) }
        }.isFailure)
        verifyRemote(mapOf("unavailable-original" to "unavailable-original", "restored-credential" to "recovered-alias"))
        assertEquals(oldFiles, oldSnapshot(context.noBackupFilesDir))

        // Exercise cloud-actions under the selected root, then download the edit through automatic sync.
        rule.onNodeWithContentDescription("账号同步").performScrollTo().performClick()
        waitFor { !model().accounts.state.value.syncEnabled && model().accounts.state.value.syncStatus == "paused" }
        tap("云端副本")
        waitFor { model().accounts.state.value.cloudLoaded && !model().accounts.state.value.busy && model().accounts.state.value.cloud.size == 2 }
        val index = model().accounts.state.value.cloud.indexOfFirst { it.original == "restored-credential" }
        assertTrue(index >= 0)
        val edits = rule.onAllNodes(hasText("编辑") and hasClickAction())
        edits.assertCountEquals(2)
        edits[index].performScrollTo().assertIsDisplayed().performClick()
        field("显示名称", "recovered-cloud-edit"); tap("保存更改")
        waitFor { !model().accounts.state.value.busy && model().accounts.state.value.cloud.any { it.account == "recovered-cloud-edit" } }
        assertEquals("recovered-alias", model().state.value.tokens.single { it.originalAccount == "restored-credential" }.account)
        val actionFile = selected.resolve("cloud-actions/${scope.accountId}_${scope.vaultId}/action.bin")
        assertTrue(actionFile.isFile)
        CloudMutationStore(selected.resolve("cloud-actions").toPath(), key, scope).use { assertNull(it.pending()) }
        assertEquals(oldFiles, oldSnapshot(context.noBackupFilesDir))
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithContentDescription("账号同步").performScrollTo().performClick()
        current(); home()
        rule.awaitHomeToken("recovered-cloud-edit"); rule.awaitHomeToken("unavailable-original")
        verifyRemote(mapOf("unavailable-original" to "unavailable-original", "restored-credential" to "recovered-cloud-edit"))
        assertEquals(oldFiles, oldSnapshot(context.noBackupFilesDir))
        context.testEvidenceDirectory().resolve("recovery-account.json").writeText(JSONObject()
            .put("passed", true).put("oldFiles", JSONObject(oldFiles)).put("pid", android.os.Process.myPid())
            .put("selected", selected.name).put("accountId", scope.accountId)
            .put("newAccountCiphertextVerified", true).put("automaticMergeVerified", true)
            .put("cloudActionsInNewRoot", true).put("oldFilesUnchanged", true).toString())
    }

    fun afterRestart() {
        current()
        rule.awaitHomeToken("recovered-cloud-edit"); rule.awaitHomeToken("unavailable-original")
        rule.onNodeWithContentDescription("添加令牌").performClick(); tap("手动输入")
        field("服务名称", "GitHub"); field("账号名称", "after-recovery-restart")
        field("密钥", "MFRGGZDFMZTWQ2LK"); tap("保存令牌")
        rule.awaitHomeToken("after-recovery-restart"); current()
        verifyRemote(mapOf("unavailable-original" to "unavailable-original", "restored-credential" to "recovered-cloud-edit",
            "after-recovery-restart" to "after-recovery-restart"))
    }

    private fun verifyRemote(expected: Map<String, String>) {
        val password = fixture.getString("password").toCharArray()
        try { AccountClient(AccountEndpoint.loopbackForTests("http://127.0.0.1:${fixture.getInt("port")}")).use { peer ->
            val email = fixture.getString("email")
            val parameters = peer.parameters(ParametersRequest(email)).execute()
            AccountKeys.derivePassword(parameters.scope, parameters.password, password).use { derived ->
                val session = derived.authenticationMaterial().use { it.useBytes { material ->
                    peer.passwordLogin(PasswordLogin(email, WireBytes.encode(material)), parameters.scope).execute()
                } }
                try { derived.unlock(peer.keys(session.accessToken, parameters.scope).execute().bundle).use { root ->
                    SyncEncryption.open(peer.syncSnapshot(session.accessToken, parameters.scope).execute(), root).use { remote ->
                        assertEquals(expected, remote.vault.entries.associate { it.accountLabel to it.displayAccount })
                    }
                } } finally { peer.logout(session.accessToken).execute() }
            }
        } } finally { password.fill('\u0000') }
    }

    companion object {
        fun oldSnapshot(root: File): Map<String, String> = listOf("vault-state", "account.bin", "key-envelope.json", "cloud-actions", "retained-selection.bin")
            .flatMap { name -> root.resolve(name).walkTopDown().filter { it.isFile }.toList() }
            .associate { file -> file.relativeTo(root).invariantSeparatorsPath to MessageDigest.getInstance("SHA-256")
                .digest(file.readBytes()).joinToString("") { "%02x".format(it) } }.toSortedMap()
    }
}
