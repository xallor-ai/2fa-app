package com.xallor.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xallor.app.brands.IconChoice
import com.xallor.importer.ManualToken
import com.xallor.model.OtpAlgorithm

@Composable internal fun AddTokenForm(uriMode: Boolean, busy: Boolean, saveUri: (String)->Unit,
    saveManual: (String,String,String,OtpAlgorithm,Int,String,String?)->Unit) {
    // Deliberately not rememberSaveable: secret/URI drafts must not enter saved instance state.
    var issuer by remember { mutableStateOf("") }; var account by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }; var uri by remember { mutableStateOf("") }
    var iconId by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(false) }
    var algorithm by remember { mutableStateOf(OtpAlgorithm.SHA1) }
    var digits by remember { mutableIntStateOf(6) }
    var period by remember { mutableStateOf("30") }
    val parametersValid = runCatching { ManualToken.parameters(algorithm,digits,period) }.isSuccess
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal=24.dp),
        verticalArrangement=Arrangement.spacedBy(20.dp)) {
        if (uriMode) Field("otpauth URI",uri,{uri=it},sensitive=true)
        else {
            Field("服务名称",issuer,{issuer=it})
            Field("账号名称",account,{account=it})
            Field("密钥",secret,{secret=it},sensitive=true)
            IconChoice(issuer,iconId,!busy) {iconId=it}
            Column {
                Surface(onClick={expanded=!expanded},enabled=!busy,shape=RoundedCornerShape(13.dp),
                    modifier=Modifier.fillMaxWidth().semantics {
                        contentDescription="高级参数";stateDescription=if(expanded) "已展开" else "已收起"
                    }) {
                    Row(Modifier.padding(18.dp),verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("高级参数",fontSize=14.sp)
                            Spacer(Modifier.height(4.dp))
                            Text("${algorithm.label()} · $digits 位 · $period 秒",fontSize=12.sp,
                                color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(if(expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,null)
                    }
                }
                if(expanded) {
                    Spacer(Modifier.height(20.dp))
                    ParameterChoice("算法",algorithm.label(),OtpAlgorithm.entries.map {it.label()},!busy) {
                        algorithm=OtpAlgorithm.entries.first {option->option.label()==it}
                    }
                    Spacer(Modifier.height(20.dp))
                    ParameterChoice("位数","$digits 位",listOf("6 位","8 位"),!busy) {digits=if(it=="6 位") 6 else 8}
                    Spacer(Modifier.height(20.dp))
                    Text("周期（秒）",fontSize=14.sp);Spacer(Modifier.height(8.dp))
                    TextField(period,{period=it},Modifier.fillMaxWidth().semantics {contentDescription="周期（秒）"},
                        enabled=!busy,singleLine=true,isError=!parametersValid,
                        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),shape=RoundedCornerShape(13.dp),
                        supportingText=if(!parametersValid) {{Text("请输入 1–86400 之间的整数")}} else null,
                        colors=TextFieldDefaults.colors(focusedContainerColor=MaterialTheme.colorScheme.surface,
                            unfocusedContainerColor=MaterialTheme.colorScheme.surface,
                            focusedIndicatorColor=androidx.compose.ui.graphics.Color.Transparent,
                            unfocusedIndicatorColor=androidx.compose.ui.graphics.Color.Transparent))
                    TextButton({algorithm=OtpAlgorithm.SHA1;digits=6;period="30"},enabled=!busy) {Text("恢复默认参数")}
                }
                if(!expanded && !parametersValid) Text("请输入 1–86400 之间的整数",color=MaterialTheme.colorScheme.error,
                    fontSize=12.sp,modifier=Modifier.padding(top=8.dp))
            }
        }
        Button(onClick={if(uriMode) saveUri(uri) else saveManual(issuer,account,secret,algorithm,digits,period,iconId)},
            enabled=!busy && if(uriMode) uri.isNotBlank() else account.isNotBlank() && secret.isNotBlank() && parametersValid,
            modifier=Modifier.fillMaxWidth().height(52.dp),shape=RoundedCornerShape(13.dp)) {Text("保存令牌")}
        Spacer(Modifier.height(24.dp))
    }
}

private fun OtpAlgorithm.label()=when(this) {
    OtpAlgorithm.SHA1->"SHA-1"; OtpAlgorithm.SHA256->"SHA-256"; OtpAlgorithm.SHA512->"SHA-512"
}

@Composable private fun ParameterChoice(label: String,value: String,options: List<String>,enabled: Boolean,select: (String)->Unit) {
    var open by remember {mutableStateOf(false)}
    Text(label,fontSize=14.sp);Spacer(Modifier.height(8.dp))
    Box {
        Surface(onClick={open=true},enabled=enabled,shape=RoundedCornerShape(13.dp),
            modifier=Modifier.fillMaxWidth().semantics {contentDescription=label;stateDescription=value}) {
            Row(Modifier.padding(18.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(value,Modifier.weight(1f));Icon(Icons.Outlined.ExpandMore,null,Modifier.size(18.dp))
            }
        }
        DropdownMenu(open,{open=false}) {
            options.forEach {option->DropdownMenuItem(text={Text(option)},
                modifier=Modifier.semantics {selected=option==value},onClick={select(option);open=false})}
        }
    }
}
