package com.xallor.app.account

import android.content.Context
import com.xallor.account.*
import com.xallor.client.*
import com.xallor.model.SecretBytes
import com.xallor.protocol.*
import com.xallor.vault.EncryptedFileStore
import com.xallor.vault.VaultTime
import com.xallor.vault.ProfileMetadata
import com.xallor.sync.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.Closeable

data class AccountUiState(val busy: Boolean = false, val info: AccountInfo? = null, val unlocked: Boolean = false,
    val syncEnabled: Boolean = true, val route: String = "login", val error: String? = null,
    val codeSent: Boolean = false, val recoveryAvailable: Boolean = false, val ready: Boolean = false,
    val syncStatus: String = "local", val syncError: String? = null, val review: ReviewUi? = null,
    val cloud: List<CloudRow> = emptyList(), val cloudLoaded: Boolean = false,
    val cloudPending: PendingCloudUi? = null, val resetPreview: SyncHead? = null)
data class PendingCloudUi(val id: String,val clearing: Boolean)
data class CloudRow(val id: String,val issuer: String,val account: String,val original: String,val group: String,val groupId: String?,val icon: String?)
private data class Challenge(val email: String,val purpose: EmailPurpose,val reply: ChallengeReply)

/** Main-thread coordinator; each worker owns independent key handles and one cancellable call. */
class AccountController(private val context: Context, private val scope: CoroutineScope,
    private val vaultDirectory: java.io.File = context.noBackupFilesDir,
    private val accountStoreFactory: (java.nio.file.Path, ByteArray) -> EncryptedFileStore = { path, key ->
        EncryptedFileStore(path, key, "xallor:account-local:v1")
    }) : Closeable {
    private val mutable = MutableStateFlow(AccountUiState())
    val state = mutable.asStateFlow()
    /** Synchronous policy invalidation; optional observers must not delay account operations. */
    var policyObserver: (AccountUiState) -> Unit = {}
    private fun publishPolicy(value: AccountUiState = state.value) { runCatching { policyObserver(value) } }
    private var deviceKey: SecretBytes? = null
    private var store: EncryptedFileStore? = null
    private var record: AccountLocalState? = null
    private var job: Job? = null
    @Volatile private var generation = 0L
    private val networkGuard = Any()
    private var currentCall: AccountCall<*>? = null
    @Volatile private var challenge: Challenge? = null
    private val operations = Mutex()
    private var syncJob: Job? = null
    @Volatile private var syncGeneration = 0L
    private var syncRunning = false
    private var syncWake = false
    private var syncCall: AccountCall<*>? = null
    private var currentJournal: SyncJournalStore? = null
    private var journalIsBackground = false
    @Volatile private var vaultAvailable = false
    private val syncHold = SyncHold()
    private var syncClock: (() -> VaultTime)? = null
    private var vaultChanged: (() -> Unit)? = null
    private var retryDelay = 5000L

    /** Called only after the local migration/read succeeds. No network runs before this gate. */
    fun vaultReady(clock: () -> VaultTime, changed: () -> Unit, wake: Boolean = true) {
        vaultAvailable = true; syncClock = clock; vaultChanged = changed
        if (wake) requestSync()
    }
    private fun stopSync() {
        val refresh = syncRunning
        syncGeneration++; syncJob?.cancel(); syncJob = null; syncRunning = false; syncWake = false
        synchronized(networkGuard) {
            syncCall?.close(); syncCall = null
            if (journalIsBackground) { currentJournal?.close(); currentJournal = null; journalIsBackground = false }
        }
        if (refresh) vaultChanged?.invoke()
    }
    private fun requestSync(waitMillis: Long = 0) {
        val value = state.value
        if (!vaultAvailable || syncHold.held || !value.ready || value.busy || value.route in setOf("conflicts", "cloud", "syncReset")) return
        if (syncJob?.isActive == true) {
            if (syncRunning) { if (waitMillis == 0L) syncWake = true; return }
            if (waitMillis != 0L) return
            stopSync()
        }
        // Also reconcile a logged-out/disabled binding locally, without network.
        val turn = generation; val syncTurn = syncGeneration
        val db = store ?: return
        val clock = syncClock ?: return
        syncJob = scope.launch {
            delay(waitMillis)
            syncRunning = true
            var outcome: SyncRunResult? = null
            var failure: Exception? = null
            var changed = false
            var pendingCloud: PendingCloudUi? = null
            val jobContext = currentCoroutineContext()
            try {
                withContext(Dispatchers.IO) { operations.withLock {
                    val worker = Worker(db, turn, read(db), background = true) {
                        jobContext.ensureActive()
                        if (syncTurn != syncGeneration) throw CancellationException("Sync task cancelled")
                    }
                    worker.use {
                        worker.active()
                        worker.withJournal { journal ->
                            val before = journal.status().localRevision
                            try {
                            worker.reconcileBinding(journal)
                            val session = worker.value.session
                            val root = worker.value.root
                            if (session == null || root == null) {
                                outcome = SyncRunResult.DISABLED
                            } else if (worker.withCloudActions(root.scope) { it.pending()?.let { action -> PendingCloudUi(action.id,action.clear!=null) } }.also { pendingCloud=it }!=null) {
                                outcome = SyncRunResult.NEEDS_RESOLUTION
                            } else if (!worker.value.syncEnabled) {
                                outcome = SyncRunResult.DISABLED
                            } else {
                                // Session refresh replaces/closes worker.value; the runner owns a separate root handle.
                                worker.value.copyOwned(recovery=null).use { material ->
                                val runnerRoot=checkNotNull(material.root)
                                val remote = AccountSyncRemote(worker.api, runnerRoot.scope, { worker.session().accessToken },
                                    object : AccountSyncRemote.Executor {
                                        override fun <T> execute(call: AccountCall<T>): T = worker.call(call)
                                    })
                                outcome = SyncRunner(journal, runnerRoot, remote, clock, worker::active).run()
                                }
                            }
                            } finally { changed = runCatching { journal.status().localRevision != before }.getOrDefault(false) }
                        }
                    }
                } }
            } catch (_: CancellationException) { }
            catch (error: Exception) { failure = error }
            finally {
                if (turn == generation && syncTurn == syncGeneration) {
                    syncJob = null; syncRunning = false
                    if (changed) vaultChanged?.invoke()
                    val status = when {
                        pendingCloud != null -> "cloudPending"
                        failure is AccountClientException && (failure as AccountClientException).code in setOf("invalid_credentials", "reauthentication_required", "sync_reauthentication_required") -> "reauth"
                        failure != null -> "error"
                        outcome == SyncRunResult.UP_TO_DATE -> "current"
                        outcome == SyncRunResult.NEEDS_RESOLUTION -> "conflict"
                        outcome == SyncRunResult.RESET_REQUIRED -> "reset"
                        outcome == SyncRunResult.DISABLED -> if (state.value.info == null) "local" else if (!state.value.unlocked) "locked" else "paused"
                        else -> "waiting"
                    }
                    mutable.update { it.copy(syncStatus = status, syncError = failure?.let { "同步未完成，本地数据已保留" },cloudPending=pendingCloud ?: if(failure!=null) it.cloudPending else null) }
                    if (failure == null) retryDelay = 5000 else retryDelay = (retryDelay * 2).coerceAtMost(300000)
                    val wake = syncWake; syncWake = false
                    if (outcome != SyncRunResult.DISABLED && status !in setOf("reset", "reauth", "cloudPending"))
                        requestSync(if (wake) 0 else if (failure != null) retryDelay else if (outcome in setOf(SyncRunResult.PROGRESS, SyncRunResult.RETRY, SyncRunResult.WAITING_UNDO)) 1000 else 30000)
                }
            }
        }
        if (waitMillis == 0L && value.info != null && value.unlocked && value.syncEnabled)
            mutable.update { it.copy(syncStatus = "syncing", syncError = null) }
    }

    fun attach(key: ByteArray) {
        close(); deviceKey = SecretBytes(key)
        store = newStore()
        reload()
    }
    private fun newStore() = checkNotNull(deviceKey).useBytes {
        accountStoreFactory(vaultDirectory.resolve("account.bin").toPath(),it)
    }
    private fun read(db: EncryptedFileStore): AccountLocalState {
        val bytes=db.read()
        return try { bytes?.let(AccountLocalCodec::decode) ?: AccountLocalState() } finally { bytes?.fill(0) }
    }
    private fun publish() {
        val value=record ?: return
        mutable.update {
            val changed=it.info?.scope!=value.session?.account?.scope
            it.copy(info=value.session?.account,unlocked=value.root!=null,syncEnabled=value.syncEnabled,
                recoveryAvailable=value.recovery!=null,ready=true,codeSent=challenge!=null,
                cloudPending=if(changed) null else it.cloudPending,resetPreview=if(changed) null else it.resetPreview)
        }
        publishPolicy(); requestSync()
    }
    private fun reload() {
        val db=store ?: return
        val turn=generation
        mutable.update { it.copy(busy=true,ready=false,error=null) }
        job=scope.launch {
            var loaded: AccountLocalState?=null
            try {
                withContext(Dispatchers.IO) { operations.withLock { loaded=read(db) } }
                if (turn!=generation) return@launch
                record?.close(); record=loaded; loaded=null
                mutable.update { it.copy(busy=false,route=if(record?.session==null) "login" else if(record?.root==null) "unlock" else "account") }
                publish()
            } catch (_: Exception) {
                if (turn==generation) mutable.update { it.copy(busy=false,ready=false,error="账号数据无法读取，原文件已保留") }
            } finally { loaded?.close() }
        }
    }
    fun navigate(route: String) { if (!state.value.busy) { challenge=null; mutable.update { it.copy(route=route,error=null,codeSent=false,review=null,cloud=if(route=="cloud") it.cloud else emptyList(),cloudLoaded=if(route=="cloud") it.cloudLoaded else false) }; if(route=="cloud") loadCloud() else requestSync() } }
    fun leaveScreen() { challenge=null; mutable.update { it.copy(codeSent=false,review=null,route=if(it.route in setOf("conflicts", "cloud", "syncReset")) "account" else it.route) }; requestSync() }
    fun cancel() {
        val available=vaultAvailable; val clock=syncClock; val changed=vaultChanged
        invalidate()
        vaultAvailable=available; syncClock=clock; vaultChanged=changed
        if (deviceKey!=null) { store=newStore(); reload() }
    }
    private fun invalidate() {
        publishPolicy(AccountUiState())
        stopSync(); vaultAvailable = false; syncClock = null; vaultChanged = null; syncHold.clear()
        generation++; job?.cancel(); job=null
        synchronized(networkGuard) { currentCall?.close(); currentCall=null; currentJournal?.close(); currentJournal=null; journalIsBackground=false }
        store?.close(); store=null; challenge=null
        record?.close(); record=null
        mutable.value=AccountUiState()
    }
    override fun close() { invalidate(); deviceKey?.close(); deviceKey=null }
    fun recoveryText(): CharArray? = record?.recovery?.export()

    private fun endpoint(): AccountEndpoint {
        return AccountConnection.endpoint(context)
    }
    private inner class Worker(val db: EncryptedFileStore, val turn: Long, var value: AccountLocalState,
        val background: Boolean = false, private val guard: () -> Unit = {}) : Closeable {
        private var connection: AccountClient?=null
        val origin: String get() = endpoint().origin
        val api: AccountClient get() {
            check(value.session==null || value.origin==origin) { "account_origin_changed" }
            return connection ?: AccountClient(endpoint()).also { connection=it }
        }
        fun active() { if(turn!=generation) throw CancellationException("Account task cancelled"); guard() }
        fun <T> call(operation: AccountCall<T>): T {
            synchronized(networkGuard) {
                try { active() } catch (error: Exception) { operation.close(); throw error }
                currentCall=operation
                if (background) syncCall=operation
            }
            try { return operation.execute().also { active() } }
            finally { operation.close(); synchronized(networkGuard) { if(currentCall===operation) currentCall=null; if(syncCall===operation) syncCall=null } }
        }
        fun save(next: AccountLocalState) {
            try { active(); db.update { AccountLocalCodec.encode(next) } }
            catch (failure: Exception) { next.close(); throw failure }
            value.close(); value=next
        }
        fun session(): SessionReply {
            val old=checkNotNull(value.session)
            if(old.expiresAt>System.currentTimeMillis()+30_000) return old
            val fresh=call(api.refresh(RefreshRequest(old.refreshToken),old.account.scope))
            // Rotated refresh is persisted before any following request can fail.
            save(value.copyOwned(session=fresh))
            return fresh
        }
        fun bundle(session: SessionReply): KeyBundleReply {
            val found=call(api.keys(session.accessToken,session.account.scope))
            require(found.revision==session.account.keyRevision)
            if(value.session?.account?.scope==session.account.scope) require(found.revision>=value.session!!.account.keyRevision)
            return found
        }
        fun email(input: String): String = AccountInput.email(input).also {
            require(value.session==null || value.session!!.account.email==it) { "Sign out before changing accounts" }
        }
        fun <T> withJournal(block: (SyncJournalStore) -> T): T {
            active(); check(vaultAvailable)
            val journal = checkNotNull(deviceKey).useBytes { SyncJournalStore(vaultDirectory.resolve("vault-state").toPath(), it) }
            try {
                synchronized(networkGuard) { active(); currentJournal=journal; journalIsBackground=background }
                return block(journal)
            } finally {
                journal.close()
                synchronized(networkGuard) { if(currentJournal===journal) { currentJournal=null; journalIsBackground=false } }
            }
        }
        fun reconcileBinding(journal: SyncJournalStore) {
            active()
            val status=journal.status(); val identity=value.session?.account?.scope
            if (identity==null) { if(status.scope!=null) journal.unbind(); return }
            val enabled=value.syncEnabled && value.root!=null
            if(status.scope!=identity) journal.bind(identity,enabled)
            else if(status.enabled!=enabled) journal.setEnabled(enabled)
        }
        override fun close() { connection?.close(); value.close() }
    }
    // finished is a thread-safe resource release, unlike main-thread UI callbacks done/settled.
    // Job completion also covers cancellation before the coroutine body ever starts.
    private fun work(cleanup: ()->Unit = {}, done: ()->Unit = {}, settled: (Boolean)->Unit = {},
        finished: ()->Unit = {}, block: Worker.()->String?) {
        val db=store
        val snapshot=record
        if(state.value.busy || !state.value.ready || db==null || snapshot==null) {
            try { cleanup() } finally { finished() }
            return
        }
        var worker: Worker?=null
        val turn=generation
        mutable.update { it.copy(busy=true,error=null) }
        publishPolicy()
        job=scope.launch {
            var loaded: AccountLocalState?=null
            var route: String?=null
            var failure: Exception?=null
            try {
                withContext(Dispatchers.IO) { operations.withLock {
                    val activeWorker=Worker(db,turn,read(db)).also { worker=it }
                    try {
                        activeWorker.active(); route=activeWorker.block()
                        if(vaultAvailable) activeWorker.withJournal { activeWorker.reconcileBinding(it) }
                    }
                    catch (error: Exception) { failure=error }
                    finally { activeWorker.close(); cleanup() }
                    activeWorker.active(); loaded=read(db)
                } }
                if(turn!=generation) return@launch
                record?.close(); record=loaded; loaded=null
                mutable.update { it.copy(busy=false,route=route ?: it.route,error=failure?.let(::message)) }
                publish()
                settled(failure==null)
                // Release the sync hold before user callbacks can navigate or re-enter
                // account operations. Token identity/generation fencing prevents old
                // completion handlers from releasing a newer operation.
                finished()
                if(failure==null) done()
            } catch (_: CancellationException) { }
            catch (_: Exception) {
                if(turn==generation) {
                    record?.close(); record=null
                    mutable.value=AccountUiState(error="账号数据无法读取，原文件已保留")
                    publishPolicy()
                }
            }
            finally { loaded?.close(); worker?.close(); cleanup() }
        }
        job?.invokeOnCompletion { try { worker?.close(); cleanup() } finally { finished() } }
    }
    fun sendCode(email: String, purpose: EmailPurpose) = work {
        val normalized=email(email)
        val reply=call(api.startEmail(EmailStart(normalized,purpose)))
        active()
        // State assignment is guarded by generation again on the main dispatcher below.
        synchronized(networkGuard) { active(); challenge=Challenge(normalized,purpose,reply) }
        null
    }.also { /* codeSent is derived from the challenge when the worker finishes. */ }

    fun hasCode(email: String, purpose: EmailPurpose): Boolean = challenge?.let {
        it.email==runCatching { AccountInput.email(email) }.getOrNull() && it.purpose==purpose && it.reply.expiresAt>System.currentTimeMillis()
    } ?: false

    fun openReview() {
        if(state.value.busy || !state.value.ready || !state.value.unlocked || !state.value.syncEnabled) return
        stopSync()
        mutable.update { it.copy(route="conflicts",review=null,error=null) }
        reviewWork { _, _ -> }
    }
    fun chooseReview(id: String, revision: Long, key: MergeKey, choice: MergeChoice) = reviewWork { journal, lease ->
        journal.readReview(lease)?.use { current ->
            if(current.id!=id || current.revision!=revision) throw StaleMergeReviewException()
            journal.saveReview(lease,id,revision,current.choices+(key to choice))
        } ?: throw StaleMergeReviewException()
    }
    fun chooseDuplicate(id: String, revision: Long, key: MergeCollision, choice: CollisionChoice) = reviewWork { journal, lease ->
        journal.readReview(lease)?.use { current ->
            if(current.id!=id || current.revision!=revision) throw StaleMergeReviewException()
            journal.saveReview(lease,id,revision,current.choices,current.collisionChoices+(key to choice))
        } ?: throw StaleMergeReviewException()
    }
    private fun reviewWork(change: (SyncJournalStore,SyncLease)->Unit) {
        if(state.value.route!="conflicts") return
        var display: ReviewUi?=null
        work(done={ mutable.update { it.copy(review=display) } }) {
            withJournal { journal ->
                reconcileBinding(journal)
                val lease=journal.acquire()
                change(journal,lease)
                display=journal.readReview(lease)?.use(::reviewUi)
            }
            "conflicts"
        }
    }
    fun approveReview(id: String, revision: Long) {
        if(state.value.route!="conflicts") return
        work(done={ mutable.update { it.copy(review=null) }; requestSync() }) {
            withJournal { journal -> journal.approveReview(journal.acquire(),id,revision) }
            "account"
        }
    }
    fun loadCloud() {
        var rows: List<CloudRow> = emptyList()
        var reset=false
        cloudWork({ remote: AccountSyncRemote,root ->
            val head=remote.head()
            if (!head.enabled || head.requiresConfirmation) {
                reset=head.requiresConfirmation
                return@cloudWork
            }
            val snapshot=remote.snapshot()
            SyncEncryption.open(snapshot,root).use { document ->
                val groups=document.vault.groups.associateBy { it.id }
                rows=document.vault.entries.map { row -> CloudRow(row.id,row.issuer,ProfileMetadata.display(document.vault,row),row.accountLabel,row.groupId?.let { groups[it]?.name } ?: "未分组",row.groupId,row.iconId) }
            }
        }) { mutable.update { it.copy(cloud=rows,cloudLoaded=true,syncStatus=if(reset) "reset" else it.syncStatus) } }
    }
    fun editCloud(id: String,issuer: String,alias: String?,groupId: String?,iconId: String?,preserveAlias: Boolean=false) = cloudWork({ remote: AccountSyncRemote,root ->
        val snapshot=remote.snapshot()
        SyncEncryption.open(snapshot,root).use { source ->
        val nextAlias=if(preserveAlias) requireNotNull(source.vault.entries.find {it.id==id}).accountAlias else alias
        CloudEdits.edit(source,id,issuer,nextAlias,groupId,iconId).use { edited ->
            val action=withCloudActions(snapshot.head.scope) { store -> store.stageWrite(snapshot,edited,root,checkNotNull(syncClock).invoke()) }
            val receipt=workerCall(remote,action,root)
            withCloudActions(snapshot.head.scope) { it.acknowledge(receipt) }
        } }
    }) { loadCloud() }
    fun deleteCloud(id: String) = cloudWork({ remote: AccountSyncRemote,root ->
        val snapshot=remote.snapshot();SyncEncryption.open(snapshot,root).use { source -> CloudEdits.delete(source,id,System.currentTimeMillis()).use { deleted ->
            val action=withCloudActions(snapshot.head.scope) { store -> store.stageWrite(snapshot,deleted,root,checkNotNull(syncClock).invoke()) }
            val receipt=workerCall(remote,action,root)
            withCloudActions(snapshot.head.scope) { it.acknowledge(receipt) }
        } }
    }) { loadCloud() }
    fun clearCloud() = cloudWork({ remote: AccountSyncRemote,root ->
        val head=remote.head();val action=withCloudActions(head.scope) { store -> store.stageClear(head,root) }
        val receipt=workerCall(remote,action,root)
        withCloudActions(head.scope) { it.acknowledge(receipt) }
    }) { mutable.update { it.copy(cloud=emptyList(),cloudLoaded=true,syncStatus="reset",syncError=null) } }
    private fun <T> Worker.withCloudActions(identity: AccountScope,block: (CloudMutationStore)->T): T {
        active()
        return checkNotNull(deviceKey).useBytes { key ->
            CloudMutationStore(vaultDirectory.resolve("cloud-actions").toPath(),key,identity,beforeCommit={ active() }).use(block)
        }
    }
    fun retryCloud(id: String) = cloudWork({ remote,root ->
        withCloudActions(root.scope) { actions ->
            val action=checkNotNull(actions.pending())
            require(action.id==id) { "Cloud action changed" }
            val receipt=workerCall(remote,action,root)
            active();actions.acknowledge(receipt)
        }
    }) { loadCloud() }

    /** User explicitly abandons the local retry; this never claims to undo a server commit. */
    fun abandonCloud(id: String) = cloudWork({ _,root ->
        withCloudActions(root.scope) { it.discard(id) }
    }) { loadCloud() }

    fun openReset() {
        if(state.value.busy || !state.value.ready || !state.value.unlocked) return
        stopSync()
        mutable.update { it.copy(route="syncReset",resetPreview=null,error=null) }
        loadReset()
    }
    fun loadReset() = resetWork { recovery ->
        val shown=recovery.preview()
        shown
    }
    fun confirmReset(shown: SyncHead) = resetWork(confirm=true) { recovery -> recovery.confirm(shown);null }

    private fun resetWork(confirm: Boolean=false,action: (ResetRecovery)->SyncHead?) {
        if(state.value.busy || !state.value.ready || !state.value.unlocked || state.value.route!="syncReset") return
        stopSync()
        var shown: SyncHead?=null
        work(done={ mutable.update { it.copy(resetPreview=shown) };if(confirm) requestSync() }) {
            session()
            val worker=this
            value.copyOwned(recovery=null).use { material ->
                val root=checkNotNull(material.root)
                check(withCloudActions(root.scope) { it.pending()==null }) { "pending_cloud_action" }
                val remote=AccountSyncRemote(api,root.scope,{ worker.session().accessToken },object: AccountSyncRemote.Executor { override fun <T> execute(call: AccountCall<T>)=worker.call(call) })
                withJournal { journal ->
                    reconcileBinding(journal)
                    shown=action(ResetRecovery(journal,root,remote,::active))
                }
            }
            if(confirm) { save(value.copyOwned(syncEnabled=true));"account" } else "syncReset"
        }
    }

    private fun Worker.workerCall(remote: AccountSyncRemote,action: CloudMutation,root: AccountVaultKey): SyncReceipt = when {
        action.write!=null -> CloudWriteRetry(root,remote,::active).send(action.write!!)
        else -> remote.clear(action.clear!!)
    }
    private fun cloudWork(block: Worker.(AccountSyncRemote,AccountVaultKey)->Unit,done: ()->Unit = {}) {
        if(state.value.busy || !state.value.ready || !state.value.unlocked || state.value.route!="cloud") return
        stopSync()
        var pending: PendingCloudUi?=state.value.cloudPending
        work(done=done,settled={ mutable.update { it.copy(cloudPending=pending) } }) {
            // Refresh lazily for actual HTTP calls; abandoning a local retry needs no live session.
            val worker=this
            value.copyOwned(recovery=null).use { material ->
                val root=checkNotNull(material.root)
                val remote=AccountSyncRemote(api,root.scope,{ worker.session().accessToken },object: AccountSyncRemote.Executor { override fun <T> execute(call: AccountCall<T>)=worker.call(call) })
                try { block(remote,root) }
                finally { pending=withCloudActions(root.scope) { it.pending()?.let { action -> PendingCloudUi(action.id,action.clear!=null) } } }
            }
            "cloud"
        }
    }

    private fun checkedCode(email: String,purpose: EmailPurpose): Challenge = checkNotNull(challenge?.takeIf {
        it.email==email && it.purpose==purpose && it.reply.expiresAt>System.currentTimeMillis()
    }) { "request_code_first" }

    fun loginPassword(email: String,password: CharArray) = work(cleanup={ password.fill('\u0000') }) {
        val normalized=email(email)
        val parameters=call(api.parameters(ParametersRequest(normalized)))
        AccountKeys.derivePassword(parameters.scope,parameters.password,password).use { derived ->
            active()
            val session=derived.authenticationMaterial().use { auth -> auth.useBytes { call(api.passwordLogin(PasswordLogin(normalized,WireBytes.encode(it)),parameters.scope)) } }
            val keys=bundle(session)
            derived.unlock(keys.bundle).use { root ->
                val rememberedRecovery=value.recovery.takeIf { value.bundle?.recoveryWrap==keys.bundle.recoveryWrap && value.bundle?.scope==keys.bundle.scope }
                save(AccountLocalState(origin,session,keys.bundle).use { it.copyOwned(root=root,recovery=rememberedRecovery,syncEnabled=value.syncEnabled) })
            }
        }
        "account"
    }
    fun loginEmail(email: String,code: String) = work {
        val normalized=email(email)
        val sent=checkedCode(normalized,EmailPurpose.LOGIN)
        val session=checkNotNull(call(api.verifyEmail(EmailVerify(sent.reply.challengeId,code))).session)
        require(session.account.email==normalized)
        val keys=bundle(session)
        val reuse=value.bundle?.scope==keys.bundle.scope && value.bundle?.recoveryWrap==keys.bundle.recoveryWrap
        save(AccountLocalState(origin,session,keys.bundle).use { it.copyOwned(root=if(reuse) value.root else null,
            recovery=if(reuse) value.recovery else null,syncEnabled=value.syncEnabled) })
        if(value.root==null) "unlock" else "account"
    }
    fun register(email: String,nickname: String,code: String,password: CharArray) = work(cleanup={ password.fill('\u0000') }) {
        require(value.session==null)
        val normalized=email(email)
        val name=AccountInput.nickname(nickname)
        require(password.size<=1024 && Character.codePointCount(password,0,password.size)>=12) { "password_length" }
        val sent=checkedCode(normalized,EmailPurpose.REGISTER)
        val grant=checkNotNull(call(api.verifyEmail(EmailVerify(sent.reply.challengeId,code))).registration)
        AccountKeys.enroll(grant.scope,password).use { enrolled ->
            active()
            val session=enrolled.authentication.useBytes { auth -> enrolled.vaultKey.managementProof().use { proof -> proof.useBytes {
                call(api.register(RegisterRequest(grant.grant,name,enrolled.bundle,WireBytes.encode(auth),WireBytes.encode(it))))
            } } }
            require(session.account.email==normalized)
            save(AccountLocalState(origin,session,enrolled.bundle).use { it.copyOwned(root=enrolled.vaultKey,recovery=enrolled.recoveryKey,syncEnabled=value.syncEnabled) })
        }
        "recovery"
    }
    fun unlockRoot(secret: CharArray,recovery: Boolean) = work(cleanup={ secret.fill('\u0000') }) {
        val session=session(); val keys=bundle(session)
        if(recovery) RecoveryKey.parse(secret).use { key -> key.unlock(keys.bundle).use { root ->
            save(value.copyOwned(session=session,bundle=keys.bundle,root=root,recovery=key))
        } } else AccountKeys.derivePassword(keys.bundle.scope,keys.bundle.password,secret).use { derived -> derived.unlock(keys.bundle).use { root ->
            save(value.copyOwned(session=session,bundle=keys.bundle,root=root,recovery=null))
        } }
        "account"
    }
    fun nickname(name: String) = work {
        val session=session()
        val info=call(api.nickname(session.accessToken,NicknameRequest(AccountInput.nickname(name)),session.account.scope))
        save(value.copyOwned(session=session.copy(account=info)))
        "account"
    }
    fun changePassword(password: CharArray) = work(cleanup={ password.fill('\u0000') }) {
        val session=session(); val old=checkNotNull(value.bundle); val root=checkNotNull(value.root)
        AccountKeys.changePassword(old,root,password).use { change ->
            active()
            val changed=change.authentication.useBytes { auth -> root.managementProof().use { proof -> proof.useBytes {
                call(api.changePassword(session.accessToken,PasswordChangeRequest(session.account.keyRevision,change.bundle,WireBytes.encode(auth),WireBytes.encode(it))))
            } } }
            save(value.copyOwned(session=changed,bundle=change.bundle))
        }
        "account"
    }
    fun sync(enabled: Boolean) {
        if(state.value.busy || !state.value.ready) return
        val release = holdSync()
        stopSync()
        mutable.update { it.copy(syncStatus=if(enabled) "waiting" else "paused",syncError=null) }
        work(finished=release) { save(value.copyOwned(syncEnabled=enabled)); null }
    }
    fun logout(done: ()->Unit) {
        if(state.value.busy || !state.value.ready) return
        val release = holdSync()
        stopSync()
        work(done=done,finished=release) {
        val old=value.session
        val oldOrigin=value.origin
        save(AccountLocalState(syncEnabled=value.syncEnabled))
        // Local sign-out succeeds offline; never claim remote revocation if it could not complete.
        if(old!=null && runCatching { origin==oldOrigin }.getOrDefault(false)) runCatching { call(api.logout(old.accessToken)) }
        "login"
        }
    }
    private fun holdSync(): () -> Unit {
        val token = syncHold.acquire()
        val turn = generation
        return {
            if (token.release()) scope.launch(Dispatchers.Main.immediate) {
                if (turn == generation) requestSync()
            }
            Unit
        }
    }
    private fun message(error: Exception): String = when {
        error is StaleResetPreviewException -> "云端状态已变化，请重新加载后确认"
        error is PendingCloudMutationException || error.message=="pending_cloud_action" -> "请先重试或放弃未确认的云端操作"
        error is SyncRejectedException -> when(error.reason) {
            SyncRejection.REVISION -> "云端已有新版本；请放弃旧请求并重新编辑"
            SyncRejection.RESET -> "云端已重置，请重新验证身份"
            SyncRejection.AUTHORIZATION -> "当前会话没有同步授权，请重新验证身份"
        }
        error is StaleMergeReviewException || error is StaleSyncWorkException -> "数据已变化，请重新加载冲突后再选择"
        error is AccountClientException -> when(error.code) {
            "invalid_credentials" -> "邮箱、密码或验证码不正确，或登录已过期"
            "account_exists" -> "该邮箱已注册，请登录"
            "account_not_found" -> "该邮箱尚未注册"
            "rate_limited" -> "操作较频繁，请稍后再试"
            "reauthentication_required" -> "请重新验证身份后继续"
            "sync_reauthentication_required" -> "请重新验证身份后继续"
            "revision_conflict", "sync_epoch_conflict" -> "云端状态已变化，请重新加载；未确认操作仍保留"
            else -> if(error.kind==AccountClientException.Kind.NETWORK) "暂时无法连接，请检查网络" else "账号服务暂不可用，请重试"
        }
        error.message=="account_service_unconfigured" -> "账号服务尚未配置，本地令牌仍可使用"
        error.message=="account_origin_changed" -> "账号服务地址已变更，请先退出当前账号"
        error.message=="request_code_first" -> "请先获取此邮箱的验证码"
        error.message=="password_length" || error.message?.startsWith("Password must")==true -> "密码需至少 12 个字符，最多 1024 个字符"
        else -> "操作未完成，请检查输入或重新验证；本地令牌保持不变"
    }
}
