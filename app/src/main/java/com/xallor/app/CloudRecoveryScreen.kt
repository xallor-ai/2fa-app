package com.xallor.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xallor.app.account.*
import com.xallor.app.brands.ServiceBrand

@Composable internal fun CloudRecoveryScreen(controller: CloudRecoveryController, ui: CloudRecoveryUiState,
    submitting: Boolean, needsScreenLock: Boolean, configureScreenLock: () -> Unit, back: () -> Unit, restore: () -> Unit) {
    val busy = submitting || ui.busy
    Column(Modifier.fillMaxSize()) {
        PageHeader("从云端恢复", back)
        if (needsScreenLock) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Text("先设置手机锁屏", style = MaterialTheme.typography.titleLarge)
                Text("应用锁已开启。设置手机锁屏密码后返回，继续恢复令牌。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                RecoveryButton("设置手机锁屏", !busy, configureScreenLock)
            }
            return@Column
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp))
        ui.error?.let { Text(it, Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error, fontSize = 14.sp) }
        if (ui.step == RecoveryStep.PREVIEW) {
            Text("${ui.rows.size} 个令牌", Modifier.padding(horizontal = 24.dp, vertical = 12.dp), style = MaterialTheme.typography.titleMedium)
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(ui.rows, key = { it.id }) { row ->
                    Surface(shape = RoundedCornerShape(16.dp)) {
                        Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            ServiceBrand(row.issuer, iconId = row.icon)
                            Column(Modifier.weight(1f)) {
                                Text(row.issuer.ifBlank { "令牌" }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(row.account, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                item {
                    Surface(shape = RoundedCornerShape(16.dp)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("账号同步", Modifier.weight(1f))
                            Switch(ui.syncEnabled, controller::setSync, enabled = !busy,
                                modifier = Modifier.semantics { contentDescription = "恢复后账号同步" })
                        }
                    }
                }
                item { Text("恢复到新的本地保险库，原有数据保留。", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Box(Modifier.padding(24.dp)) { RecoveryButton("恢复令牌", !busy && ui.rows.isNotEmpty(), restore) }
        } else key(ui.epoch, ui.step) {
            Column(Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                var email by remember { mutableStateOf("") }
                var secret by remember { mutableStateOf("") }
                var code by remember { mutableStateOf("") }
                var recoveryKey by remember { mutableStateOf(false) }
                if (ui.step != RecoveryStep.UNLOCK) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((label, step) in listOf("密码登录" to RecoveryStep.PASSWORD, "验证码登录" to RecoveryStep.EMAIL)) {
                            TextButton(onClick = { controller.navigate(step) }, enabled = !busy) {
                                Text(label, color = if (ui.step == step) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    AccountField("邮箱", email, { email = it.take(320) }, enabled = !busy, keyboard = KeyboardType.Email)
                }
                when (ui.step) {
                    RecoveryStep.PASSWORD -> {
                        AccountField("密码", secret, { secret = it.take(1024) }, secret = true, enabled = !busy)
                        RecoveryButton("读取云端令牌", !busy && email.isNotBlank() && secret.isNotEmpty()) {
                            val chars = secret.toCharArray(); secret = ""; controller.password(email, chars)
                        }
                    }
                    RecoveryStep.EMAIL -> {
                        AccountField("邮箱验证码", code, { code = it.filter { c -> c in '0'..'9' }.take(6) }, enabled = !busy,
                            keyboard = KeyboardType.NumberPassword, sensitive = true)
                        TextButton(onClick = { code = ""; controller.sendCode(email) }, enabled = !busy && email.isNotBlank()) {
                            Text(if (ui.codeSent) "重新发送验证码" else "发送验证码")
                        }
                        RecoveryButton("验证邮箱", !busy && ui.codeSent && code.length == 6) {
                            val submitted = code; code = ""; controller.verifyCode(email, submitted)
                        }
                    }
                    RecoveryStep.UNLOCK -> {
                        Text("邮箱已验证。使用密码或恢复密钥解密云端数据。", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AccountField(if (recoveryKey) "恢复密钥" else "密码", secret, { secret = it.take(1024) }, secret = true, enabled = !busy)
                        RecoveryButton("读取云端令牌", !busy && secret.isNotBlank()) {
                            val chars = (if (recoveryKey) secret.trim() else secret).toCharArray()
                            secret = ""; controller.decrypt(chars, recoveryKey)
                        }
                        TextButton(onClick = { recoveryKey = !recoveryKey; secret = "" }, enabled = !busy) {
                            Text(if (recoveryKey) "使用密码" else "使用恢复密钥")
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
}

@Composable private fun RecoveryButton(label: String, enabled: Boolean, action: () -> Unit) {
    Button(action, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(13.dp)) { Text(label) }
}
