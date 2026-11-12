package com.xallor.app.account

import com.xallor.client.*
import com.xallor.sync.VaultLocations
import com.xallor.sync.VaultReplacement
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.Closeable

enum class RecoveryStep { PASSWORD, EMAIL, UNLOCK, PREVIEW }
data class RecoveryToken(val id: String, val issuer: String, val account: String, val icon: String?)
data class CloudRecoveryUiState(val step: RecoveryStep = RecoveryStep.PASSWORD, val busy: Boolean = false,
    val codeSent: Boolean = false, val rows: List<RecoveryToken> = emptyList(), val syncEnabled: Boolean = true,
    val error: String? = null, val epoch: Long = 0)

/** Main-thread host. No old vault/account access. Worker results are owned until explicitly transferred. */
class CloudRecoveryController(private val scope: CoroutineScope, private val connect: () -> CloudRecoveryClient) : Closeable {
    private val mutable = MutableStateFlow(CloudRecoveryUiState())
    val state = mutable.asStateFlow()
    private var client: CloudRecoveryClient? = null
    private var preview: CloudRecoveryPreview? = null
    private var job: Job? = null
    private var generation = 0L

    fun navigate(step: RecoveryStep) {
        if (state.value.busy || step !in setOf(RecoveryStep.PASSWORD, RecoveryStep.EMAIL)) return
        close(); mutable.update { it.copy(step = step) }
    }
    fun setSync(enabled: Boolean) {
        if (!state.value.busy && state.value.step == RecoveryStep.PREVIEW) mutable.update { it.copy(syncEnabled = enabled) }
    }
    fun password(email: String, password: CharArray) = read(RecoveryStep.PASSWORD, password) { it.recoverPassword(email, password) }
    fun sendCode(email: String) {
        if (!state.value.busy && state.value.step == RecoveryStep.EMAIL) mutable.update { it.copy(codeSent = false) }
        read(RecoveryStep.EMAIL, success = { it.copy(codeSent = true) }) { it.requestEmailCode(email); null }
    }
    fun verifyCode(email: String, code: String) = read(RecoveryStep.EMAIL, success = { it.copy(step = RecoveryStep.UNLOCK, codeSent = false) }) {
        it.loginEmail(email, code); null
    }
    fun decrypt(secret: CharArray, recoveryKey: Boolean) = read(RecoveryStep.UNLOCK, secret) { it.recoverAfterEmail(secret, recoveryKey) }

    private fun read(step: RecoveryStep, secret: CharArray? = null,
        success: (CloudRecoveryUiState) -> CloudRecoveryUiState = { it }, action: (CloudRecoveryClient) -> CloudRecoveryPreview?) {
        if (!scope.isActive || state.value.busy || state.value.step != step) { secret?.fill('\u0000'); return }
        val connection = try { client ?: connect().also { client = it } }
            catch (_: Exception) { secret?.fill('\u0000'); mutable.update { it.copy(error = "账号服务未配置或不可用") }; return }
        val turn = generation
        mutable.update { it.copy(busy = true, error = null) }
        job = scope.launch {
            var result: CloudRecoveryPreview? = null
            var rows: List<RecoveryToken> = emptyList()
            try {
                withContext(Dispatchers.IO) {
                    result = action(connection)
                    result?.copySnapshot()?.use { document ->
                        rows = document.vault.entries.map { RecoveryToken(it.id, it.issuer, it.displayAccount, it.iconId) }
                    }
                }
                ensureActive()
                if (turn != generation) return@launch
                if (result != null) {
                    preview?.close(); preview = result; result = null
                    mutable.update { it.copy(step = RecoveryStep.PREVIEW, rows = rows, syncEnabled = true) }
                } else mutable.update(success)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (turn == generation) mutable.update { it.copy(error = message(failure)) } }
            finally {
                result?.close(); secret?.fill('\u0000')
                if (turn == generation) { job = null; mutable.update { it.copy(busy = false) } }
            }
        }
        // A scope cancelled before its body starts must also erase the supplied input.
        job?.invokeOnCompletion { secret?.fill('\u0000') }
    }

    /** The receiver takes ownership INSIDE IO, before dispatcher cancellation can discard a return value. */
    suspend fun prepare(locations: VaultLocations, key: ByteArray, selected: VaultLocations.Selection?,
        recoveryPoint: VaultLocations.RecoveryPoint? = null,
        receive: (VaultReplacement) -> Unit) {
        check(!state.value.busy && state.value.step == RecoveryStep.PREVIEW)
        val connection = checkNotNull(client); val shown = checkNotNull(preview)
        val sync = state.value.syncEnabled
        mutable.update { it.copy(busy = true, error = null) }
        withContext(Dispatchers.IO) {
            connection.requireCurrent(shown)
            shown.copySnapshot().use { document -> shown.copyAccount().use { account ->
                account.copyOwned(syncEnabled = sync).use { material ->
                    val staged = VaultReplacement.prepareCloud(locations, document, shown.head, material, key, selected, recoveryPoint)
                    try { receive(staged) } catch (failure: Throwable) { staged.close(); throw failure }
                }
            } }
        }
    }
    fun submissionFailed(failure: Exception) {
        if (failure is CloudRecoveryChangedException) {
            close(); mutable.update { it.copy(error = "云端数据已变化，请重新登录并读取") }
        } else mutable.update { it.copy(busy = false, error = "恢复未完成，原有数据已保留。请重试") }
    }
    fun submissionFinished() { mutable.update { it.copy(busy = false) } }

    override fun close() {
        generation++; job?.cancel(); job = null
        client?.close(); client = null; preview?.close(); preview = null
        mutable.value = CloudRecoveryUiState(epoch = generation)
    }
    private fun message(failure: Exception): String = when (failure) {
        is NoCloudRecoveryDataException -> "没有可恢复的云端令牌"
        is CloudRecoveryChangedException -> "云端数据已变化，请重新读取"
        is AccountClientException -> when (failure.code) {
            "invalid_credentials", "invalid_code" -> "邮箱、密码或验证码不正确"
            "rate_limited" -> "请求过于频繁，请稍后重试"
            else -> "无法读取云端数据，请检查网络和登录信息"
        }
        else -> when (state.value.step) {
            RecoveryStep.EMAIL -> "请检查邮箱或验证码后重试"
            RecoveryStep.PASSWORD -> "请检查邮箱和密码后重试"
            else -> "无法解密云端数据，请检查输入后重试"
        }
    }
}
