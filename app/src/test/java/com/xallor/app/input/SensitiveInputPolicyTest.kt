package com.xallor.app.input

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SensitiveInputPolicyTest {
    @Test fun ordinaryVisibleAndPasswordTextAllLosePredictionAndCaps() {
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) {
            val result = SensitiveInputPolicy.inputType(InputType.TYPE_CLASS_TEXT or variation or
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
            assertEquals(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, result)
        }
    }

    @Test fun numericEmailCodeKeepsNumericPasswordKeyboardWithoutDecimalOrSign() {
        assertEquals(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            SensitiveInputPolicy.inputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL))
    }

    @Test fun actionAndNavigationFlagsSurvivePrivacyFlags() {
        for (action in listOf(EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_GO)) {
            val original = action or EditorInfo.IME_FLAG_NAVIGATE_NEXT
            val result = SensitiveInputPolicy.imeOptions(original)
            assertEquals(action, result and EditorInfo.IME_MASK_ACTION)
            assertEquals(original, result and original)
            for (flag in listOf(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, EditorInfo.IME_FLAG_NO_FULLSCREEN, EditorInfo.IME_FLAG_NO_EXTRACT_UI)) {
                assertEquals(flag, result and flag)
            }
            assertEquals(result, SensitiveInputPolicy.imeOptions(result))
        }
    }
}
