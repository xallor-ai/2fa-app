package com.xallor.app.transfer

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface ImageState {
    data object Loading : ImageState
    data object Unavailable : ImageState
    class Ready(val bitmap: Bitmap) : ImageState
}

/** Platform UI adapter. Owns no vault/session and retains no URI after this sheet is disposed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun TokenTransferSheet(uri: String, dismiss: () -> Unit,
    copyUri: (String) -> Boolean, copyImage: suspend (Bitmap) -> Boolean) {
    val image by produceState<ImageState>(ImageState.Loading, uri) {
        value=ImageState.Loading
        value=withContext(Dispatchers.Default) {
            QrMatrixEncoder.encode(uri)?.let { matrix ->
                val pixels=IntArray(matrix.width*matrix.height) { i ->
                    if(matrix[i%matrix.width,i/matrix.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                }
                ImageState.Ready(Bitmap.createBitmap(pixels,matrix.width,matrix.height,Bitmap.Config.ARGB_8888))
            } ?: ImageState.Unavailable
        }
    }
    var copied by remember(uri) { mutableStateOf(false) }
    var imageCopied by remember(uri) { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest=dismiss, sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Column(Modifier.padding(24.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment=Alignment.CenterHorizontally) {
            Text("迁移此账号",fontSize=20.sp,fontWeight=FontWeight.SemiBold)
            Spacer(Modifier.height(20.dp))
            when(val shown=image) {
                ImageState.Loading -> CircularProgressIndicator(Modifier.size(40.dp))
                ImageState.Unavailable -> Text("内容较长，无法生成二维码，请复制 URI",color=MaterialTheme.colorScheme.onSurfaceVariant)
                is ImageState.Ready -> {
                    Image(shown.bitmap.asImageBitmap(),"账号迁移二维码",Modifier.size(240.dp)
                        .clip(RoundedCornerShape(16.dp)).clickable {
                            scope.launch {
                                val snapshot = shown.bitmap.copy(Bitmap.Config.ARGB_8888, false)
                                try { imageCopied = copyImage(snapshot) } finally { snapshot.recycle() }
                            }
                        })
                    Spacer(Modifier.height(12.dp))
                    Text(if(imageCopied) "已复制二维码图片" else "点击二维码复制图片",
                        fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(20.dp))
            Surface(onClick={copied=copyUri(uri)},shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(16.dp)) {
                    Row { Text("URI",Modifier.weight(1f));Text(if(copied) "已复制" else "复制",color=MaterialTheme.colorScheme.primary) }
                    Spacer(Modifier.height(10.dp));Text(uri,fontSize=12.sp)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

