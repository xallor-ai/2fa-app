package com.xallor.app.account

import android.content.Context
import com.xallor.app.BuildConfig
import com.xallor.client.AccountEndpoint

internal object AccountConnection {
    fun endpoint(context: Context): AccountEndpoint {
        val configured = if (BuildConfig.DEBUG) context.getSharedPreferences("preferences", 0)
            .getString("debug_account_origin", BuildConfig.ACCOUNT_ORIGIN).orEmpty() else BuildConfig.ACCOUNT_ORIGIN
        check(configured.isNotBlank()) { "account_service_unconfigured" }
        return if (BuildConfig.DEBUG && configured.startsWith("http:")) AccountEndpoint.loopbackForTests(configured)
            else AccountEndpoint.https(configured)
    }
}
