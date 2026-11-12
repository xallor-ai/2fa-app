package com.xallor.app.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators.*
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Only a wrapped random data key is stored. System authentication unlocks a Keystore cipher. */
class DeviceKeyUnavailableException : IllegalStateException("设备密钥不可用，请从备份恢复")
class DeviceScreenLockRequiredException : IllegalStateException("请先设置手机锁屏密码")

class DeviceVaultKey(context: Context, private val directory: File = context.noBackupFilesDir) {
    private val app = context.applicationContext
    private val file = AtomicFile(File(directory, "key-envelope.json"))
    private var verifiedEnvelope: ByteArray? = null
    private val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private var cancellation: CancellationSignal? = null
    private var cancelPending: (() -> Unit)? = null
    var authenticating = false
        private set
    val exists get() = file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()
    val requiresAuthentication: Boolean get() = if (exists) record().locked else true
    val deviceSecure get() = app.getSystemService(KeyguardManager::class.java).isDeviceSecure
    val hasVaultData get() = File(directory, "vault-state").exists() || File(directory, "vault.bin").exists()

    /** Explicitly protects a newly staged replacement; never opens or changes the old wrapper. */
    fun protectReplacement(activity: Activity, key: ByteArray, locked: Boolean, result: (Result<ByteArray>) -> Unit) {
        check(!exists && key.size == 32)
        create(activity, locked, key, result)
    }

    /** Valid only after a successful real unwrap on this instance. No cached auth boolean. */
    fun verifyUnchangedEnvelope() {
        check(verifiedEnvelope?.contentEquals(record().fingerprint) == true) { "Device wrapper changed" }
    }

    fun open(activity: Activity, initialLock: Boolean, result: (Result<ByteArray>) -> Unit) =
        openInternal(activity, initialLock, "解锁 Xallor", result)

    /** A fresh unwrap operation, never a cached boolean claiming the user has authenticated. */
    fun verifyExport(activity: Activity, result: (Result<Unit>) -> Unit) {
        openInternal(activity, true, "验证后导出备份") { outcome ->
            result(outcome.map { key -> key.fill(0); Unit })
        }
    }

