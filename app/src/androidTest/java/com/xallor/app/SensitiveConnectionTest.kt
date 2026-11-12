package com.xallor.app

import android.os.Build
import android.text.Selection
import android.view.View
import android.view.inputmethod.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.xallor.app.input.sensitiveConnection
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SensitiveConnectionTest {
    @Test fun contextReadAndCorrectionRequestsNeverReachUnderlyingEditor() {
        val view = View(InstrumentationRegistry.getInstrumentation().targetContext)
        val underlying = object : BaseInputConnection(view, true) {
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = error("Unexpected readback")
            override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = error("Unexpected readback")
            override fun getSelectedText(flags: Int): CharSequence = error("Unexpected selected text")
            override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText = error("Unexpected extraction")
            override fun commitCorrection(correctionInfo: CorrectionInfo?): Boolean = error("Unexpected correction")
            override fun commitCompletion(text: CompletionInfo?): Boolean = error("Unexpected completion")
        }
        val connection = sensitiveConnection(underlying)
        assertEquals("", connection.getTextBeforeCursor(100, 0)); assertEquals("", connection.getTextAfterCursor(100, 0))
        assertNull(connection.getSelectedText(0)); assertNull(connection.getExtractedText(ExtractedTextRequest(), 0))
        assertFalse(connection.commitCorrection(CorrectionInfo(0, "public", "changed")))
        assertFalse(connection.commitCompletion(CompletionInfo(1, 0, "public")))
        assertFalse(connection.requestCursorUpdates(1)); assertEquals(0, connection.getCursorCapsMode(0xffff))
        if (Build.VERSION.SDK_INT >= 31) assertNull(connection.getSurroundingText(100, 100, 0))
        if (Build.VERSION.SDK_INT >= 33) { assertNull(connection.takeSnapshot()); assertFalse(connection.requestCursorUpdates(1, 1)) }
    }

    @Test fun normalUnicodeEditingSelectionAndDeletionStillReachRealEditable() {
        val underlying = BaseInputConnection(View(InstrumentationRegistry.getInstrumentation().targetContext), true)
        val text = requireNotNull(underlying.editable)
        text.append("public-种子"); Selection.setSelection(text, text.length)
        val connection = sensitiveConnection(underlying)
        assertTrue(connection.commitText("123", 1)); assertEquals("public-种子123", text.toString())
        assertTrue(connection.deleteSurroundingText(1, 0)); assertEquals("public-种子12", text.toString())
        assertTrue(connection.setSelection(0, text.length)); assertTrue(connection.setComposingText("替换", 1))
        assertTrue(connection.finishComposingText()); assertEquals("替换", text.toString())
    }
}
