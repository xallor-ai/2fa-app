package com.xallor.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xallor.vault.*

internal fun groupErrorMessage(error: GroupError): String = when (error) {
    GroupError.INVALID_NAME -> "请填写 1–12 个字符的分组名称"
    GroupError.RESERVED_NAME -> "全部和未分组是系统分组，不能使用此名称"
    GroupError.DUPLICATE_NAME -> "分组已存在"
    GroupError.LIMIT_REACHED -> "最多可创建 100 个分组"
    GroupError.NOT_FOUND -> "分组已不存在，请返回分组列表"
}

@Composable internal fun GroupListScreen(groups: List<TokenGroup>, counts: Map<String?, Int>, busy: Boolean,
    back: () -> Unit, create: () -> Unit, edit: (String) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader("分组管理", back)
        LazyColumn(contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(groups, key = { it.id }) { group ->
                Surface(onClick = { edit(group.id) }, enabled = !busy, shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "编辑分组 ${group.name}" }) {
                    GroupRow(group.name, counts[group.id] ?: 0, editable = true)
                }
            }
            item("ungrouped") {
                Surface(shape = RoundedCornerShape(16.dp)) { GroupRow("未分组", counts[null] ?: 0, editable = false) }
            }
            item("create") {
                Button(create, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 52.dp).semantics { contentDescription = "新增分组" },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface),
                    shape = RoundedCornerShape(13.dp)) { Text("新建分组") }
            }
        }
    }
}

@Composable private fun GroupRow(name: String, count: Int, editable: Boolean) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Outlined.FolderOpen, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(name, Modifier.weight(1f), fontSize = 14.sp)
        Text(count.toString(), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (editable) Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable internal fun GroupEditorScreen(group: TokenGroup?, groups: List<TokenGroup>, busy: Boolean,
    back: () -> Unit, save: (String) -> Unit, delete: () -> Unit) {
    var name by remember(group?.id) { mutableStateOf(group?.name.orEmpty()) }
    var submitted by remember(group?.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        PageHeader(if (group == null) "新建分组" else "编辑分组", back)
        Column(Modifier.padding(horizontal = 24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Field("分组名称", name, { name = it.take(256) })
            val error = GroupOperations.nameError(groups, name, group?.id)
            if (submitted && error != null) Text(groupErrorMessage(error), color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            Button({ submitted = true; if (error == null) save(name) }, enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(13.dp)) { Text("保存分组") }
            if (group != null) TextButton(delete, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("删除分组", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable internal fun GroupDeleteScreen(group: TokenGroup, count: Int, busy: Boolean, back: () -> Unit, delete: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        PageHeader("删除分组", back)
        Column(Modifier.padding(24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text("删除「${group.name}」？", fontSize = 22.sp)
            Text("其中 $count 个令牌将移入未分组，验证码会保留。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(delete, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(13.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("删除分组，保留账号") }
            Button(back, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(13.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface)) { Text("取消") }
        }
    }
}
