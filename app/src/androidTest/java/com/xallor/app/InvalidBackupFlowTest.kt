package com.xallor.app

import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.xallor.app.security.DeviceVaultKey
import com.xallor.backup.BackupService
import com.xallor.crypto.Envelope
import com.xallor.model.OtpParameters
import com.xallor.model.SecretBytes
import com.xallor.model.TokenEntry
import com.xallor.vault.VaultCodec
import com.xallor.vault.VaultDocument
import kotlinx.serialization.json.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
import java.util.UUID
import java.util.regex.Pattern

/** Real Downloads/SAF and production decrypt/merge; only fresh, public debug fixtures. */
@RunWith(AndroidJUnit4::class)
class InvalidBackupFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    companion object {
        @JvmStatic @BeforeClass fun fixture() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            check(InstrumentationRegistry.getArguments().getString("publicInvalidBackupFixture") == "fresh-reset")
            check(BuildConfig.DEBUG && BuildConfig.ACCOUNT_ORIGIN.isEmpty())
            check(context.noBackupFilesDir.listFiles().orEmpty().isEmpty())
            BackupFlowTest.resetDedicatedDebugFixture()
        }
    }
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val password = "public-invalid-backup-password"
    private val ownedUris = mutableListOf<Uri>()
    private val report = JSONObject().put("proofVersion", 1).put("passed", false)
        .put("publicFixtureFreshReset", true).put("appLock", false)
    private val cases = JSONArray()
    private fun visible(text: String) = rule.waitUntil(20000) {
        rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun tap(text: String) = rule.onNodeWithText(text, useUnmergedTree = true).performClick()
    private fun field(label: String, value: String) = rule.onNodeWithContentDescription(label).performTextInput(value)
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun encryptedFiles(): Map<String, String> {
        val base = context.noBackupFilesDir.resolve("vault-state")
        check(base.resolve("state.bin").isFile)
        return base.walkTopDown().filter { it.isFile }.associate { it.relativeTo(base).path to sha(it.readBytes()) }
    }
    private fun readCanonical(): ByteArray {
        var key: ByteArray? = null
        rule.activityRule.scenario.onActivity { host -> DeviceVaultKey(host).open(host, false) { key = it.getOrThrow() } }
        val owned = checkNotNull(key)
        return try { JournalTestFiles.read(context, owned).use(VaultCodec::encode) } finally { owned.fill(0) }
    }
    private fun publish(kind: String, bytes: ByteArray): String {
        val name = "xallor-invalid-$kind-${UUID.randomUUID()}.xallor"
        val uri = checkNotNull(context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        ownedUris += uri
        checkNotNull(context.contentResolver.openOutputStream(uri, "w")).use { it.write(bytes) }
        check(context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
        assertArrayEquals(bytes, checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() })
        return name
    }
    private fun select(name: String) {
        tap("选择备份文件")
        val picker = Pattern.compile("com\\.(?:google\\.)?android\\.documentsui")
        assertTrue("Real system picker missing", device.wait(Until.hasObject(By.pkg(picker)), 15000))
        var file = device.wait(Until.findObject(By.text(name)), 10000)
        if (file == null) {
            device.findObject(By.desc("Show roots"))?.click()
            device.wait(Until.findObject(By.text("Downloads")), 5000)?.click()
            file = device.wait(Until.findObject(By.text(name)), 10000)
        }
        assertNotNull("Public Downloads fixture missing", file)
        file!!.click()
        visible("查看备份")
    }
    private fun beginRestore() { tap("设置"); tap("从备份恢复") }
    private fun backHome() { rule.onNodeWithContentDescription("返回").performClick(); tap("令牌") }

    @Test fun invalidFilesPreserveExistingCiphertextAndValidRestoreStillWorks() {
        var phase = "add-baseline"
        var baseline: ByteArray? = null
        try {
            rule.onNodeWithContentDescription("添加令牌").performClick(); tap("手动输入")
            field("服务名称", "Local Fixture"); field("账号名称", "existing-backup-user")
            field("密钥", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
            rule.onNodeWithText("保存令牌").performScrollTo().performClick()
            rule.awaitHomeToken("existing-backup-user")
            baseline = readCanonical()
            val before = encryptedFiles()
            val valid = VaultDocument(listOf(TokenEntry("Backup Fixture", "incoming-backup-user",
                SecretBytes(ByteArray(20) { 9 }), OtpParameters()))).use { BackupService.export(it, password.toCharArray()) }
            try {
                val knownPlain = Envelope.openWithPassword(valid, password.toCharArray(), "xallor:backup:v1")
                val known = try {
                    VaultCodec.decode(knownPlain).use { assertEquals("incoming-backup-user", it.entries.single().accountLabel) }
                    Json.parseToJsonElement(knownPlain.toString(Charsets.UTF_8)).jsonObject
                } finally { knownPlain.fill(0) }
                val future = JsonObject(known + ("version" to JsonPrimitive(999)))
                assertEquals(known.keys, future.keys)
                assertEquals(known.filterKeys { it != "version" }, future.filterKeys { it != "version" })
                assertEquals(JsonPrimitive(1), known["version"])
                val futurePlain = future.toString().toByteArray()
                val unsupported = try { Envelope.sealWithPassword(futurePlain, password.toCharArray(), "xallor:backup:v1") }
                    finally { futurePlain.fill(0) }
                // Independently prove this case authenticates and reaches the document decoder.
                val decoded = Envelope.openWithPassword(unsupported, password.toCharArray(), "xallor:backup:v1")
                try { assertEquals(future, Json.parseToJsonElement(decoded.toString(Charsets.UTF_8))) }
                finally { decoded.fill(0) }
                val fixtures = linkedMapOf(
                    "tampered-tag" to valid.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() },
                    "truncated" to valid.copyOf(valid.size - 7),
                    "unknown-envelope" to valid.copyOf().apply { this[4] = 99 },
                    "unknown-document" to unsupported)
                try {
                    for ((kind, bytes) in fixtures) {
                        phase = kind
                        val name = publish(kind, bytes)
                        beginRestore(); select(name); field("备份密码", password); tap("查看备份")
                        visible("密码错误或备份文件无效，现有令牌未改变")
                        rule.onNodeWithText("恢复所选令牌").assertDoesNotExist()
                        rule.onNodeWithText("incoming-backup-user").assertDoesNotExist()
                        assertEquals("Encrypted store changed for $kind", before, encryptedFiles())
                        val actual = readCanonical()
                        try { assertArrayEquals(baseline, actual) } finally { actual.fill(0) }
                        tap("知道了"); rule.onNodeWithText("查看备份").assertIsNotEnabled()
                        backHome(); rule.awaitHomeToken("existing-backup-user")
                        cases.put(JSONObject().put("kind", kind).put("sha256", sha(bytes))
                            .put("systemPicker", true).put("errorVisible", true).put("noRestoreAction", true)
                            .put("ciphertextUnchanged", true).put("canonicalUnchanged", true)
                            .put("passwordCleared", true).put("returnedHome", true)
                            .put("versionOnlyMutationVerified", kind == "unknown-document"))
                    }
                } finally { fixtures.values.forEach { it.fill(0) } }
                phase = "valid-control"
                val name = publish("valid", valid)
                beginRestore(); select(name); field("备份密码", password); tap("查看备份")
                visible("可恢复 1 · 已存在 0"); tap("恢复所选令牌")
                visible("已恢复 1 个令牌"); tap("完成")
                rule.awaitHomeToken("incoming-backup-user")
                rule.onNodeWithText("existing-backup-user").assertExists()
                val final = readCanonical()
                try {
                    VaultCodec.decode(final).use { document ->
                        assertEquals(setOf("existing-backup-user", "incoming-backup-user"), document.entries.map { it.accountLabel }.toSet())
                        val restored = document.entries.single { it.accountLabel == "incoming-backup-user" }
                        restored.secret.useBytes { assertArrayEquals(ByteArray(20) { 9 }, it) }
                        assertEquals(OtpParameters(), restored.parameters)
                        val retained = document.copyOwned(entries = document.entries.filter { it.accountLabel == "existing-backup-user" })
                            .use(VaultCodec::encode)
                        try { assertArrayEquals("Valid merge changed original credential or metadata", baseline, retained) }
                        finally { retained.fill(0) }
                    }
                } finally { final.fill(0) }
                report.put("validControlRestored", true).put("existingEntryPreserved", true).put("passed", true)
            } finally { valid.fill(0) }
        } finally {
            baseline?.fill(0)
            val cleanup = ownedUris.map { context.contentResolver.delete(it, null, null) == 1 }.all { it }
            report.put("phase", phase).put("cases", cases).put("fixtureDocumentsRemoved", cleanup)
            context.testEvidenceDirectory().resolve("invalid-backup.json").writeText(report.toString(2))
            assertTrue("Owned public documents were not removed", cleanup)
        }
    }
}
