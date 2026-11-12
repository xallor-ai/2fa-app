package com.xallor.app.input

import android.os.Build
import android.view.inputmethod.*
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

/** UI visibility is independent of the password input class reported to the IME. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SensitiveInput(enabled: Boolean = true, content: @Composable () -> Unit) {
    if (enabled) InterceptPlatformTextInput(interceptor = sensitiveInterceptor, content = content)
    else content()
}

@OptIn(ExperimentalComposeUiApi::class)
private val sensitiveInterceptor = PlatformTextInputInterceptor { request, next ->
    next.startInputMethod(object : PlatformTextInputMethodRequest {
        override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
            val connection = request.createInputConnection(outAttributes)
            outAttributes.inputType = SensitiveInputPolicy.inputType(outAttributes.inputType)
            outAttributes.imeOptions = SensitiveInputPolicy.imeOptions(outAttributes.imeOptions)
            // Remove surrounding text that Compose may already have put in EditorInfo.
            outAttributes.setInitialSurroundingSubText("", 0)
            return sensitiveConnection(connection)
        }
    })
}

internal fun sensitiveConnection(connection: InputConnection): InputConnection = when {
    Build.VERSION.SDK_INT >= 33 -> SensitiveConnection33(connection)
    Build.VERSION.SDK_INT >= 31 -> SensitiveConnection31(connection)
    else -> SensitiveConnection(connection)
}

/** Restrict readback, not editing. The selected IME still sees characters it types itself. */
private open class SensitiveConnection(connection: InputConnection) : InputConnectionWrapper(connection, false) {
    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""
    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = ""
    override fun getSelectedText(flags: Int): CharSequence? = null
    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? = null
    override fun getCursorCapsMode(reqModes: Int): Int = 0
    override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean = false
    override fun commitCorrection(correctionInfo: CorrectionInfo?): Boolean = false
    override fun commitCompletion(text: CompletionInfo?): Boolean = false
}

@RequiresApi(31)
private open class SensitiveConnection31(connection: InputConnection) : SensitiveConnection(connection) {
    override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int): SurroundingText? = null
}

@RequiresApi(33)
private class SensitiveConnection33(connection: InputConnection) : SensitiveConnection31(connection) {
    override fun takeSnapshot(): TextSnapshot? = null
    override fun requestCursorUpdates(cursorUpdateMode: Int, cursorUpdateFilter: Int): Boolean = false
}
