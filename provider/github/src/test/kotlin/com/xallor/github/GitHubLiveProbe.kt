package com.xallor.github

import com.xallor.profile.*
import kotlinx.coroutines.runBlocking

/** Explicit public-network probe, deliberately separate from deterministic UT/check. */
fun main() = runBlocking {
    GitHubProfileAdapter().use { adapter ->
        val result=adapter.resolve(ProfileTarget("public-probe",1,"GitHub","octocat"))
        check(result is ProfileResult.Found && result.remoteId=="583231") {"Public lookup did not succeed; no live verification claimed"}
        val refresh=adapter.refresh(ProfileBinding("github","api.github.com",result.remoteId,result.login,System.currentTimeMillis()))
        check(refresh is ProfileResult.Found && refresh.remoteId==result.remoteId && refresh.login==result.login)
        println("Public production-adapter probe passed: octocat -> 583231 -> octocat; two unauthenticated HTTPS lookups. No rename/ownership/Android integration claim.")
    }
}
