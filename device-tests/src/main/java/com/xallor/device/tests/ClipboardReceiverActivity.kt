package com.xallor.device.tests

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

/** Actual foreground window for the independent receiver UID; never displays clip contents. */
class ClipboardReceiverActivity:Activity() {
    companion object {@Volatile var focused=false}
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {text="Clipboard probe";textSize=20f;setPadding(24,48,24,24)})
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {super.onWindowFocusChanged(hasFocus);focused=hasFocus}
    override fun onPause() {focused=false;super.onPause()}
}
