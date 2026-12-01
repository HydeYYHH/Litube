package com.hhst.youtubelite.core

/**
 * WebView create/evaluateJavascript/loadUrl/pauseTimers must share one thread (main looper in
 * production); IO callers post and await.
 */
interface WebViewMainGate {
    val isOnMain: Boolean
    fun <T> run(block: () -> T): T
    fun post(block: () -> Unit)
}
