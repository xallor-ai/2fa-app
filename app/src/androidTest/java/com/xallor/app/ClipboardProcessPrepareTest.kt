package com.xallor.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.runner.RunWith

/** Public URI fixture entered through the same visible form as the undo suite. */
@RunWith(AndroidJUnit4::class)
class ClipboardProcessPrepareTest:UndoUiTest() {
    companion object {
        @JvmStatic @BeforeClass fun configure() {
            val context=InstrumentationRegistry.getInstrumentation().targetContext
            check(context.packageName=="com.xallor.app.debug" && !context.noBackupFilesDir.resolve("vault-state").exists())
            check(context.getSharedPreferences("preferences",0).edit().putBoolean("app_lock",false).commit())
        }
    }
    @Test fun createPublicFixture() {addFixture()}
}
