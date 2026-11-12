package com.xallor.app

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import com.xallor.app.backup.BackupDocuments
import com.xallor.app.backup.RestoreRow
import com.xallor.backup.BackupService
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xallor.app.security.DeviceVaultKey
import com.xallor.app.security.DeviceKeyUnavailableException
import com.xallor.app.security.DeviceScreenLockRequiredException
import com.xallor.app.account.AccountController
import com.xallor.app.account.AccountUiState
import com.xallor.app.account.AccountConnection
import com.xallor.app.account.CloudRecoveryController
import com.xallor.app.account.RecoveryStep
import com.xallor.client.CloudRecoveryClient
import com.xallor.app.profile.ProfileFactory
import com.xallor.importer.DuplicateDetector
import com.xallor.importer.OtpUri
import com.xallor.importer.ManualToken
import com.xallor.importer.ImportException
import com.xallor.importer.ImportError
import com.xallor.importer.PendingImport
import com.xallor.importer.ImportRow
import com.xallor.importer.MigrationSkip
import com.xallor.model.*
import com.xallor.vault.*
import com.xallor.sync.LocalVaultRepository
import com.xallor.sync.VaultLocations
import com.xallor.sync.VaultReplacement
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class TokenRow(val id: String, val issuer: String, val account: String, val code: String, val remaining: Int, val period: Int, val groupId: String?, val originalAccount: String = account, val automaticAccount: String? = null, val iconId: String? = null)
data class VaultUiState(
    val locked: Boolean = false, val busy: Boolean = false, val appLock: Boolean = true,
    val tokens: List<TokenRow> = emptyList(), val groups: List<TokenGroup> = emptyList(),
    val error: String? = null, val revision: Long = 0,
    val restoreFileSelected: Boolean = false, val restoreRows: List<RestoreRow>? = null,
    val documentAction: String? = null, val notice: String? = null,
    val importGeneration: Long = 0, val importGoogle: Boolean = false,
    val importReceived: Int = 0, val importExpected: Int = 0,
    val importRows: List<ImportRow>? = null, val importSkipped: Int = 0,
    val importSkipReasons: Map<MigrationSkip, Int> = emptyMap(),
    val undoOperation: String? = null, val undoRemainingMillis: Long = 0,
    val recoveryAvailable: Boolean = false, val recoveringKey: Boolean = false,
    val recoveryNeedsScreenLock: Boolean = false,
    val recoveringCloud: Boolean = false,
)

class VaultViewModel(app: Application) : AndroidViewModel(app) {
    private val locations = VaultLocations(app.noBackupFilesDir.toPath())
    private val initialSelection = runCatching { locations.current() }
    private val damagedSelection = if (initialSelection.isFailure) runCatching { locations.captureDamagedSelection() }.getOrNull() else null
    private val selectionFailureMessage = if (damagedSelection != null)
        "保险库位置记录无效，原有文件已保留。恢复时需要系统验证"
        else "保险库位置记录无法安全读取，原有文件已保留"
    private val vaultDirectory = initialSelection.getOrNull()?.directory?.toFile() ?: app.noBackupFilesDir
    val accounts = AccountController(app,viewModelScope,vaultDirectory)
    val cloudRecovery = CloudRecoveryController(viewModelScope) { CloudRecoveryClient(AccountConnection.endpoint(app)) }
    val keyProtection = DeviceVaultKey(app,vaultDirectory)
    private var recoveryProtection: DeviceVaultKey? = null
    private var recoveryJob: Job? = null
    @Volatile private var replacement: VaultReplacement? = null
    @Volatile var recoveryCommitted = false
        private set
    val authenticating get() = keyProtection.authenticating || recoveryProtection?.authenticating == true
    val hasStoredVault get() = initialSelection.isFailure || keyProtection.exists || keyProtection.hasVaultData
    fun cancelAuthentication() { keyProtection.cancel(); recoveryProtection?.cancel() }
    private val mutable = MutableStateFlow(VaultUiState())
    val state = mutable.asStateFlow()
    private var store: LocalVaultRepository? = null
    private var document: VaultDocument? = null
    private val tokenRows = TokenRowProjection()
    private val loadMutex = Mutex()
    private var documentRevision = -1L
    private var pendingSyncRefresh = false
    private var pendingProfileSync = false
    private val profileHooks = ProfileFactory.create(viewModelScope, vaultDirectory.toPath(), {
        document?.takeUnless { mutable.value.locked }?.let { documentRevision to it }
    }, { pendingSyncRefresh=true; pendingProfileSync=true })
    private var generation = 0L
    private var expiredCleanupOperation: String? = null
    private val bootId = runCatching { "boot-${Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT)}" }
        .getOrElse { "process-${java.util.UUID.randomUUID()}" }
    private fun vaultTime() = VaultTime(System.currentTimeMillis().coerceAtLeast(0), SystemClock.elapsedRealtime(), bootId)
    private val documents = BackupDocuments(app.contentResolver)
    private var exportBytes: ByteArray? = null
    private var restoreBytes: ByteArray? = null
    private var incomingRestore: VaultDocument? = null
    private var restoreDecryptJob: Job? = null
    private var documentGeneration = 0L
    private var pendingImport: PendingImport? = null
    private val preferences = app.getSharedPreferences("preferences", 0)

