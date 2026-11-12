package com.xallor.app.about

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xallor.app.BuildConfig
import com.xallor.app.PageHeader
import com.xallor.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun AboutScreen(activity: Activity, back: () -> Unit) {
    val actions = remember(activity) { AboutAndroid(activity) }
    val config by produceState<AboutConfiguration?>(null, actions) {
        value = withContext(Dispatchers.IO) { actions.configuration() }
    }
    var dialog by remember { mutableStateOf<String?>(null) }
    var reviewMessage by remember { mutableStateOf<String?>(null) }
    var information by remember { mutableStateOf<String?>(null) }
    if (information != null) {
        BackHandler { information = null }
        if (information == "privacy") PrivacyScreen { information = null }
        else LicensesScreen(activity.assets) { information = null }
        return
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("关于应用", back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Image(painterResource(R.drawable.ic_xallor), null, Modifier.size(64.dp))
                Spacer(Modifier.height(14.dp))
                Text("Xallor 2FA", fontSize = 24.sp, fontWeight = FontWeight.Medium)
            }
            Surface(shape = RoundedCornerShape(16.dp)) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("版本", Modifier.weight(1f))
                        Text(BuildConfig.VERSION_NAME, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    AboutRow("评价", enabled = config != null) {
                        reviewMessage = when (openReview(config?.review, actions::open)) {
                            ReviewOpenResult.NOT_CONFIGURED -> "应用尚未上架，暂无法评价"
                            ReviewOpenResult.NO_HANDLER -> "没有可用的应用商店或浏览器"
                            ReviewOpenResult.OPENED -> null
                        }
                    }
                    reviewMessage?.let { Text(it, Modifier.padding(start = 18.dp, end = 18.dp, bottom = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp) }
                }
            }
            Surface(shape = RoundedCornerShape(16.dp)) {
                Column {
                    AboutRow("联系作者") { dialog = "contact" }
                    AboutRow("加入社区", enabled = config != null) { dialog = "community" }
                }
            }
            Surface(shape = RoundedCornerShape(16.dp)) {
                Column {
                    AboutRow("隐私说明") { information = "privacy" }
                    AboutRow("开源许可") { information = "licenses" }
                }
            }
        }
    }
    if (dialog == "contact") ContactDialog(actions) { dialog = null }
    if (dialog == "community") config?.let { CommunityDialog(it.communities, actions) { dialog = null } }
}

@Composable private fun AboutRow(title: String, enabled: Boolean = true, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = click).padding(18.dp).heightIn(min = 24.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
    }
}

@Composable private fun AboutDialog(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.padding(horizontal = 20.dp).widthIn(max = 400.dp).fillMaxWidth().heightIn(max = 600.dp),
            shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    IconButton(onClick = close) { Icon(Icons.Outlined.Close, "关闭$title") }
                }
                content()
            }
        }
    }
}

@Composable private fun ContactDialog(actions: AboutAndroid, close: () -> Unit) {
    var copied by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AboutDialog("联系作者", close) {
        Spacer(Modifier.height(12.dp))
        Icon(Icons.Outlined.MailOutline, null, Modifier.align(Alignment.CenterHorizontally).size(32.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            SelectionContainer(Modifier.weight(1f, fill = false)) { Text(SUPPORT_EMAIL, fontSize = 18.sp) }
            IconButton(onClick = {
                copied = actions.copyEmail()
                error = if (copied) null else "复制失败，可长按邮箱手动复制"
            }) { Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, "复制邮箱", tint = MaterialTheme.colorScheme.primary) }
        }
        Text(if (copied) "已复制邮箱" else "", Modifier.fillMaxWidth().heightIn(min = 24.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.primary, fontSize = 12.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(14.dp))
        Button(onClick = { error = if (actions.email()) null else "未找到邮件应用，可复制邮箱后联系" },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) {
            Text("发送邮件", Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(20.dp))
        }
        error?.let { Text(it, Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
    }
}

@Composable private fun CommunityDialog(channels: List<CommunityChannel>, actions: AboutAndroid, close: () -> Unit) {
    var selected by remember { mutableStateOf<CommunityChannel?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    AboutDialog(selected?.title ?: "加入社区", close) {
        val channel = selected
        if (channel == null) {
            if (channels.isEmpty()) Text("暂无社区", Modifier.padding(vertical = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            channels.forEach { item ->
                val configured = item.link != null || item.qrAsset != null
                Spacer(Modifier.height(10.dp))
                Surface(onClick = {
                    error = null
                    if (item.kind == "qr") selected = item
                    else if (!actions.open(ExternalDestination(checkNotNull(item.link)))) error = "没有可用的浏览器"
                }, enabled = configured, shape = RoundedCornerShape(14.dp)) {
                    Row(Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(item.title, Modifier.weight(1f))
                        if (configured) Icon(if (item.kind == "qr") Icons.Outlined.QrCode2 else Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(20.dp))
                        else Text(if (item.kind == "qr") "二维码待配置" else "链接待配置", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    }
                }
            }
        } else {
            val result by produceState<Pair<Boolean, android.graphics.Bitmap?>>(true to null, channel.qrAsset) {
                value = false to withContext(Dispatchers.IO) { actions.qr(checkNotNull(channel.qrAsset)) }
            }
            Spacer(Modifier.height(12.dp))
            if (result.first) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            else result.second?.let { bitmap ->
                key(channel.qrAsset) { CommunityQrPanel(bitmap, channel.title, actions::saveQr) }
            } ?: Text("二维码暂不可用", color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { selected = null }) { Text("返回社区") }
        }
        error?.let { Text(it, Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
    }
}

@Composable internal fun CommunityQrPanel(bitmap: android.graphics.Bitmap, title: String, save: (android.graphics.Bitmap) -> Boolean) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    Column {
        Image(bitmap.asImageBitmap(), "${title}二维码", Modifier.fillMaxWidth().aspectRatio(1f))
        Spacer(Modifier.height(16.dp))
        Button(onClick = {
            if (!saving && !saved) {
                saving = true
                failed = false
                scope.launch {
                    try {
                        saved = withContext(Dispatchers.IO) { save(bitmap) }
                        failed = !saved
                    } finally { saving = false }
                }
            }
        }, enabled = !saving && !saved, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) {
            Text(if (saved) "已保存到相册" else if (saving) "正在保存…" else "保存二维码", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (failed) Text("保存失败，请重试", Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
    }
}
