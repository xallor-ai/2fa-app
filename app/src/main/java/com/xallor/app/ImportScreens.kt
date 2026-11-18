package com.xallor.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.SystemClock
import android.provider.Settings
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.xallor.app.scanner.QrFrames
import com.xallor.importer.ImportRow
import com.xallor.importer.MigrationSkip
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable internal fun MigrationIntro(back: () -> Unit, start: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader("从 Google 迁入", back)
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Text("在旧设备打开 Google Authenticator，选择转移或导出账号。")
            Text("选择要迁入的账号，用本机扫描全部导出二维码。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(start, Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(13.dp)) { Text("开始扫描") }
        }
    }
}

@Composable internal fun ScanScreen(google: Boolean, received: Int, expected: Int, paused: Boolean,
    requestPermission: ((Boolean) -> Unit) -> Unit,
    back: () -> Unit, manual: () -> Unit, scanned: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME)
            granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader(if (google) "扫描导出二维码" else "扫描二维码", back)
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            if (google) Text("已读取 $received / ${if (expected == 0) "—" else expected.toString()} 张")
            if (granted) CameraPreview(paused, scanned)
            else {
                Text("允许访问相机后即可扫描二维码。")
                Button({ requestPermission { granted = it } }, Modifier.fillMaxWidth()) { Text("允许相机访问") }
                TextButton({ context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())) }) { Text("应用权限设置") }
            }
            if (!google) TextButton(manual, Modifier.fillMaxWidth()) { Text("手动输入") }
        }
    }
}

@Composable private fun CameraPreview(paused: Boolean, scanned: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val preview = remember(context) { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    val callback by rememberUpdatedState(scanned)
    val isPaused by rememberUpdatedState(paused)
    var ready by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    DisposableEffect(owner, preview) {
        val active = AtomicBoolean(true)
        val observedFrame = AtomicBoolean(false)
        val executor = Executors.newSingleThreadExecutor()
        val controller = LifecycleCameraController(context)
        controller.initializationFuture.addListener({
            if (active.get()) runCatching { controller.initializationFuture.get() }.onFailure { failed = true }
        }, ContextCompat.getMainExecutor(context))
        controller.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
        var previousDigest: ByteArray? = null
        var lastFrame = 0L
        controller.setImageAnalysisAnalyzer(executor) { frame ->
            try {
                val now = SystemClock.elapsedRealtime()
                if (active.get() && observedFrame.compareAndSet(false, true))
                    ContextCompat.getMainExecutor(context).execute { if (active.get()) ready = true }
                if (active.get() && !isPaused && now - lastFrame >= 150) {
                    lastFrame = now
                    val text = QrFrames.decode(frame)
                    if (text != null) {
                        val bytes = text.toByteArray()
                        val digest = try { MessageDigest.getInstance("SHA-256").digest(bytes) } finally { bytes.fill(0) }
                        ContextCompat.getMainExecutor(context).execute {
                            try {
                                if (active.get() && !isPaused && (previousDigest == null || !MessageDigest.isEqual(previousDigest, digest))) {
                                    previousDigest?.fill(0); previousDigest = digest.copyOf()
                                    callback(text)
                                }
                            } finally { digest.fill(0) }
                        }
                    }
                }
            } catch (_: Exception) { /* Ignore malformed frames without logging their contents. */ }
            finally { frame.close() }
        }
        try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                preview.controller = controller
                controller.bindToLifecycle(owner)
            }
        } catch (_: Exception) { failed = true }
        onDispose {
            active.set(false); controller.clearImageAnalysisAnalyzer(); controller.unbind(); preview.controller = null
            previousDigest?.fill(0); previousDigest = null
            executor.shutdown()
        }
    }
    if (failed) Text("相机不可用，请检查权限或返回重试。", color = MaterialTheme.colorScheme.error)
    else AndroidView(factory = { preview }, modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(20.dp)).semantics {
        contentDescription = "相机预览"; stateDescription = if (ready) "正在取景" else "启动中"
    })
}

@Composable internal fun ImportReviewScreen(rows: List<ImportRow>, reasons: Map<MigrationSkip, Int>, busy: Boolean, back: () -> Unit, confirm: (Set<String>) -> Unit) {
    var selected by remember(rows) { mutableStateOf(rows.filterNot { it.duplicate }.map { it.id }.toSet()) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("预览导入", back)
        Text("可导入 ${rows.count { !it.duplicate }} · 重复 ${rows.count { it.duplicate }} · 不支持 ${reasons.values.sum()}", Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (reasons.isNotEmpty()) Text(reasons.entries.joinToString(" · ") { (reason, count) ->
            val label = when (reason) {
                MigrationSkip.UNSUPPORTED_TYPE -> "类型不支持"
                MigrationSkip.UNSUPPORTED_ALGORITHM -> "算法不支持"
                MigrationSkip.UNSUPPORTED_DIGITS -> "位数不支持"
                MigrationSkip.INVALID_ENTRY -> "无效条目"
            }
            "$label $count"
        }, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(rows, key = { it.id }) { row ->
                Surface(shape = RoundedCornerShape(16.dp)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(row.id in selected, { value -> selected = if (value) selected + row.id else selected - row.id }, enabled = !busy && !row.duplicate,
                            modifier = Modifier.semantics { contentDescription = "导入 ${row.issuer} ${row.account}" })
                        Column(Modifier.weight(1f)) { Text(row.issuer); Text(row.account, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        if (row.duplicate) Text("重复", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Button({ confirm(selected) }, enabled = !busy && selected.isNotEmpty(), modifier = Modifier.fillMaxWidth().padding(24.dp).height(52.dp), shape = RoundedCornerShape(13.dp)) { Text("导入所选令牌") }
    }
}