    init {
        accounts.policyObserver = { updateProfilePolicy(it) }
        // A stale legacy wrapper cannot establish the policy of an unknown selected vault.
        val enabled = if (initialSelection.isFailure) true else runCatching {
            if (keyProtection.exists) keyProtection.requiresAuthentication else preferences.getBoolean("app_lock", true)
        }.getOrDefault(true)
        mutable.value = VaultUiState(locked = hasStoredVault, appLock = enabled,
            recoveryAvailable = damagedSelection != null,
            error = if (initialSelection.isFailure) selectionFailureMessage else null)
        viewModelScope.launch {
            while (isActive) {
                if (pendingSyncRefresh && !mutable.value.locked && !mutable.value.busy) {
                    val notify=pendingProfileSync
                    pendingSyncRefresh=false;pendingProfileSync=false;load(generation,notifySync=notify)
                }
                if (!mutable.value.locked && document != null) { publish(); expireUndoIfNeeded() }
                delay(1000)
            }
        }
    }

    fun unlock(activity: Activity, ready: () -> Unit = {}) {
        if (initialSelection.isFailure) { error(selectionFailureMessage); return }
        if (recoveryCommitted) { error("保险库位置已变更，请重新打开应用"); return }
        if (mutable.value.recoveringKey) return
        if (store != null && !mutable.value.locked) { updateProfilePolicy();profileHooks.refresh();ready(); return }
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, error = null) }
        val turn = generation
        keyProtection.open(activity, mutable.value.appLock) { result ->
            result.fold(onSuccess = { key ->
                if (turn != generation) { key.fill(0); return@fold }
                store = LocalVaultRepository(vaultDirectory.toPath(), key)
                profileHooks.attach(key)
                accounts.attach(key)
                key.fill(0)
                load(turn, ready)
            }, onFailure = { failure ->
                if (turn == generation) mutable.update { it.copy(busy = false, error = failure.message ?: "无法解锁",
                    recoveryAvailable = it.recoveryAvailable || failure is DeviceKeyUnavailableException) }
            })
        }
    }

    fun setLock(activity: Activity, enabled: Boolean) {
        if (mutable.value.busy || initialSelection.isFailure || recoveryCommitted) return
        mutable.update { it.copy(busy = true, error = null) }
        val turn = generation
        keyProtection.changeProtection(activity, enabled) { result ->
            result.fold(onSuccess = { key ->
                if (turn != generation) { key.fill(0); return@fold }
                store?.close()
                store = LocalVaultRepository(vaultDirectory.toPath(), key)
                profileHooks.attach(key)
                accounts.attach(key)
                key.fill(0)
                preferences.edit().putBoolean("app_lock", enabled).apply()
                mutable.update { it.copy(appLock = enabled) }
                // A previous read/render must not close or publish over the
                // replacement repository after protection has changed.
                generation++
                tokenRows.clear()
                load(generation)
            }, onFailure = { failure -> if (turn == generation) mutable.update { it.copy(busy = false, error = failure.message ?: "设置失败") } })
        }
    }

    private fun load(turn: Long, ready: () -> Unit = {}, notifySync: Boolean = true) {
        val db = store ?: return
        viewModelScope.launch {
          loadMutex.withLock {
            if (turn != generation || store !== db) return@withLock
            var decoded: VaultDocument? = null
            var revision = -1L
            try {
                withContext(Dispatchers.IO) {
                    db.initialize()
                    val snapshot = db.readLocalWithRevision(); revision=snapshot.first; decoded=snapshot.second
                }
                if (turn != generation) return@withLock
                if (revision >= documentRevision) {
                    tokenRows.clear()
                    document?.close(); document = checkNotNull(decoded); decoded = null; documentRevision=revision
                }
                expiredCleanupOperation = null
                mutable.update { it.copy(locked = false, error = null, recoveryAvailable = false) }
                if (!publish() || turn != generation) return@withLock
                mutable.update { it.copy(busy = false, revision = it.revision + 1) }
                updateProfilePolicy(); profileHooks.refresh(); ready(); expireUndoIfNeeded()
                accounts.vaultReady(::vaultTime, {
                    if (!mutable.value.locked) {
                        if (mutable.value.busy) pendingSyncRefresh=true else load(generation,notifySync=false)
                    }
                }, wake=notifySync)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (turn == generation) {
                    store?.close(); store = null
                    profileHooks.detach()
                    accounts.close()
                    tokenRows.clear()
                    document?.close(); document = null; documentRevision = -1L
                    mutable.update { it.copy(locked = true, busy = false, tokens = emptyList(), groups = emptyList(),
                        undoOperation = null, undoRemainingMillis = 0, recoveryAvailable = true, error = "保险库无法读取，原有文件已保留") }
                }
            } finally { decoded?.close() }
          }
        }
    }

    private suspend fun publish(): Boolean {
        val doc = document ?: return false
        val rows = tokenRows.render(doc) ?: return false
        if (document !== doc || mutable.value.locked) return false
        val undo = doc.pendingUndo
        val remaining = undo?.remainingMillis(vaultTime()) ?: 0
        mutable.update { it.copy(tokens = rows, groups = doc.groups,
            undoOperation = undo?.operationId?.takeIf { remaining > 0 }, undoRemainingMillis = remaining) }
        return true
    }
    private fun updateProfilePolicy(value: AccountUiState = accounts.state.value) {
        val identity=value.info?.scope?.let { "${it.accountId}:${it.vaultId}" }
        profileHooks.policy(identity,!mutable.value.locked && document!=null && value.unlocked,
            value.ready && !value.busy && value.syncEnabled)
    }
    fun displayAccount(id: String): String? = document?.let { doc -> doc.entries.find {it.id==id}?.let {ProfileMetadata.display(doc,it)} }

    fun add(uri: String, done: () -> Unit) {
        val entry = try { OtpUri.parse(uri) } catch (_: Exception) { error("请检查服务、账号和密钥参数"); return }
        addEntry(entry,done)
    }

    fun addManual(issuer: String,account: String,secret: String,algorithm: OtpAlgorithm,digits: Int,period: String,iconId: String? = null,done: ()->Unit) {
        val entry=try {ManualToken.create(issuer,account,secret,algorithm,digits,period).use { parsed ->
            parsed.secret.useBytes { bytes -> TokenEntry(parsed.issuer,parsed.accountLabel,SecretBytes(bytes),parsed.parameters,parsed.id,iconId=iconId) }
        }}
        catch (failure: ImportException) {
            error(when(failure.error) {
                ImportError.INVALID_LABEL -> "请检查服务和账号名称：不超过 256 个字符，且不能含冒号或控制字符"
                ImportError.INVALID_PARAMETERS -> "请选择有效算法、6 或 8 位，以及 1–86400 秒的周期"
                else -> "密钥应为有效的 Base32 文本"
            });return
        }
        addEntry(entry,done)
    }

    private fun addEntry(entry: TokenEntry,done: ()->Unit) {
        mutate(done, cleanup = entry::close) { doc ->
            require(doc.entries.none { DuplicateDetector.sameCredential(it, entry) }) { "该令牌已存在" }
            doc.copyOwned(entries = doc.entries + entry)
        }
    }

    fun edit(id: String, issuer: String, alias: String, groupId: String?, done: () -> Unit) =
        editEntry(id,issuer,alias,groupId,{ current -> current },done)

    fun edit(id: String, issuer: String, alias: String, groupId: String?, iconId: String?, done: () -> Unit) =
        editEntry(id,issuer,alias,groupId,{ iconId },done)

    private fun editEntry(id: String, issuer: String, alias: String, groupId: String?, chooseIcon: (String?) -> String?, done: () -> Unit) {
        profileHooks.invalidate(id)
        mutate(done) { doc ->
            val old = requireNotNull(doc.entries.find { it.id == id })
            val replacement = old.secret.useBytes { bytes ->
                val secret = SecretBytes(bytes)
                try { TokenEntry(issuer, old.accountLabel, secret, old.parameters, old.id, alias, groupId, chooseIcon(old.iconId)) }
                catch (error: Exception) { secret.close(); throw error }
            }
            replacement.use { doc.copyOwned(entries = doc.entries.map { if (it.id == id) replacement else it }) }
        }
    }

    fun delete(id: String, done: () -> Unit) {
        profileHooks.invalidate(id)
        mutate(done) { doc -> DeletionHistory.delete(doc, id, vaultTime()) }
    }

    fun undo(operationId: String, done: () -> Unit) {
        mutate(done) { doc -> DeletionHistory.undo(doc, operationId, vaultTime()) }
    }

    private fun expireUndoIfNeeded() {
        val pending = document?.pendingUndo ?: return
        if (mutable.value.busy || pending.operationId == expiredCleanupOperation || pending.remainingMillis(vaultTime()) > 0) return
        pending.token.close()
        expiredCleanupOperation = pending.operationId
        mutate { DeletionHistory.expire(it, vaultTime()) }
    }

    fun saveGroup(id: String?, name: String, done: () -> Unit) = mutate(done) { GroupOperations.save(it, id, name) }
    fun deleteGroup(id: String, done: () -> Unit) = mutate(done) { GroupOperations.delete(it, id) }

    fun token(id: String): TokenEntry? = document?.entries?.find { it.id == id }

    @androidx.annotation.MainThread
    fun codeForCopy(id: String): String? = currentTokenCode(
        document, id, store != null && !mutable.value.locked && !mutable.value.busy,
        System.currentTimeMillis(),
    )

    fun beginImport(google: Boolean) {
        cancelImport()
        if (mutable.value.locked || mutable.value.busy) return
        pendingImport = PendingImport(google)
        mutable.update { it.copy(importGoogle = google) }
    }

    fun acceptScan(text: String, turn: Long) {
        if (turn != mutable.value.importGeneration || mutable.value.locked || mutable.value.busy) return
        val session = pendingImport ?: return
        try {
            session.accept(text)
            mutable.update { it.copy(importReceived = session.received, importExpected = session.expected,
                importRows = if (session.complete) session.rows(document?.entries.orEmpty()) else null,
                importSkipped = session.skipped.values.sum(), importSkipReasons = session.skipped) }
        } catch (_: Exception) { error(if (session.google) "二维码无效、批次不一致或超出限额，请扫描同一批导出二维码" else "这不是支持的验证器二维码，请检查网站提供的绑定码") }
    }

    fun confirmImport(selected: Set<String>, done: () -> Unit) {
        val session = pendingImport ?: return
        if (!session.complete || mutable.value.locked || mutable.value.busy) return
        val allowed = mutable.value.importRows.orEmpty().filterNot { it.duplicate }.map { it.id }.toSet()
        if (selected.isEmpty() || !allowed.containsAll(selected)) { error("请选择可导入的令牌"); return }
        val snapshot = VaultDocument(session.copyTokens()).use(VaultCodec::encode)
        val notifyProfile=if(session.google) null else profileHooks.prepareCommit()
        val prefix=session.standardIssuerPrefix
        var addedIds=listOf<String>()
        var count = 0
        mutate(done = { cancelImport(); mutable.update { it.copy(notice = "已导入 $count 个令牌") }
            addedIds.forEach { notifyProfile?.invoke(it,prefix,System.currentTimeMillis().coerceAtLeast(0)) };done()
        }, cleanup = { snapshot.fill(0) }) { current ->
            VaultCodec.decode(snapshot).use { incoming ->
                val preview = BackupService.preview(current, incoming, selected)
                count = preview.added
                val oldIds=current.entries.map {it.id}.toSet()
                addedIds=preview.document.entries.filterNot {it.id in oldIds}.map {it.id}
                preview.document
            }
        }
    }

    fun cancelImport() {
        pendingImport?.close(); pendingImport = null
        mutable.update { it.copy(importGeneration = it.importGeneration + 1, importRows = null, importReceived = 0, importExpected = 0, importSkipped = 0, importSkipReasons = emptyMap()) }
    }
    fun uri(id: String): String? = token(id)?.let(OtpUri::export)
    fun error(message: String?) { mutable.update { it.copy(error = message) } }

    fun clearNotice() { mutable.update { it.copy(notice = null) } }
    fun consumeDocumentAction() { mutable.update { it.copy(documentAction = null) } }

    fun prepareBackup(activity: Activity, password: CharArray, ready: () -> Unit) {
        if (mutable.value.busy || mutable.value.locked) { password.fill('\u0000'); return }
        if (!mutable.value.appLock) { encryptBackup(password, ready); return }
        val turn = generation
        mutable.update { it.copy(busy = true, error = null) }
        keyProtection.verifyExport(activity) { verification ->
            if (turn != generation) { password.fill('\u0000'); return@verifyExport }
            mutable.update { it.copy(busy = false) }
            verification.fold(onSuccess = { encryptBackup(password, ready) }, onFailure = {
                password.fill('\u0000'); error("导出验证已取消，未创建备份")
            })
        }
    }

    private fun encryptBackup(password: CharArray, ready: () -> Unit) {
        val db = store
        if (db == null || mutable.value.busy || mutable.value.locked) { password.fill('\u0000'); return }
        if (password.size !in 12..1024) { password.fill('\u0000'); error("备份密码需为 12–1024 个字符"); return }
        val turn = generation
        mutable.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                val encrypted = withContext(Dispatchers.Default) {
                    try { db.readLocal().use { BackupService.export(it, password) } }
                    finally { password.fill('\u0000') }
                }
                if (turn != generation) { encrypted.fill(0); return@launch }
                exportBytes?.fill(0); exportBytes = encrypted
                mutable.update { it.copy(busy = false) }; ready()
            } catch (_: Exception) {
                if (turn == generation) mutable.update { it.copy(busy = false, error = "无法创建备份，原有数据保持不变") }
            } finally { password.fill('\u0000') }
        }
    }

    fun finishBackup(uri: Uri?) {
        val encrypted = exportBytes.also { exportBytes = null } ?: run {
            if (uri != null) error("备份任务已中断，请重新导出")
            return
        }
        if (uri == null) { encrypted.fill(0); return }
        viewModelScope.launch {
            try { documents.write(uri, encrypted); mutable.update { it.copy(notice = "备份已保存") } }
            catch (_: Exception) { error("备份未能完整保存，请重新导出") }
            finally { encrypted.fill(0) }
        }
    }

    fun selectRestore(uri: Uri?) {
        if (uri == null) return
        cancelRestore()
        val turn = documentGeneration
        viewModelScope.launch {
            try {
                val bytes = documents.read(uri)
                if (turn != documentGeneration) { bytes.fill(0); return@launch }
                restoreBytes = bytes
                mutable.update { it.copy(restoreFileSelected = true, documentAction = "restore") }
            } catch (_: Exception) { if (turn == documentGeneration) error("无法读取备份文件，文件可能过大或不可访问") }
        }
    }

    fun decryptRestore(password: CharArray) {
        if (mutable.value.busy || (mutable.value.locked && !mutable.value.recoveringKey)) { password.fill('\u0000'); return }
        val encrypted = restoreBytes?.copyOf() ?: run { password.fill('\u0000'); return }
        val turn = generation
        val operation = documentGeneration
        mutable.update { it.copy(busy = true, error = null) }
        restoreDecryptJob = viewModelScope.launch {
            var decoded: VaultDocument? = null
            try {
                // Capture ownership inside the worker so cancellation at the dispatcher boundary still closes it.
                withContext(Dispatchers.Default) { decoded = BackupService.decrypt(encrypted, password) }
                if (turn != generation || operation != documentGeneration) return@launch
                val current = document
                if (current == null && !mutable.value.recoveringKey) return@launch
                val restored = checkNotNull(decoded)
                val rows = restored.entries.map { item -> RestoreRow(item.id, item.issuer, ProfileMetadata.display(restored,item),
                    current?.entries?.any { DuplicateDetector.sameCredential(it, item) } == true) }
                incomingRestore?.close(); incomingRestore = decoded; decoded = null
                mutable.update { it.copy(busy = false, restoreRows = rows) }
            } catch (_: Exception) {
                if (turn == generation && operation == documentGeneration)
                    mutable.update { it.copy(busy = false, error = "密码错误或备份文件无效，现有令牌未改变") }
            } finally { decoded?.close(); encrypted.fill(0); password.fill('\u0000') }
        }
    }

    fun confirmRestore(selected: Set<String>, done: () -> Unit) {
        val incoming = incomingRestore ?: return
        val snapshot = VaultCodec.encode(incoming)
        var added = 0
        mutate(done = { cancelRestore(); mutable.update { it.copy(notice = "已恢复 $added 个令牌") }; done() }, cleanup = { snapshot.fill(0) }) { current ->
            VaultCodec.decode(snapshot).use { source ->
                val preview = BackupService.preview(current, source, selected)
                added = preview.added
                preview.document // The transaction owns and closes this independent merged document.
            }
        }
    }

    fun beginKeyRecovery() = beginRecovery(false)
    fun beginCloudRecovery() = beginRecovery(true)
    private fun beginRecovery(cloud: Boolean) {
        if (!mutable.value.locked || !mutable.value.recoveryAvailable || mutable.value.busy ||
            initialSelection.isFailure && damagedSelection == null) return
        generation++
        cancelAuthentication(); cancelRestore()
        accounts.close(); profileHooks.detach(); store?.close(); store = null
        tokenRows.clear(); document?.close(); document = null; documentRevision = -1
        mutable.update { it.copy(recoveringKey = true, recoveringCloud = cloud, error = null, tokens = emptyList(), groups = emptyList()) }
        refreshRecoveryProtection()
    }

    /** Recheck actual OS state after returning from Settings; never downgrade the saved policy. */
    fun refreshRecoveryProtection() {
        if (!mutable.value.recoveringKey) return
        val required = mutable.value.appLock && !keyProtection.deviceSecure
        mutable.update { it.copy(recoveryNeedsScreenLock = required) }
    }

    fun leaveKeyRecovery() {
        cancelRestore()
        mutable.update { it.copy(recoveringKey = false, recoveringCloud = false, recoveryNeedsScreenLock = false, busy = false) }
    }

    private fun cancelRecoveryWork() {
        cloudRecovery.close()
        recoveryJob?.cancel(); recoveryJob = null
        replacement?.let { it.close(); if (it.committed) recoveryCommitted = true }
        recoveryProtection?.cancel()
    }

    private suspend fun deviceKeyResult(activity: Activity, protection: DeviceVaultKey,
        request: ((Result<ByteArray>) -> Unit) -> Unit): ByteArray = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { activity.runOnUiThread { protection.cancel() } }
        request { result ->
            result.fold(onSuccess = { bytes ->
                if (!continuation.isActive) bytes.fill(0)
                else continuation.resume(bytes, onCancellation = { _, value, _ -> value.fill(0) })
            }, onFailure = { if (continuation.isActive) continuation.resumeWith(Result.failure(it)) })
        }
    }

    fun recoverDeviceKey(activity: Activity, selected: Set<String>, done: () -> Unit) {
        if (!mutable.value.recoveringKey || mutable.value.recoveringCloud || mutable.value.busy || selected.isEmpty() || recoveryCommitted) return
        // Check before copying plaintext or allocating a generation, including stale UI callbacks.
        refreshRecoveryProtection()
        if (mutable.value.recoveryNeedsScreenLock) return
        val incoming = incomingRestore ?: return
        val recovered = try { VaultDocument().use { empty -> BackupService.preview(empty, incoming, selected).document } }
            catch (_: Exception) { error("请选择有效的恢复条目"); return }
        replaceVault(activity, recovered::close, { key, receive ->
            withContext(Dispatchers.IO) { receive(VaultReplacement.prepare(locations, recovered, key, initialSelection.getOrNull(), damagedSelection)) }
        }, done)
    }

    fun recoverCloudKey(activity: Activity, done: () -> Unit) {
        if (!mutable.value.recoveringCloud || !mutable.value.recoveringKey || mutable.value.busy || recoveryCommitted ||
            cloudRecovery.state.value.busy || cloudRecovery.state.value.step != RecoveryStep.PREVIEW) return
        refreshRecoveryProtection()
        if (mutable.value.recoveryNeedsScreenLock) return
        replaceVault(activity, {}, { key, receive -> cloudRecovery.prepare(locations, key, initialSelection.getOrNull(), damagedSelection, receive) }, done)
    }

    /** Both independent backup and cloud recovery use the same real device-wrapper and activation gates. */
    private fun replaceVault(activity: Activity, cleanup: () -> Unit,
        prepare: suspend (ByteArray, (VaultReplacement) -> Unit) -> Unit, done: () -> Unit) {
        val turn = generation; val operation = documentGeneration
        val cloud = mutable.value.recoveringCloud
        mutable.update { it.copy(busy = true, error = null) }
        recoveryJob = viewModelScope.launch {
            val key = com.xallor.crypto.Envelope.randomKey()
            var staged: VaultReplacement? = null
            var protection: DeviceVaultKey? = null
            try {
                // Assign ownership in the worker: dispatcher cancellation must still close it.
                prepare(key) { candidate -> staged = candidate; replacement = candidate }
                ensureActive()
                val candidate = checkNotNull(staged)
                val wrapper = DeviceVaultKey(getApplication(), candidate.directory.toFile())
                protection = wrapper; recoveryProtection = wrapper
                // Auth-per-use Keystore requires separate operations for creating and
                // verifying the new wrapper. Neither modifies the old alias/envelope.
                deviceKeyResult(activity, wrapper) { wrapper.protectReplacement(activity, key, mutable.value.appLock, it) }
                    .also { it.fill(0) }
                val opened = deviceKeyResult(activity, wrapper) { wrapper.open(activity, mutable.value.appLock, it) }
                try { check(java.security.MessageDigest.isEqual(key, opened)) } finally { opened.fill(0) }
                ensureActive()
                check(turn == generation && operation == documentGeneration)
                withContext(Dispatchers.IO) {
                    try { candidate.commit(key, { wrapper.verifyUnchangedEnvelope() }) }
                    finally { if (candidate.committed) recoveryCommitted = true }
                }
                if (turn == generation) done()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (turn == generation && operation == documentGeneration) {
                    if (recoveryCommitted) done()
                    else if (failure is DeviceScreenLockRequiredException) refreshRecoveryProtection()
                    else if (cloud) cloudRecovery.submissionFailed(failure)
                    else error("恢复未完成，原有数据已保留。请重试")
                }
            } finally {
                staged?.close(); protection?.cancel(); key.fill(0); cleanup()
                if (replacement === staged) replacement = null
                if (recoveryProtection === protection) recoveryProtection = null
                if (turn == generation && operation == documentGeneration) {
                    mutable.update { it.copy(busy = false) }
                    if (cloud) cloudRecovery.submissionFinished()
                }
            }
        }
    }

    fun cancelRestore() {
        cancelRecoveryWork()
        documentGeneration++
        val wasDecrypting = restoreDecryptJob?.isActive == true
        restoreDecryptJob?.cancel(); restoreDecryptJob = null
        restoreBytes?.fill(0); restoreBytes = null
        incomingRestore?.close(); incomingRestore = null
        mutable.update { it.copy(restoreFileSelected = false, restoreRows = null, documentAction = null, busy = if (wasDecrypting) false else it.busy) }
    }

    private fun mutate(done: () -> Unit = {}, cleanup: () -> Unit = {}, failure: () -> Unit = {}, change: (VaultDocument) -> VaultDocument) {
        val db = store
        if (db == null || mutable.value.busy || mutable.value.locked) { cleanup(); failure(); return }
        val turn = generation
        mutable.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { db.updateLocal { old ->
                    DeletionHistory.expire(old, vaultTime()).use { current -> change(current) }
                } }
                if (turn == generation) load(turn, done) else failure()
            } catch (e: Exception) {
                failure()
                if (turn == generation) mutable.update { it.copy(busy = false, error = if (e is GroupOperationException) groupErrorMessage(e.reason) else when (e.message) {
                    "该令牌已存在" -> "该令牌已存在"; "分组已存在" -> "分组已存在"; else -> "保存失败，请检查输入；原有数据保持不变"
                }) }
            } finally { cleanup() }
        }
    }

    fun lock() {
        if (!mutable.value.appLock && !mutable.value.recoveringKey) return
        cancelRecoveryWork()
        accounts.close()
        profileHooks.detach()
        cancelImport()
        generation++
        restoreDecryptJob?.cancel(); restoreDecryptJob = null
        store?.close(); store = null
        tokenRows.clear()
        document?.close(); document = null; documentRevision=-1L; pendingSyncRefresh=false; pendingProfileSync=false
        incomingRestore?.close(); incomingRestore = null
        mutable.update { it.copy(locked = hasStoredVault, busy = false, tokens = emptyList(), groups = emptyList(), error = null, restoreRows = null,
            undoOperation = null, undoRemainingMillis = 0) }
    }

    override fun onCleared() {
        cancelRecoveryWork()
        accounts.close()
        profileHooks.close()
        pendingImport?.close()
        tokenRows.clear()
        keyProtection.cancel(); store?.close(); document?.close()
        exportBytes?.fill(0); restoreBytes?.fill(0); incomingRestore?.close()
    }
}
