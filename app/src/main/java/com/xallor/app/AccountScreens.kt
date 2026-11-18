package com.xallor.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xallor.app.brands.IconChoice
import com.xallor.app.brands.ServiceBrand
import com.xallor.app.account.AccountController
import com.xallor.app.account.AccountUiState
import com.xallor.app.account.CloudRow
import com.xallor.protocol.EmailPurpose

@Composable internal fun AccountEntry(ui: AccountUiState, open: ()->Unit) {
    Column(Modifier.padding(horizontal=24.dp,vertical=12.dp)) {
        Text("账号",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        Surface(shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth().clickable(onClick=open)) {
            Row(Modifier.padding(18.dp).heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                Surface(shape=CircleShape,color=MaterialTheme.colorScheme.primary.copy(alpha=.08f)) {
                    Icon(Icons.Outlined.Person,null,Modifier.padding(10.dp).size(24.dp),tint=MaterialTheme.colorScheme.primary)
                }
                Text(ui.info?.nickname ?: "未登录",Modifier.weight(1f))
                if(ui.info==null) TextButton(onClick=open) { Text("登录/注册") }
                else Icon(Icons.Outlined.ChevronRight,"账号详情",Modifier.size(20.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable internal fun AccountScreen(controller: AccountController,ui: AccountUiState,back: ()->Unit,copy: (String)->Boolean) {
    fun goBack() {
        if(ui.busy) { controller.cancel(); back() }
        else when(ui.route) {
            "register" -> controller.navigate("login")
            "nickname","password","recovery","conflicts","cloud","syncReset" -> controller.navigate("account")
            else -> back()
        }
    }
    BackHandler { goBack() }
    val title=when(ui.route) {
        "register" -> "创建账号"; "unlock" -> "解锁云端数据"; "recovery" -> "恢复密钥"
        "nickname" -> "昵称"; "password" -> "修改密码"; "account" -> "账号"; "conflicts" -> "同步冲突"; "cloud" -> "云端副本"; "syncReset" -> "恢复同步"; else -> "登录 Xallor"
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader(title,::goBack)
        if(ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal=24.dp))
        if(ui.route=="conflicts") ConflictScreen(controller,ui,Modifier.weight(1f))
        else if(ui.route=="cloud") CloudScreen(controller,ui,Modifier.weight(1f))
        else Column(Modifier.weight(1f).imePadding().verticalScroll(rememberScrollState()).padding(24.dp),verticalArrangement=Arrangement.spacedBy(20.dp)) {
            ui.error?.let { Text(it,color=MaterialTheme.colorScheme.error,fontSize=14.sp,modifier=Modifier.semantics { liveRegion=LiveRegionMode.Polite }) }
            if(!ui.ready) {
                if(!ui.busy) Text("请返回后重新解锁应用",color=MaterialTheme.colorScheme.onSurfaceVariant)
            } else key(ui.route) {
                when(ui.route) {
                    "account" -> AccountDetails(controller,ui,back)
                    "syncReset" -> {
                        Text("本地令牌会保留。确认后开启账号同步，与当前云端数据合并。",fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        AccountButton("重新验证身份",!ui.busy) { controller.navigate("login") }
                        ui.resetPreview?.let { shown ->
                            AccountButton("确认恢复同步",!ui.busy) { controller.confirmReset(shown) }
                        }
                        TextButton(onClick=controller::loadReset,enabled=!ui.busy) { Text("重新加载云端状态") }
                    }
                    "nickname" -> {
                        var value by remember { mutableStateOf(ui.info?.nickname.orEmpty()) }
                        AccountField("昵称",value,{value=it.take(64)},enabled=!ui.busy)
                        AccountButton("保存",!ui.busy && value.isNotBlank()) { controller.nickname(value) }
                    }
                    "password" -> {
                        var password by remember { mutableStateOf("") }
                        AccountField("新密码",password,{password=it.take(1024)},secret=true,enabled=!ui.busy)
                        Text("至少 12 个字符",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        AccountButton("保存密码",!ui.busy && password.isNotEmpty()) { val chars=password.toCharArray(); password=""; controller.changePassword(chars) }
                        TextButton(onClick={controller.navigate("login")},enabled=!ui.busy,modifier=Modifier.heightIn(min=48.dp)) { Text("重新验证身份") }
                    }
                    "unlock" -> {
                        var recovery by remember { mutableStateOf(false) }
                        var value by remember { mutableStateOf("") }
                        var help by remember { mutableStateOf(false) }
                        Text("登录已完成。使用密码或恢复密钥解开云端数据。",fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        AccountField(if(recovery) "恢复密钥" else "密码",value,{value=it.take(1024)},secret=true,enabled=!ui.busy)
                        AccountButton("解锁数据",!ui.busy && value.isNotBlank()) { val chars=value.trim().takeIf { recovery }?.toCharArray() ?: value.toCharArray(); value=""; controller.unlockRoot(chars,recovery) }
                        TextButton(onClick={recovery=!recovery; value=""},enabled=!ui.busy,modifier=Modifier.heightIn(min=48.dp)) { Text(if(recovery) "使用密码" else "使用恢复密钥") }
                        TextButton(onClick={help=true},enabled=!ui.busy,modifier=Modifier.heightIn(min=48.dp)) { Text("无法解锁？") }
                        if(help) AlertDialog(onDismissRequest={help=false},title={Text("无法解锁云端数据")},
                            text={Text("邮箱登录只能验证身份。请使用密码或恢复密钥解密，也可从已解锁的旧设备或独立加密备份恢复令牌。如果这些材料都已丢失，现有令牌无法恢复；需要到原网站通过其恢复流程重新绑定双重验证。")},
                            confirmButton={TextButton(onClick={help=false}) { Text("知道了") }})
                    }
                    "recovery" -> {
                        val characters=remember { controller.recoveryText() }
                        DisposableEffect(Unit) { onDispose { characters?.fill('\u0000') } }
                        var copied by remember { mutableStateOf(false) }
                        if(characters!=null) {
                            Text("妥善保存，换机或忘记密码时用于解密。",fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            Surface(shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth().clickable { copied=copy(String(characters)) }) {
                                Text(String(characters),Modifier.padding(20.dp),fontSize=16.sp)
                            }
                            TextButton(onClick={copied=copy(String(characters))},modifier=Modifier.heightIn(min=48.dp)) { Text(if(copied) "已复制" else "复制恢复密钥") }
                            AccountButton("完成",!ui.busy) { controller.navigate("account") }
                        } else Text("此设备没有保存恢复密钥，请使用你在创建账号时保存的副本。",color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> AccountLogin(controller,ui,ui.route=="register")
                }
            }
        }
    }
}

@Composable private fun ColumnScope.AccountLogin(controller: AccountController,ui: AccountUiState,register: Boolean) {
    var email by remember { mutableStateOf(ui.info?.email.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var nickname by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var byCode by remember { mutableStateOf(false) }
    if(!register) Row(horizontalArrangement=Arrangement.spacedBy(14.dp)) {
        for((title,selected) in listOf("密码登录" to !byCode,"验证码登录" to byCode)) TextButton(onClick={byCode=title=="验证码登录"; password=""; code=""},enabled=!ui.busy) {
            Text(title,fontSize=14.sp,fontWeight=if(selected) FontWeight.SemiBold else FontWeight.Normal,
                color=if(selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if(register) AccountField("昵称",nickname,{nickname=it.take(64)},enabled=!ui.busy)
    AccountField("邮箱",email,{email=it.take(320)},enabled=!ui.busy && ui.info==null,keyboard=KeyboardType.Email)
    if(register || byCode) {
        val purpose=if(register) EmailPurpose.REGISTER else EmailPurpose.LOGIN
        Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) { AccountField("验证码",code,{code=it.filter(Char::isDigit).take(6)},enabled=!ui.busy,keyboard=KeyboardType.Number,sensitive=true) }
            TextButton(onClick={controller.sendCode(email,purpose)},enabled=!ui.busy && email.isNotBlank(),modifier=Modifier.height(56.dp)) {
                Text(if(ui.codeSent && controller.hasCode(email,purpose)) "重新获取" else "获取验证码")
            }
        }
    }
    if(register || !byCode) AccountField("密码",password,{password=it.take(1024)},secret=true,enabled=!ui.busy)
    if(register) Text("密码至少 12 个字符",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
    SyncPreference(ui) { controller.sync(it) }
    AccountButton(if(register) "创建账号" else "登录",!ui.busy && email.isNotBlank() &&
        (if(register || byCode) code.length==6 else true) && (if(register || !byCode) password.isNotEmpty() else true)) {
        val chars=password.toCharArray(); password=""
        when { register -> controller.register(email,nickname,code,chars)
            byCode -> { chars.fill('\u0000'); controller.loginEmail(email,code) }
            else -> controller.loginPassword(email,chars) }
        code=""
    }
    if(!register && ui.info==null) TextButton(onClick={controller.navigate("register")},enabled=!ui.busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { Text("创建账号") }
}

@Composable private fun ColumnScope.AccountDetails(controller: AccountController,ui: AccountUiState,back: ()->Unit) {
    SyncPreference(ui) { controller.sync(it) }
    if(ui.syncStatus in setOf("reset","reauth")) Surface(shape=RoundedCornerShape(16.dp)) {
        AccountDetailRow("恢复同步",enabled=!ui.busy) { controller.openReset() }
    }
    if(ui.cloudPending!=null) Surface(shape=RoundedCornerShape(16.dp)) {
        AccountDetailRow("处理未确认的云端操作",enabled=!ui.busy) { controller.navigate("cloud") }
    }
    if(ui.syncStatus=="conflict" && ui.syncEnabled) Surface(shape=RoundedCornerShape(16.dp)) {
        AccountDetailRow("处理同步冲突",enabled=!ui.busy) { controller.openReview() }
    }
    Surface(shape=RoundedCornerShape(16.dp)) {
        AccountDetailRow("云端副本",if(ui.cloudLoaded) "${ui.cloud.size} 个令牌" else "查看",enabled=!ui.busy) { controller.navigate("cloud") }
    }
    Surface(shape=RoundedCornerShape(16.dp)) {
        Column {
            AccountDetailRow("昵称",ui.info?.nickname.orEmpty(),!ui.busy) { controller.navigate("nickname") }
            AccountDetailRow("邮箱",ui.info?.email.orEmpty(),false) { }
        }
    }
    Surface(shape=RoundedCornerShape(16.dp)) {
        Column {
            AccountDetailRow("恢复密钥",enabled=!ui.busy) { controller.navigate("recovery") }
            AccountDetailRow(if(ui.unlocked) "修改密码" else "解锁云端数据",enabled=!ui.busy) { controller.navigate(if(ui.unlocked) "password" else "unlock") }
        }
    }
    TextButton(onClick={controller.logout(back)},enabled=!ui.busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { Text("退出登录",color=MaterialTheme.colorScheme.error) }
}

@Composable private fun CloudScreen(controller: AccountController,ui: AccountUiState,modifier: Modifier) {
    LaunchedEffect(Unit) { if(!ui.cloudLoaded) controller.loadCloud() }
    var editing by remember { mutableStateOf<CloudRow?>(null) }
    var abandoning by remember { mutableStateOf<String?>(null) }
    abandoning?.let { id ->
        AlertDialog(onDismissRequest={abandoning=null},title={Text("放弃重试？")},text={Text("只移除本机待确认请求，已经在云端执行的修改不会撤销。")},
            confirmButton={ TextButton(onClick={abandoning=null;controller.abandonCloud(id)}) { Text("放弃重试") } },
            dismissButton={ TextButton(onClick={abandoning=null}) { Text("取消") } })
    }
    if(editing!=null) {
        CloudEditor(controller,ui,editing!!,{ editing=null })
        return
    }
    Column(modifier.verticalScroll(rememberScrollState()).padding(24.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
        Text(if(ui.cloudLoaded) "${ui.cloud.size} 个令牌" else "正在读取云端副本",fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        ui.error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        ui.cloudPending?.let { pending ->
            Surface(shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    Text(if(pending.clearing) "清空操作尚未确认" else "上次云端修改尚未确认")
                    Row {
                        TextButton(onClick={controller.retryCloud(pending.id)},enabled=!ui.busy) { Text("重试原操作") }
                        TextButton(onClick={abandoning=pending.id},enabled=!ui.busy) { Text("放弃待确认操作") }
                    }
                    TextButton(onClick={controller.navigate("login")},enabled=!ui.busy) { Text("重新验证身份") }
                }
            }
        }
        ui.cloud.forEach { row ->
            Surface(shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth()) {
                Row(Modifier.padding(18.dp),verticalAlignment=Alignment.CenterVertically) {
                    ServiceBrand(row.issuer, iconId = row.icon); Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) { Text(row.issuer,fontWeight=FontWeight.SemiBold); Text(row.account,fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant); Text(row.group,fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant) }
                    TextButton(onClick={editing=row},enabled=!ui.busy && ui.cloudPending==null) { Text("编辑") }
                    TextButton(onClick={controller.deleteCloud(row.id)},enabled=!ui.busy && ui.cloudPending==null,
                        colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)) { Text("删除") }
                }
            }
        }
        if(ui.cloudLoaded && ui.cloud.isEmpty()) Text("暂无云端副本")
        if(ui.cloudLoaded && ui.cloud.isNotEmpty()) TextButton(onClick=controller::clearCloud,enabled=!ui.busy && ui.cloudPending==null,
            colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)) { Text("清空云端副本") }
        Text(if(ui.syncEnabled) "账号同步已开启，条目修改会同步到设备。清空副本保留本地令牌。" else "账号同步已关闭，云端修改不影响本地令牌。",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun CloudEditor(controller: AccountController,ui: AccountUiState,row: CloudRow,close: ()->Unit) {
    var issuer by remember(row.id) { mutableStateOf(row.issuer) }
    var alias by remember(row.id) { mutableStateOf(row.account) }
    var iconId by remember(row.id) { mutableStateOf(row.icon) }
    var aliasEdited by remember(row.id) { mutableStateOf(false) }
    var submitted by remember(row.id) { mutableStateOf(false) }
    LaunchedEffect(submitted,ui.busy,ui.error) {
        if(submitted && !ui.busy && ui.error==null) close()
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Text("编辑云端账号",fontSize=18.sp,fontWeight=FontWeight.SemiBold)
        Text("原始账号：${row.original}",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        ui.error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        AccountField("服务名称",issuer,{issuer=it.take(256)},enabled=!ui.busy)
        AccountField("显示名称",alias,{alias=it.take(256);aliasEdited=true},enabled=!ui.busy)
        Text("分组：${row.group}",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        IconChoice(issuer,iconId,!ui.busy) {iconId=it}
        AccountButton("保存更改",!ui.busy && issuer.isNotBlank()) { submitted=true;controller.editCloud(row.id,issuer,alias.ifBlank { null },row.groupId,iconId,preserveAlias=!aliasEdited) }
        TextButton(onClick=close,enabled=!ui.busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { Text("取消") }
    }
}
@Composable private fun SyncPreference(ui: AccountUiState,change: (Boolean)->Unit) {
    Surface(shape=RoundedCornerShape(16.dp)) {
        Row(Modifier.fillMaxWidth().padding(18.dp),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("账号同步")
                Spacer(Modifier.height(4.dp))
                Text(if(!ui.syncEnabled) "已关闭" else if(ui.info==null) "登录并解锁后启用" else if(!ui.unlocked) "解锁后启用" else when(ui.syncStatus) {
                    "syncing" -> "正在同步"; "current" -> "已同步"; "conflict" -> "有冲突待处理"; "reset" -> "云端已重置，需重新确认"
                    "reauth" -> "请重新登录"; "cloudPending" -> "有云端操作待确认"; "error" -> "暂时无法同步"; "waiting" -> "等待同步"; else -> "尚未同步"
                },
                    fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(ui.syncEnabled,change,enabled=!ui.busy,modifier=Modifier.semantics { contentDescription="账号同步" })
        }
    }
}
@Composable private fun AccountDetailRow(title: String,value: String="",enabled: Boolean=true,action: ()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled=enabled,onClick=action).padding(18.dp).heightIn(min=32.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Text(title)
        Text(value,fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.weight(1f),
            textAlign=TextAlign.End,maxLines=2,overflow=TextOverflow.Ellipsis)
        if(enabled) Icon(Icons.Outlined.ChevronRight,null,Modifier.size(18.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
@Composable private fun AccountButton(text: String,enabled: Boolean,action: ()->Unit) {
    Button(action,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),shape=RoundedCornerShape(13.dp)) { Text(text) }
}
@Composable internal fun AccountField(label: String,value: String,change: (String)->Unit,secret: Boolean=false,enabled: Boolean=true,keyboard: KeyboardType=KeyboardType.Text,sensitive: Boolean=secret) {
    var visible by remember { mutableStateOf(false) }
    Column {
        Text(label,fontSize=14.sp); Spacer(Modifier.height(8.dp))
        com.xallor.app.input.SensitiveInput(sensitive) {
        TextField(value,change,enabled=enabled,singleLine=true,modifier=Modifier.fillMaxWidth().semantics { contentDescription=label },
            shape=RoundedCornerShape(13.dp),visualTransformation=if(secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions=KeyboardOptions(keyboardType=if(secret) KeyboardType.Password else keyboard),
            trailingIcon=if(secret) { { IconButton(onClick={visible=!visible}) { Icon(if(visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,if(visible) "隐藏密码" else "显示密码") } } } else null,
            colors=TextFieldDefaults.colors(focusedContainerColor=MaterialTheme.colorScheme.surface,unfocusedContainerColor=MaterialTheme.colorScheme.surface,
                disabledContainerColor=MaterialTheme.colorScheme.surface,focusedIndicatorColor=Color.Transparent,unfocusedIndicatorColor=Color.Transparent,disabledIndicatorColor=Color.Transparent))
        }
    }
}
