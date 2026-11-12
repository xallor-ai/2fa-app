package com.xallor.device.tests

import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.widget.Button
import android.widget.LinearLayout
import org.json.JSONObject
import java.util.concurrent.Executors

/** Actual OS-bound IME in a separate test APK/UID. Only public dedicated-debug fixtures. */
class ProbeIme : InputMethodService() {
    private val worker = Executors.newSingleThreadExecutor()
    private var generation = 0
    private var metadata: String? = null

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        generation++
        metadata = attribute?.takeIf { it.packageName == "com.xallor.app.debug" }?.let { info ->
            JSONObject().put("imeUid", Process.myUid()).put("packageName", info.packageName)
                .put("inputType", info.inputType).put("imeOptions", info.imeOptions).put("generation", generation)
                .put("initialBeforeLength", info.getInitialTextBeforeCursor(2048, 0)?.length ?: -1)
                .put("initialAfterLength", info.getInitialTextAfterCursor(2048, 0)?.length ?: -1)
                .put("initialSelectedLength", info.getInitialSelectedText(0)?.length ?: -1).toString()
        }
    }

    override fun onFinishInput() { metadata = null; generation++; super.onFinishInput() }

    override fun onCreateInputView(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        fun button(label: String, action: () -> Unit) {
            addView(Button(context).apply { text = label; setOnClickListener { if (metadata != null) action() } },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (48 * resources.displayMetrics.density).toInt()))
        }
        button("输入样例") { currentInputConnection?.commitText("123456", 1) }
        button("退格样例") { currentInputConnection?.deleteSurroundingText(1, 0) }
        button("检查输入") {
            val record = JSONObject(requireNotNull(metadata))
            val connection = currentInputConnection ?: return@button
            val sampleGeneration = generation
            val started = SystemClock.elapsedRealtime()
            worker.execute {
                record.put("sampleStartedElapsed", started)
                    .put("beforeLength", connection.getTextBeforeCursor(2048, 0)?.length ?: -1)
                    .put("afterLength", connection.getTextAfterCursor(2048, 0)?.length ?: -1)
                    .put("selectedLength", connection.getSelectedText(0)?.length ?: -1)
                    .put("extractedLength", connection.getExtractedText(ExtractedTextRequest(), 0)?.text?.length ?: -1)
                if (Build.VERSION.SDK_INT >= 31) record.put("surroundingLength", connection.getSurroundingText(2048, 2048, 0)?.text?.length ?: -1)
                // Never store input content; this output contains only metadata and returned lengths.
                mainExecutor.execute {
                    if (sampleGeneration == generation && metadata != null) {
                        filesDir.resolve("test-evidence").apply { mkdirs() }.resolve("ime-probe.json").writeText(record.toString(2))
                    }
                }
            }
        }
    }

    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }
}
