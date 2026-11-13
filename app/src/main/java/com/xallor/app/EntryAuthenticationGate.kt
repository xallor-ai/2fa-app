package com.xallor.app

/** Main-thread entry request; own dialogs may hold focus while this Activity remains top. */
internal class EntryAuthenticationGate {
    private var pending=true
    fun request() {pending=true}
    fun take(resumed:Boolean,topResumed:Boolean):Boolean {
        if(!pending || !resumed || !topResumed) return false
        pending=false
        return true
    }
}
