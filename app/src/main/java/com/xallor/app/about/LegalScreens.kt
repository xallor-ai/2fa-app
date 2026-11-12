package com.xallor.app.about

import android.content.res.AssetManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xallor.app.BuildConfig
import com.xallor.app.PageHeader
import com.xallor.app.Field
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable internal fun PrivacyScreen(back: () -> Unit) {
    val sections = buildList {
        add("本机保险库" to "令牌密钥、账号名称、分组和别名在本机加密保存。验证码由设备本地计算，查看和取码不需要访问对应平台。系统应用锁开启时，离开后再次进入需要系统认证。")
        add("账号与同步" to "登录为可选。账号服务会接收邮箱、昵称、认证材料、会话信息和加密的保险库数据，不接收令牌密钥或保险库解密根钥的明文。服务可见请求的来源网络地址、时间及密文大小。邮箱服务用于投递登录或注册验证码。")
        add("关闭同步与删除" to "关闭账号同步会停止自动同步，保留已有云端副本；主动查看或管理云端副本仍会联网。退出登录保留本机令牌，卸载应用不会自动删除云端资料。清除云端副本不会同时删除账号资料或运维备份。当前版本尚无账号注销入口，可联系作者咨询数据处理。")
        add("换机与恢复" to "邮箱验证证明账号身份，不能单独解密保险库。换机恢复还需要原密码或恢复密钥；这些材料全部丢失时，不能通过邮件恢复原令牌。请妥善保管独立加密备份。")
        if (BuildConfig.PROFILE_EXTENSIONS) add("平台资料更新" to "登录、解锁并允许账号同步时，可选资料扩展可能向 GitHub 查询公开用户名或用户 ID，以更新显示名称。GitHub 会看到请求及来源网络地址；请求不包含令牌密钥、验证码或保险库内容。关闭同步会停止该扩展的自动网络请求。服务图标随应用内置。")
        add("相机与系统认证" to "相机仅用于本机解析二维码，不上传相机画面。指纹、面容或设备凭据由 Android 系统验证，应用不读取生物识别原始数据。应用没有请求通讯录或位置权限。")
        add("剪贴板、备份与相册" to "主动复制验证码、URI、恢复密钥或令牌二维码时，内容会进入系统剪贴板；应用尝试在 30 秒后清理自己写入的内容，进程终止或系统限制可能影响清理。返回应用时会再次检查可识别的过期项；本机仅另存随机归属标识，不保存复制内容。令牌二维码复制会产生临时图片。导出的加密备份保存在你选择的位置。社区二维码保存到系统相册，不含令牌密钥；相册文件和已导出的备份由你管理。")
        add("外部应用与联系" to "打开评价、社区链接或发送邮件时，将交给系统中的相应应用处理，适用其数据处理规则。应用未集成广告、行为分析或自动崩溃上传服务。联系邮箱：support@xallor.com。请勿通过邮件发送令牌密钥、恢复密钥或密码。")
        add("当前版本说明" to "本页说明当前开发版本的数据处理方式。公开服务尚未部署；正式运营主体、部署地区、服务商及数据保留期限须在上线前另行明确。")
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("隐私说明", back)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(sections, key = { it.first }) { (title, text) ->
                Surface(shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(18.dp)) {
                        Text(title, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(10.dp))
                        SelectionContainer { Text(text, fontSize = 14.sp, lineHeight = 23.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
}

@Composable internal fun LicensesScreen(assets: AssetManager, back: () -> Unit) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val result by produceState<Result<List<ComponentNotice>>?>(null, assets) {
        value = withContext(Dispatchers.IO) { runCatching { assets.noticeIndex() } }
    }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    // Clear the prior field's focus when the detail/list transition is committed.
    LaunchedEffect(selected) {
        focus.clearFocus()
        keyboard?.hide()
    }
    val component = result?.getOrNull()?.find { it.coordinate == selected }
    val goBack = { if (selected != null) selected = null else back() }
    BackHandler(onBack = goBack)
    Column(Modifier.fillMaxSize()) {
        PageHeader(if (component != null) "许可详情" else "开源许可", goBack)
        if (result == null) CircularProgressIndicator(Modifier.padding(24.dp))
        else if (result!!.isFailure) Text("许可信息暂不可用", Modifier.padding(24.dp))
        else if (component == null) {
            Field("搜索组件", search, { search = it.take(256) }, Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                label = false, leading = { Icon(Icons.Outlined.Search, null) })
            val matches = result!!.getOrThrow().filter { it.coordinate.contains(search, true) || it.name.contains(search, true) }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (matches.isEmpty()) item { Text("没有匹配的组件", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(matches, key = { it.coordinate }) { notice ->
                    Surface(shape = RoundedCornerShape(14.dp)) {
                        Column(Modifier.fillMaxWidth().clickable { selected = notice.coordinate }.padding(16.dp)) {
                            Text(notice.name, fontWeight = FontWeight.Medium)
                            Text(notice.coordinate, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(notice.license, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        } else {
            val texts by produceState<Result<List<Pair<NoticeDocument, String>>>?>(null, component.coordinate) {
                value = withContext(Dispatchers.IO) { runCatching { component.documents.map { it to assets.noticeText(it) } } }
            }
            when {
                texts == null -> CircularProgressIndicator(Modifier.padding(24.dp))
                texts!!.isFailure -> Text("许可正文暂不可用", Modifier.padding(24.dp))
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    item { Text(component.coordinate, fontWeight = FontWeight.Medium) }
                    items(texts!!.getOrThrow(), key = { it.first.id }) { (document, text) ->
                        Column {
                            Text(document.label, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(10.dp))
                            SelectionContainer { Text(text, fontSize = 13.sp, lineHeight = 20.sp) }
                        }
                    }
                }
            }
        }
    }
}
