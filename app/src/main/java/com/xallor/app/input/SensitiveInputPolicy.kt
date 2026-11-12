package com.xallor.app.input

import android.text.InputType
import android.view.inputmethod.EditorInfo

/** Integer-only policy is also checked by JVM tests; applied after Compose initializes EditorInfo. */
internal object SensitiveInputPolicy {
    fun inputType(original: Int): Int = if (original and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_NUMBER) {
        InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
    } else {
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }

    fun imeOptions(original: Int): Int = original or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
        EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
}
