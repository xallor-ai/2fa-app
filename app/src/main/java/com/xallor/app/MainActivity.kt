package com.xallor.app

import android.content.ClipData
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xallor.app.brands.ServiceBrand
import com.xallor.app.brands.IconChoice
import com.xallor.app.transfer.QrImageTransfer
import com.xallor.app.clipboard.SensitiveClipboard
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.google.zxing.EncodeHintType
import com.xallor.model.TokenEntry
import com.xallor.model.TokenSearch
import com.xallor.vault.TokenGroup
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val model: VaultViewModel by viewModels()
    private val sensitiveClipboard by lazy {SensitiveClipboard(applicationContext)}
    private val entryAuthentication = EntryAuthenticationGate()
    private var topResumed = false
    private var interfaceEpoch by mutableLongStateOf(0L)
    private var cameraPermissionPending = false
    private var cameraPermissionCallback: ((Boolean) -> Unit)? = null
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraPermissionPending = false
        val callback = cameraPermissionCallback
        cameraPermissionCallback = null
        callback?.invoke(granted)
    }
    private val createBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { model.finishBackup(it) }
    private val chooseBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { model.selectRestore(it) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Navigation restarts after recreation; do not retain an abandoned scan in the ViewModel.
        if (savedInstanceState != null) { model.cancelImport(); if(model.accounts.state.value.busy) model.accounts.cancel() else model.accounts.leaveScreen() }
        if (savedInstanceState != null && model.state.value.recoveringKey) model.lock()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent { key(interfaceEpoch) { XallorTheme { App() } } }
    }

    override fun onPostResume() {
        super.onPostResume()
        sensitiveClipboard.onForeground()
        if (model.recoveryCommitted) { restartAfterRecovery(); return }
        model.refreshRecoveryProtection()
        tryAuthenticateOnEntry()
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity:Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topResumed=isTopResumedActivity
        if(isTopResumedActivity) window.decorView.post {tryAuthenticateOnEntry()}
    }

    private fun tryAuthenticateOnEntry() {
        if(isFinishing || isDestroyed || model.recoveryCommitted) return
        if(entryAuthentication.take(lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED),topResumed)) {
            if(model.hasStoredVault && !model.state.value.recoveringKey) model.unlock(this)
        }
    }

    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus) {sensitiveClipboard.onForeground();tryAuthenticateOnEntry()}
    }
    override fun onDestroy() {sensitiveClipboard.close();super.onDestroy()}

    override fun onPause() {
        if (!model.authenticating && !cameraPermissionPending && !isChangingConfigurations) {
            lockInterface(); entryAuthentication.request()
        }
        super.onPause()
    }

    override fun onStop() {
        // A translucent permission dialog may pause us, but hiding the app must still lock it.
        if (cameraPermissionPending && !isChangingConfigurations) {
            lockInterface(); entryAuthentication.request()
        }
        super.onStop()
    }

    private fun requestCameraPermission(result: (Boolean) -> Unit) {
        if (cameraPermissionPending) return
        cameraPermissionPending = true
        cameraPermissionCallback = result
        try { cameraPermission.launch(android.Manifest.permission.CAMERA) }
        catch (_: Exception) {
            cameraPermissionPending = false; cameraPermissionCallback = null; result(false)
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android also sends userLeaving=true when opening its permission activity.
        // If the user leaves while that dialog is up, onStop still locks the hidden app.
        if (cameraPermissionPending) return
        if (model.authenticating) model.cancelAuthentication()
        lockInterface(); entryAuthentication.request()
    }

    private fun lockInterface() {
        model.lock()
        // A stopped lifecycle may skip the transient locked=true Flow value. Always invalidate
        // remembered passwords, migration URIs and navigation when the protected session ends.
        if (model.state.value.appLock || model.state.value.recoveringKey) interfaceEpoch++
    }

    private fun restartAfterRecovery() {
        if (isFinishing) return
        startActivity(android.content.Intent(this, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    private fun copyText(value: String):Boolean = runCatching {
        val owner = "xallor-${UUID.randomUUID()}"
        val clip = ClipData.newPlainText(owner, value)
        sensitiveClipboard.publish(clip)
    }.onFailure {model.error("无法复制，请重试")}.isSuccess

    private suspend fun copyQrImage(bitmap: Bitmap) {
        val uri = withContext(Dispatchers.IO) { QrImageTransfer.create(this@MainActivity, bitmap) }
        try {
            val owner = "xallor-${UUID.randomUUID()}"
            val clip = ClipData.newUri(contentResolver, owner, uri)
            // Serialize publication with lifecycle reconciliation on the main looper.
            // rememberCoroutineScope may inherit
            // Compose's test dispatcher after the IO hop, so make the platform boundary
            // explicit instead of relying on the caller's dispatcher.
            withContext(Dispatchers.Main.immediate) { sensitiveClipboard.publish(clip) }
            val appContext=applicationContext
            Handler(Looper.getMainLooper()).postDelayed({
                QrImageTransfer.discard(appContext, uri)
            }, 30000)
        } catch (e: Exception) { QrImageTransfer.discard(this, uri); throw e }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable private fun App() {
        val ui by model.state.collectAsStateWithLifecycle()
        val accountUi by model.accounts.state.collectAsStateWithLifecycle()
        val recoveryUi by model.cloudRecovery.state.collectAsStateWithLifecycle()
        var page by remember { mutableStateOf("home") }
        var detailId by remember { mutableStateOf("") }
        var query by remember { mutableStateOf("") }
        var group by remember { mutableStateOf("all") }
        var addMenu by remember { mutableStateOf(false) }
        var transfer by remember { mutableStateOf<String?>(null) }
        var editGroupId by remember { mutableStateOf<String?>(null) }
        var groupsFrom by remember { mutableStateOf("home") }
        val snackbar = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        var copyNoticeJob by remember { mutableStateOf<Job?>(null) }
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(page, transfer != null) {
            focus.clearFocus()
            keyboard?.hide()
        }
        LaunchedEffect(ui.locked) { if (ui.locked) {
            copyNoticeJob?.cancel(); copyNoticeJob = null
            snackbar.currentSnackbarData?.dismiss()
            transfer = null; page = "home"; addMenu = false
        } }
        LaunchedEffect(ui.groups) {
            if (group !in listOf("all", "ungrouped") && ui.groups.none { it.id == group }) group = "all"
        }
        LaunchedEffect(ui.locked, ui.documentAction) {
            if (!ui.locked && ui.documentAction != null) { page = ui.documentAction!!; model.consumeDocumentAction() }
        }
        LaunchedEffect(ui.importRows) { if (ui.importRows != null && page == "scan") page = "importReview" }
        LaunchedEffect(ui.undoOperation, page, ui.locked) {
            val operation = ui.undoOperation
            if (!ui.locked && page == "home" && operation != null) {
                // Informational copies must never queue ahead of a time-limited undo action.
                copyNoticeJob?.cancel(); copyNoticeJob = null
                snackbar.currentSnackbarData?.dismiss()
                try {
                    val result = withTimeoutOrNull(ui.undoRemainingMillis) {
                        snackbar.showSnackbar("已删除令牌", "撤销", duration = SnackbarDuration.Indefinite)
                    }
                    if (result == SnackbarResult.ActionPerformed) model.undo(operation) {}
                } finally { snackbar.currentSnackbarData?.dismiss() }
            }
        }
        BackHandler(page != "home") {
            if (page == "account") model.accounts.cancel()
            if (page == "restore") model.cancelRestore()
            if (page in listOf("scan", "importReview")) model.cancelImport()
            page = when (page) {
                "groups" -> groupsFrom
                "groupEdit" -> "groups"
                "groupDelete" -> "groupEdit"
                "about", "backup", "restore", "migrate", "account" -> "settings"
                "scan", "importReview" -> if (ui.importGoogle) "migrate" else "home"
                else -> "home"
            }
        }
        BackHandler(ui.recoveringKey) { model.leaveKeyRecovery() }

        fun open(target: String) { model.unlock(this@MainActivity) { if (target == "groups") groupsFrom = page; page = target } }
        fun delete(id: String) {
            model.delete(id) { page = "home" }
        }

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                if (ui.recoveringKey && ui.recoveringCloud) {
                    CloudRecoveryScreen(model.cloudRecovery, recoveryUi, ui.busy, ui.recoveryNeedsScreenLock,
                        configureScreenLock = {
                            runCatching { startActivity(android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)) }
                                .onFailure { model.error("无法打开系统设置，请在手机设置中设置锁屏密码后返回") }
                        }, back = model::leaveKeyRecovery, restore = { model.recoverCloudKey(this@MainActivity, ::restartAfterRecovery) })
                } else if (ui.recoveringKey) {
                    BackupRestoreScreen(ui.restoreFileSelected, ui.restoreRows, ui.busy,
                        back = model::leaveKeyRecovery,
                        choose = { runCatching { chooseBackup.launch(arrayOf("application/octet-stream", "application/*")) }
                            .onFailure { model.error("无法打开系统文件选择器") } },
                        decrypt = model::decryptRestore,
                        restore = { model.recoverDeviceKey(this@MainActivity, it, ::restartAfterRecovery) },
                        replacingUnavailableVault = true,
                        needsScreenLock = ui.recoveryNeedsScreenLock,
                        configureScreenLock = {
                            runCatching { startActivity(android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)) }
                                .onFailure { model.error("无法打开系统设置，请在手机设置中设置锁屏密码后返回") }
                        })
                } else if (ui.locked) {
                    Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Outlined.Lock, null, Modifier.size(36.dp))
                        Spacer(Modifier.height(24.dp)); Text("解锁 Xallor", fontSize = 24.sp)
                        Spacer(Modifier.height(24.dp))
                        Button(onClick = { model.unlock(this@MainActivity) }, enabled = !ui.busy) { Text("解锁") }
                        if (ui.recoveryAvailable) {
                            TextButton(onClick = model::beginCloudRecovery, enabled = !ui.busy) { Text("从云端恢复") }
                            TextButton(onClick = model::beginKeyRecovery, enabled = !ui.busy) { Text("从备份恢复") }
                        }
                    }
                } else when (page) {
                    "home" -> Column(Modifier.fillMaxSize()) {
                        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 14.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Image(painterResource(R.drawable.ic_xallor), null, Modifier.size(30.dp))
                            Spacer(Modifier.width(9.dp)); Text("Xallor", fontSize = 24.sp, fontWeight = FontWeight.Medium)
                            Text(" 2FA", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Box {
                                IconButton(onClick = { addMenu = true }) { Icon(Icons.Outlined.Add, "添加令牌") }
                                DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                                    DropdownMenuItem(text = { Text("扫码") }, leadingIcon = { Icon(Icons.Outlined.QrCodeScanner, null) }, onClick = {
                                        addMenu = false; model.unlock(this@MainActivity) { model.beginImport(false); page = "scan" }
                                    })
                                    DropdownMenuItem(text = { Text("手动输入") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) }, onClick = { addMenu = false; open("add") })
                                    DropdownMenuItem(text = { Text("粘贴 URI") }, leadingIcon = { Icon(Icons.Outlined.Link, null) }, onClick = { addMenu = false; open("uri") })
                                }
                            }
                        }
                        Field("搜索账号", query, { query = it.take(256) }, Modifier.padding(horizontal = 24.dp), label = false, leading = { Icon(Icons.Outlined.Search, null) })
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                                (listOf("all" to "全部") + ui.groups.map { it.id to it.name } + listOf("ungrouped" to "未分组")).forEach { (id, name) ->
                                    TextButton(onClick = { group = id }, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.semantics { selected = group == id }) {
                                        Text(name, fontWeight = if (group == id) FontWeight.Bold else FontWeight.Normal,
                                            color = if (group == id) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            IconButton(onClick = { open("groups") }) { Icon(Icons.Outlined.Tune, "管理分组") }
                        }
                        // Search metadata changes with a vault revision, not each countdown tick.
                        val ranked = remember(query, group, ui.revision) {
                            val search = TokenSearch(query)
                            ui.tokens.filter { group == "all" || (group == "ungrouped" && it.groupId == null) || group == it.groupId }
                                .mapNotNull { row -> search.rank(row.issuer, row.originalAccount, row.account,row.automaticAccount)?.let { row.id to it } }
                                .sortedBy { it.second }
                        }
                        val byId = ui.tokens.associateBy { it.id }
                        val filtered = ranked.mapNotNull { byId[it.first] }
                        if (ranked.any { it.second == 2 }) Text("含近似匹配", Modifier.padding(horizontal = 24.dp, vertical = 4.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (filtered.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text(if (ui.tokens.isEmpty()) "暂无令牌" else "没有匹配的令牌", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else key(query, group) {
                            // A new result set starts at its highest-ranked row. Countdown
                            // ticks and vault refreshes keep the current list/scroll state.
                            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, bottom = 100.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(filtered, key = { it.id }) { token ->
                                    TokenCard(token, edit = { detailId = token.id; page = "detail" }, remove = { delete(token.id) }, copy = {
                                        model.codeForCopy(token.id)?.let { current ->
                                            if(!copyText(current)) return@let
                                            copyNoticeJob?.cancel(); copyNoticeJob = null
                                            if (model.state.value.undoOperation == null) {
                                                copyNoticeJob = scope.launch { snackbar.showSnackbar("已复制", duration = SnackbarDuration.Short) }
                                            }
                                        }
                                    })
                                }
                            }
                        }
                    }
                    "add", "uri" -> Column(Modifier.fillMaxSize()) {
                        PageHeader("添加令牌", back = { page = "home" })
                        AddTokenForm(page == "uri",ui.busy,
                            saveUri={uri->model.add(uri) {page="home"}},
                            saveManual={issuer,account,secret,algorithm,digits,period,iconId->
                                model.addManual(issuer,account,secret,algorithm,digits,period,iconId) {page="home"}
                            })
                    }
                    "detail" -> model.token(detailId)?.let { token ->
                        Detail(token, model.displayAccount(detailId) ?: token.displayAccount, ui.groups, ui.busy, { page = "home" }, { transfer = model.uri(detailId) },
                            { issuer, alias, groupId, iconId -> model.edit(detailId, issuer, alias, groupId, iconId) { page = "home" } }, { delete(detailId) })
                    }
                    "settings" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 100.dp)) {
                        PageHeader("设置")
                        AccountEntry(accountUi) { open("account") }
                        Section("令牌管理") {
                            SettingRow("分组管理", { open("groups") })
                            SettingRow("从 Google Authenticator 迁入", { open("migrate") })
                        }
                        Section("备份") {
                            SettingRow("导出加密备份", { open("backup") })
                            SettingRow("从备份恢复", { open("restore") })
                        }
                        Section("安全") {
                            Row(Modifier.padding(horizontal = 18.dp, vertical = 8.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("应用锁", Modifier.weight(1f))
                                Switch(ui.appLock, { model.setLock(this@MainActivity, it) }, enabled = !ui.busy, modifier = Modifier.semantics { contentDescription = "应用锁" })
                            }
                        }
                        Section("关于应用") { SettingRow("Xallor 2FA", { page = "about" }) }
                    }
                    "account" -> AccountScreen(model.accounts,accountUi,{ model.accounts.leaveScreen(); page="settings" },::copyText)
                    "migrate" -> MigrationIntro(back = { model.cancelImport(); page = "settings" }, start = { model.beginImport(true); page = "scan" })
                    "scan" -> ScanScreen(ui.importGoogle, ui.importReceived, ui.importExpected, ui.busy || ui.error != null, ::requestCameraPermission,
                        back = { model.cancelImport(); page = if (ui.importGoogle) "migrate" else "home" },
                        manual = { model.cancelImport(); page = "add" }, scanned = { model.acceptScan(it, ui.importGeneration) })
                    "importReview" -> ImportReviewScreen(ui.importRows.orEmpty(), ui.importSkipReasons, ui.busy,
                        back = { model.cancelImport(); page = if (ui.importGoogle) "migrate" else "home" },
                        confirm = { model.confirmImport(it) { page = "home" } })
                    "groups" -> GroupListScreen(ui.groups, ui.tokens.groupingBy { it.groupId }.eachCount(), ui.busy,
                        back = { page = groupsFrom }, create = { editGroupId = null; page = "groupEdit" }, edit = { editGroupId = it; page = "groupEdit" })
                    "groupEdit" -> GroupEditorScreen(ui.groups.find { it.id == editGroupId }, ui.groups, ui.busy,
                        back = { page = "groups" }, save = { name -> model.saveGroup(editGroupId, name) { page = "groups" } }, delete = { page = "groupDelete" })
                    "groupDelete" -> ui.groups.find { it.id == editGroupId }?.let { selected ->
                        GroupDeleteScreen(selected, ui.tokens.count { it.groupId == selected.id }, ui.busy,
                            back = { page = "groupEdit" }, delete = { model.deleteGroup(selected.id) { editGroupId = null; page = "groups" } })
                    }
                    "backup" -> BackupExportScreen(ui.busy, { page = "settings" }) { password ->
                        model.prepareBackup(this@MainActivity, password) {
                            runCatching { createBackup.launch("Xallor-${java.time.LocalDate.now()}-${UUID.randomUUID().toString().take(8)}.xallor") }
                                .onFailure { model.finishBackup(null); model.error("无法打开系统文件选择器") }
                        }
                    }
                    "restore" -> BackupRestoreScreen(ui.restoreFileSelected, ui.restoreRows, ui.busy,
                        back = { model.cancelRestore(); page = "settings" },
                        choose = { runCatching { chooseBackup.launch(arrayOf("application/octet-stream", "application/*")) }.onFailure { model.error("无法打开系统文件选择器") } },
                        decrypt = model::decryptRestore,
                        restore = { selected -> model.confirmRestore(selected) { page = "home" } })
                    "about" -> com.xallor.app.about.AboutScreen(this@MainActivity) { page = "settings" }
                }
                if (!ui.locked && page in listOf("home", "settings")) Surface(Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), shape = RoundedCornerShape(40.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
                        NavButton("令牌", Icons.Outlined.Key, page == "home") { page = "home" }
                        NavButton("设置", Icons.Outlined.Settings, page == "settings") { page = "settings" }
                    }
                }
                if (!ui.locked && page == "home") {
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 76.dp, start = 16.dp, end = 16.dp))
                }
                if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
            }
        }
        ui.error?.let { message -> AlertDialog(onDismissRequest = { model.error(null) }, title = { Text("未完成") }, text = { Text(message) }, confirmButton = { TextButton(onClick = { model.error(null) }) { Text("知道了") } }) }
        ui.notice?.let { message -> AlertDialog(onDismissRequest = model::clearNotice, text = { Text(message) }, confirmButton = { TextButton(onClick = model::clearNotice) { Text("完成") } }) }
        transfer?.let { uri ->
            var copied by remember(uri) { mutableStateOf(false) }
            var imageCopied by remember(uri) { mutableStateOf(false) }
            ModalBottomSheet(onDismissRequest = { transfer = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                Column(Modifier.padding(24.dp).fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("迁移此账号", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(20.dp))
                    val bitmap = remember(uri) { qr(uri) }
                    Image(bitmap.asImageBitmap(), "账号迁移二维码", Modifier.size(240.dp).clip(RoundedCornerShape(16.dp)).clickable {
                        scope.launch { runCatching { copyQrImage(bitmap) }.onSuccess { imageCopied = true }.onFailure {
                            // Never log the exception message: provider failures can contain a sensitive URI.
                            android.util.Log.w("XallorClipboard", "QR copy failed: type=${it.javaClass.simpleName}, main=${Looper.myLooper() == Looper.getMainLooper()}, frame=${it.stackTrace.firstOrNull()}")
                            model.error("无法复制二维码图片")
                        } }
                    })
                    Spacer(Modifier.height(12.dp))
                    Text(if (imageCopied) "已复制二维码图片" else "点击二维码复制图片", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(20.dp))
                    Surface(onClick = { copied = copyText(uri) }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
                        Column(Modifier.padding(16.dp)) {
                            Row { Text("URI", Modifier.weight(1f)); Text(if (copied) "已复制" else "复制", color = MaterialTheme.colorScheme.primary) }
                            Spacer(Modifier.height(10.dp)); Text(uri, fontSize = 12.sp)
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable internal fun XallorTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Color(0xFF79B8FF), onPrimary = Color(0xFF10263D), background = Color(0xFF141715), surface = Color(0xFF222724))
        else lightColorScheme(primary = Color(0xFF0969DA), background = Color(0xFFF1F2F3), surface = Color.White, onSurface = Color(0xFF222724)), content = content)
}

@Composable internal fun PageHeader(title: String, back: (() -> Unit)? = null, action: @Composable (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(start = if (back == null) 24.dp else 8.dp, end = 12.dp, top = 12.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        back?.let { IconButton(onClick = it) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } }
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, modifier = Modifier.weight(1f)); action?.invoke()
    }
}

@Composable internal fun Field(name: String, value: String, update: (String) -> Unit, modifier: Modifier = Modifier, label: Boolean = true, leading: @Composable (() -> Unit)? = null, sensitive: Boolean = false) {
    Column(modifier.fillMaxWidth()) {
        if (label) { Text(name, fontSize = 14.sp); Spacer(Modifier.height(8.dp)) }
        com.xallor.app.input.SensitiveInput(sensitive) {
        TextField(value, update, Modifier.fillMaxWidth().semantics { contentDescription = name }, placeholder = { if (!label) Text(name) }, singleLine = true,
            leadingIcon = leading, shape = RoundedCornerShape(13.dp), colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surface, unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
        }
    }
}

@Composable private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
        if (title.isNotBlank()) { Text(title, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp); Spacer(Modifier.height(10.dp)) }
        Surface(shape = RoundedCornerShape(16.dp)) { Column(content = content) }
    }
}

@Composable private fun SettingRow(title: String, click: () -> Unit, value: String? = null) {
    Row(Modifier.fillMaxWidth().clickable(onClick = click).padding(18.dp).heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f)); if (value != null) Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        else Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun NavButton(label: String, icon: ImageVector, isSelected: Boolean, action: () -> Unit) {
    TextButton(onClick = action, modifier = Modifier.heightIn(min = 48.dp).semantics { selected = isSelected; role = Role.Tab }, contentPadding = PaddingValues(horizontal = 20.dp)) {
        val color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        Icon(icon, null, Modifier.size(18.dp), tint = color); Spacer(Modifier.width(8.dp)); Text(label, color = color)
    }
}

@Composable private fun Detail(token: TokenEntry, displayAccount: String, groups: List<TokenGroup>, busy: Boolean, back: () -> Unit, qr: () -> Unit, save: (String, String, String?, String?) -> Unit, remove: () -> Unit) {
    var issuer by remember(token.id) { mutableStateOf(token.issuer) }; var account by remember(token.id) { mutableStateOf(displayAccount) }
    var iconId by remember(token.id) { mutableStateOf(token.iconId) }
    var accountEdited by remember(token.id) { mutableStateOf(false) }
    var groupId by remember(token.id) { mutableStateOf(token.groupId) }; var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("账号详情", back) { IconButton(onClick = qr) { Icon(Icons.Outlined.QrCode2, "迁移此账号") } }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) { ServiceBrand(issuer, iconId); Spacer(Modifier.width(14.dp)); Column { Text(token.issuer, fontSize = 20.sp, fontWeight = FontWeight.SemiBold); Text(displayAccount, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            Column { Text("分组", fontSize = 14.sp); Spacer(Modifier.height(8.dp)); Box {
                Surface(onClick = { menu = true }, shape = RoundedCornerShape(13.dp)) { Row(Modifier.fillMaxWidth().padding(18.dp)) { Text(groups.find { it.id == groupId }?.name ?: "未分组", Modifier.weight(1f)); Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp)) } }
                DropdownMenu(menu, { menu = false }) { (listOf(null to "未分组") + groups.map { it.id to it.name }).forEach { (id, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { groupId = id; menu = false }) } }
            } }
            Field("服务名称", issuer, { issuer = it }); Field("账号名称", account, { account = it; accountEdited=true })
            IconChoice(issuer, iconId, !busy) { iconId = it }
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(remove, Modifier.weight(1f).fillMaxHeight().heightIn(min = 52.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.error), shape = RoundedCornerShape(13.dp), enabled = !busy) { Text("删除账号") }
                Button({ save(issuer, if(accountEdited) account else token.accountAlias.orEmpty(), groupId, iconId) }, Modifier.weight(1f).fillMaxHeight().heightIn(min = 52.dp), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp), shape = RoundedCornerShape(13.dp), enabled = !busy) { Text("保存更改") }
            }
            Text("TOTP · ${token.parameters.algorithm} · ${token.parameters.digits} 位 / ${token.parameters.periodSeconds} 秒", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun qr(uri: String): Bitmap {
    val matrix = MultiFormatWriter().encode(uri, BarcodeFormat.QR_CODE, 720, 720, mapOf(EncodeHintType.MARGIN to 4))
    val pixels = IntArray(720 * 720) { i -> if (matrix[i % 720, i / 720]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(pixels, 720, 720, Bitmap.Config.ARGB_8888)
}