    private fun openInternal(activity: Activity, initialLock: Boolean, title: String, result: (Result<ByteArray>) -> Unit) {
        verifiedEnvelope = null
        if (!exists) {
            if (hasVaultData) { result(Result.failure(DeviceKeyUnavailableException())); return }
            create(activity, initialLock, null, result); return
        }
        try {
            val stored = record()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, keys.getKey(stored.alias, null) as SecretKey, GCMParameterSpec(128, stored.nonce))
            }
            authenticate(activity, cipher, stored.locked, title) { outcome ->
                result(outcome.mapCatching {
                    // Auth-per-use Keystore operations reject updateAAD before the system grants the operation.
                    it.updateAAD(aad(stored.alias, stored.locked))
                    try {
                        it.doFinal(stored.wrapped).also { bytes ->
                            check(bytes.size == 32)
                            verifiedEnvelope = stored.fingerprint
                        }
                    } catch (_: Exception) { throw DeviceKeyUnavailableException() }
                })
            }
        } catch (_: Exception) { result(Result.failure(DeviceKeyUnavailableException())) }
    }

    /** Re-authenticate the old wrapper before disabling/changing protection. */
    fun changeProtection(activity: Activity, enabled: Boolean, result: (Result<ByteArray>) -> Unit) {
        if (!exists) {
            if (hasVaultData) { result(Result.failure(DeviceKeyUnavailableException())); return }
            create(activity, enabled, null, result); return
        }
        // Existing records are read inside open's failure boundary; never read corrupt metadata here.
        open(activity, enabled) { old ->
            old.fold(onSuccess = { dataKey ->
                create(activity, enabled, dataKey) { replacement -> dataKey.fill(0); result(replacement) }
            }, onFailure = { result(Result.failure(it)) })
        }
    }

    private fun create(activity: Activity, locked: Boolean, existing: ByteArray?, result: (Result<ByteArray>) -> Unit) {
        if (locked && !deviceSecure) {
            result(Result.failure(DeviceScreenLockRequiredException())); return
        }
        val alias = "xallor-vault-${UUID.randomUUID()}"
        try {
            val previous = if (exists) record().alias else null
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setUserAuthenticationRequired(locked).apply {
                    if (locked) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                }.build())
            val wrappingKey = generator.generateKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, wrappingKey)
            }
            authenticate(activity, cipher, locked) { outcome ->
                val dataKey = existing?.copyOf() ?: ByteArray(32).also(SecureRandom()::nextBytes)
                val answer = outcome.mapCatching { approved ->
                    approved.updateAAD(aad(alias, locked))
                    val wrapped = approved.doFinal(dataKey)
                    val json = JSONObject().put("version", 1).put("alias", alias).put("locked", locked)
                        .put("nonce", Base64.encodeToString(approved.iv, Base64.NO_WRAP))
                        .put("wrapped", Base64.encodeToString(wrapped, Base64.NO_WRAP)).toString().toByteArray()
                    val stream = file.startWrite()
                    try { stream.write(json); file.finishWrite(stream) }
                    catch (e: Exception) { file.failWrite(stream); throw e }
                    // Cleanup failure must not invalidate an already committed wrapper.
                    if (previous != null) runCatching { keys.deleteEntry(previous) }
                    dataKey.copyOf()
                }
                dataKey.fill(0)
                if (answer.isFailure) runCatching { keys.deleteEntry(alias) }
                result(answer)
            }
        } catch (_: Exception) {
            runCatching { keys.deleteEntry(alias) }
            result(Result.failure(IllegalStateException("无法设置设备保护，原有数据保持不变")))
        }
    }

    private fun authenticate(activity: Activity, cipher: Cipher, locked: Boolean, title: String = "解锁 Xallor", result: (Result<Cipher>) -> Unit) {
        if (!locked) { result(Result.success(cipher)); return }
        if (authenticating) { result(Result.failure(IllegalStateException("认证正在进行"))); return }
        authenticating = true
        val signal = CancellationSignal().also { cancellation = it }
        var finished = false
        fun finish(outcome: Result<Cipher>) {
            if (finished) return
            finished = true; authenticating = false; cancellation = null; cancelPending = null
            result(outcome)
        }
        cancelPending = {
            signal.cancel()
            finish(Result.failure(IllegalStateException("解锁已取消或不可用")))
        }
        try {
        val prompt = BiometricPrompt.Builder(activity).setTitle(title)
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build()
        prompt.authenticate(BiometricPrompt.CryptoObject(cipher), signal, activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(auth: BiometricPrompt.AuthenticationResult) {
                    val approved = auth.cryptoObject?.cipher
                    finish(if (approved != null && !signal.isCanceled) Result.success(approved) else Result.failure(IllegalStateException("认证未完成")))
                }
                override fun onAuthenticationError(code: Int, message: CharSequence) {
                    finish(Result.failure(IllegalStateException("解锁已取消或不可用")))
                }
            })
        } catch (_: Exception) {
            finish(Result.failure(IllegalStateException("系统认证不可用，原有数据保持不变")))
        }
    }

    fun cancel() { verifiedEnvelope = null; cancelPending?.invoke() }
    private fun aad(alias: String, locked: Boolean) = "xallor:device-wrapper:v1:$alias:$locked".toByteArray()
    private class Record(val alias: String, val locked: Boolean, val nonce: ByteArray, val wrapped: ByteArray, val fingerprint: ByteArray)
    private fun record(): Record {
        val bytes = file.openRead().use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(512)
            while (output.size() <= 4096) {
                val count = input.read(buffer, 0, minOf(buffer.size, 4097 - output.size()))
                if (count < 0) break
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        check(bytes.size <= 4096)
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        check(json.getInt("version") == 1)
        val alias = json.getString("alias")
        check(alias.matches(Regex("xallor-vault-[0-9a-f-]{36}")))
        val nonce = Base64.decode(json.getString("nonce"), Base64.NO_WRAP)
        val wrapped = Base64.decode(json.getString("wrapped"), Base64.NO_WRAP)
        check(nonce.size == 12 && wrapped.size == 48)
        return Record(alias, json.getBoolean("locked"), nonce, wrapped, MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}
