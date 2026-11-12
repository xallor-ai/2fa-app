package com.xallor.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xallor.app.account.*
import com.xallor.sync.*

@Composable internal fun ConflictScreen(controller: AccountController,ui: AccountUiState,modifier: Modifier=Modifier) {
    val review=ui.review
    LazyColumn(modifier.fillMaxSize(),contentPadding=PaddingValues(24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        item {
            Text("选择要保留的版本，确认后同步。",fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            ui.error?.let { Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(top=12.dp).semantics { liveRegion=LiveRegionMode.Polite }) }
        }
        if(ui.error!=null || review==null) item {
            if(!ui.busy) {
                Text(if(ui.error==null) "当前没有待处理的冲突" else "已保存的选择不会自动提交。")
                TextButton(onClick=controller::openReview,enabled=!ui.busy) { Text("重新加载") }
            }
        }
        if(review!=null) {
            itemsIndexed(review.fields,key={_,row -> "${row.key.kind}:${row.key.id}"}) { index,row ->
                Surface(shape=RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        Text("${index+1}. ${row.title}",fontWeight=FontWeight.SemiBold)
                        if(row.secretChanged) Text("两端密钥不同",color=MaterialTheme.colorScheme.error,fontSize=13.sp)
                        ChoiceCard("本地",row.local,row.selected==MergeChoice.LOCAL,!ui.busy) { controller.chooseReview(review.id,review.revision,row.key,MergeChoice.LOCAL) }
                        ChoiceCard("云端",row.remote,row.selected==MergeChoice.REMOTE,!ui.busy) { controller.chooseReview(review.id,review.revision,row.key,MergeChoice.REMOTE) }
                        if(row.allowsBoth) ChoiceCard("保留两份",null,row.selected==MergeChoice.BOTH,!ui.busy) { controller.chooseReview(review.id,review.revision,row.key,MergeChoice.BOTH) }
                    }
                }
            }
            itemsIndexed(review.duplicates,key={index,_ -> "duplicate:$index"}) { index,row ->
                Surface(shape=RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        Text(if(row.key.kind==CollisionKind.CREDENTIAL) "重复令牌 ${index+1}" else "同名分组 ${index+1}",fontWeight=FontWeight.SemiBold)
                        row.candidates.forEachIndexed { number,(id,description) ->
                            ChoiceCard("保留第 ${number+1} 项",description,row.selected?.keepId==id,!ui.busy) {
                                controller.chooseDuplicate(review.id,review.revision,row.key,CollisionChoice(id))
                            }
                        }
                        ChoiceCard("全部保留",null,row.selected!=null && row.selected.keepId==null,!ui.busy) {
                            controller.chooseDuplicate(review.id,review.revision,row.key,CollisionChoice())
                        }
                    }
                }
            }
            item {
                Button(onClick={controller.approveReview(review.id,review.revision)},enabled=!ui.busy && ui.error==null && review.ready,
                    modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),shape=RoundedCornerShape(13.dp)) { Text("确认并同步") }
            }
        }
    }
}
@Composable private fun ChoiceCard(title: String,body: String?,selected: Boolean,enabled: Boolean,choose: ()->Unit) {
    val shape=RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().background(if(selected) MaterialTheme.colorScheme.primary.copy(alpha=.07f) else MaterialTheme.colorScheme.background,shape)
        .selectable(selected=selected,enabled=enabled,role=Role.RadioButton,onClick=choose).padding(14.dp)) {
        Text(if(selected) "$title · 已选择" else title,fontWeight=FontWeight.Medium,
            color=if(selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        if(body!=null) Text(body,fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=8.dp))
    }
}
