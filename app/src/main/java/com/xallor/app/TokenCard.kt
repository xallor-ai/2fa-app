package com.xallor.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.xallor.app.brands.ServiceBrand
import kotlin.math.roundToInt

/** Keep normal-size tokens in one row; never squeeze identity or shrink user text to fit. */
@Composable internal fun TokenCard(token:TokenRow,edit:()->Unit,remove:()->Unit,copy:()->Unit) {
    val density=LocalDensity.current
    val reveal=with(density) {132.dp.toPx()}
    var drag by remember(token.id) {mutableFloatStateOf(0f)}
    val offset by animateFloatAsState(drag,label="swipe")
    Box(Modifier.fillMaxWidth().heightIn(min=92.dp)) {
        if(drag<0f) Row(Modifier.align(Alignment.CenterEnd).height(82.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilledTonalIconButton(onClick=edit,modifier=Modifier.width(58.dp).fillMaxHeight(),shape=RoundedCornerShape(16.dp)) {Icon(Icons.Outlined.Edit,"编辑令牌")}
            FilledTonalIconButton(onClick=remove,modifier=Modifier.width(58.dp).fillMaxHeight(),shape=RoundedCornerShape(16.dp),
                colors=IconButtonDefaults.filledTonalIconButtonColors(containerColor=Color(0xFFFFE6E4),contentColor=Color(0xFFB3261E))) {Icon(Icons.Outlined.DeleteOutline,"删除令牌")}
        }
        Surface(shape=RoundedCornerShape(16.dp),modifier=Modifier.offset {IntOffset(offset.roundToInt(),0)}.fillMaxWidth().semantics {
            customActions=listOf(CustomAccessibilityAction("编辑令牌") {edit();true},CustomAccessibilityAction("删除令牌") {remove();true})
        }.pointerInput(token.id) {
            detectHorizontalDragGestures(onDragEnd={drag=if(drag < -reveal/3) -reveal else 0f},
                onHorizontalDrag={change,amount->change.consume();drag=(drag+amount).coerceIn(-reveal,0f)})
        }) {
            BoxWithConstraints(Modifier.padding(horizontal=20.dp,vertical=20.dp).heightIn(min=52.dp)) {
                val windowWidth=with(density) {LocalWindowInfo.current.containerSize.width.toDp()}
                val codeSize=if(token.code.length==8) 20.sp else if(windowWidth<=360.dp) 22.sp else 24.sp
                val codeStyle=LocalTextStyle.current.copy(fontSize=codeSize,lineHeight=(codeSize.value*1.3f).sp,letterSpacing=.2.sp)
                val timerStyle=LocalTextStyle.current.copy(fontSize=9.sp,lineHeight=12.sp)
                val measurer=rememberTextMeasurer()
                // Measure stable digit samples so a countdown tick does not change card geometry.
                val codeSample="8".repeat(token.code.length/2)+" "+"8".repeat(token.code.length/2)
                val codeMeasure=measurer.measure(codeSample,codeStyle,maxLines=1)
                val timerMeasure=measurer.measure("8".repeat(token.period.toString().length),timerStyle,maxLines=1)
                val codeWidth=with(density) {codeMeasure.size.width.toDp()}
                val timerSize=maxOf(27.dp,with(density) {maxOf(timerMeasure.size.width,timerMeasure.size.height).toDp()}+8.dp)
                val identityMinimum=44.dp+72.dp*density.fontScale
                val oneRow=density.fontScale<=1.3f && maxWidth>=identityMinimum+codeWidth+timerSize+20.dp
                if(oneRow) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    TokenIdentity(token,edit,Modifier.weight(1f))
                    TokenCode(token,codeStyle,copy)
                    TokenCountdown(token,timerStyle,timerSize)
                } else Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                    TokenIdentity(token,edit,Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                        TokenCode(token,codeStyle,copy,Modifier.weight(1f))
                        Spacer(Modifier.width(10.dp))
                        TokenCountdown(token,timerStyle,timerSize)
                    }
                }
            }
        }
    }
}

@Composable private fun TokenIdentity(token:TokenRow,edit:()->Unit,modifier:Modifier=Modifier) {
    Row(modifier.heightIn(min=48.dp).clickable(onClickLabel="编辑令牌",role=Role.Button,onClick=edit),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        ServiceBrand(token.issuer, iconId = token.iconId)
        Column(Modifier.weight(1f)) {
            Text(token.issuer.ifBlank {"令牌"},fontSize=14.sp,lineHeight=20.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(token.account,fontSize=12.sp,lineHeight=18.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.MiddleEllipsis)
        }
    }
}

@Composable private fun TokenCode(token:TokenRow,style:TextStyle,copy:()->Unit,modifier:Modifier=Modifier) {
    Text(token.code.chunked(token.code.length/2).joinToString(" "),style=style,maxLines=1,softWrap=false,
        modifier=modifier.heightIn(min=48.dp).wrapContentHeight().clickable(onClickLabel="复制验证码",role=Role.Button,onClick=copy).semantics {
            contentDescription="${token.issuer}，${token.account}，${token.code.toCharArray().joinToString(" ")}，点击复制"
        })
}

@Composable private fun TokenCountdown(token:TokenRow,style:TextStyle,size:Dp) {
    val fraction=token.remaining.toFloat()/token.period
    val color=androidx.compose.ui.graphics.lerp(Color(0xFFE36B32),MaterialTheme.colorScheme.primary,fraction)
    Box(Modifier.size(size).clearAndSetSemantics {},contentAlignment=Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {drawArc(color,-90f,360f*fraction,false,style=Stroke(1.7.dp.toPx(),cap=StrokeCap.Round))}
        Text(token.remaining.toString(),style=style,color=color,maxLines=1,softWrap=false)
    }
}
