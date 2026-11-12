package com.xallor.device.tests

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.TextView

/** Gets a real user-selected public document grant for this separate UID only. */
class BackupDocumentProbeActivity : Activity() {
    companion object {
        @Volatile var selected: Uri? = null
        @Volatile var answered = false
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text="Backup document probe";textSize=20f })
        if(savedInstanceState==null) {
            selected=null;answered=false
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type="application/octet-stream";addCategory(Intent.CATEGORY_OPENABLE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }, 1)
        }
    }
    @Deprecated("Legacy Activity result is intentionally local to this test-only Activity")
    override fun onActivityResult(requestCode: Int,resultCode: Int,data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==1) { selected=if(resultCode==RESULT_OK) data?.data else null;answered=true }
    }
}
