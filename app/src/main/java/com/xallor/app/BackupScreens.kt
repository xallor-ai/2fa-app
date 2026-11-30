package com.xallor.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xallor.app.backup.RestoreRow

@Composable internal fun PasswordField(label: String, value: String, change: (String) -> Unit) {
    Column {
        Text(label, fontSize = 14.sp)
        Spacer(Modifier.height(8.dp))
        com.xallor.app.input.SensitiveInput {
        TextField(value, { if (it.length <= 1024) change(it) }, Modifier.fillMaxWidth().semantics { contentDescription = label },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), shape = RoundedCornerShape(13.dp),
            colors = TextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
        }
    }
}

@Composable internal fun BackupExportScreen(busy: Boolean, back: () -> Unit, export: (CharArray) -> Unit) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        PageHeader("导出加密备份", back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            PasswordField("备份密码", password) { password = it }
            PasswordField("确认密码", confirmation) { confirmation = it }
            Text("至少 12 个字符，恢复时需要此密码。", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            Button(onClick = {
                val chars = password.toCharArray(); password = ""; confirmation = ""
                // Editing has ended before launching system authentication/SAF.
                // Do not restore a password input session when the picker returns.
                focus.clearFocus()
                keyboard?.hide()
                export(chars)
            },
                enabled = !busy && password.length >= 12 && password == confirmation,
                modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(13.dp)) { Text("选择保存位置") }
        }
    }
}

@Composable internal fun BackupRestoreScreen(fileSelected: Boolean, rows: List<RestoreRow>?, busy: Boolean,
    back: () -> Unit, choose: () -> Unit, decrypt: (CharArray) -> Unit, restore: (Set<String>) -> Unit,
    replacingUnavailableVault: Boolean = false,
    needsScreenLock: Boolean = false, configureScreenLock: () -> Unit = {}) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun endEditing() { focus.clearFocus(); keyboard?.hide() }
    var password by remember(fileSelected) { mutableStateOf("") }
    var selected by remember(rows) { mutableStateOf(rows.orEmpty().filterNot { it.duplicate }.map { it.id }.toSet()) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("从备份恢复", back)
        if (needsScreenLock) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Text("先设置手机锁屏", style = MaterialTheme.typography.titleLarge)
                Text("应用锁已开启。设置手机锁屏密码后返回，继续恢复令牌。原有数据会保留。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(configureScreenLock, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    shape = RoundedCornerShape(13.dp)) { Text("设置手机锁屏") }
            }
            return@Column
        }
        if (replacingUnavailableVault) Text(
            "恢复到新的本地保险库，旧数据保留。账号需重新登录。开启应用锁时，系统将分别验证创建和读取新密钥。",
            Modifier.padding(horizontal = 24.dp, vertical = 12.dp), fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (rows == null) Column(Modifier.padding(horizontal = 24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            OutlinedButton(choose, enabled = !busy, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(13.dp)) {
                Text(if (fileSelected) "重新选择文件" else "选择备份文件")
            }
            if (fileSelected) {
                PasswordField("备份密码", password) { password = it }
                Button({ val chars = password.toCharArray(); password = ""; endEditing(); decrypt(chars) }, enabled = password.isNotEmpty() && !busy,
                    modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(13.dp)) { Text("查看备份") }
            }
        } else {
            Text("可恢复 ${rows.count { !it.duplicate }} · 已存在 ${rows.count { it.duplicate }}", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(rows, key = { it.id }) { row ->
                    Surface(shape = RoundedCornerShape(16.dp)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(row.id in selected, { checked -> selected = if (checked) selected + row.id else selected - row.id }, enabled = !row.duplicate && !busy,
                                modifier = Modifier.semantics { contentDescription = "恢复 ${row.issuer} ${row.account}" })
                            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                Text(row.issuer.ifBlank { "令牌" }); Text(row.account, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (row.duplicate) Text("已存在", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Button({ endEditing(); restore(selected) }, enabled = !busy && selected.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().padding(24.dp).height(52.dp), shape = RoundedCornerShape(13.dp)) { Text("恢复所选令牌") }
        }
    }
}
