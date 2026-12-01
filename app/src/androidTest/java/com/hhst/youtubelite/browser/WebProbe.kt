package com.hhst.youtubelite.browser

import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertTrue

internal class WebProbe(private val view: () -> WebView) {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    fun evaluate(source: String): JSONObject {
        val latch = CountDownLatch(1)
        val result = AtomicReference("{}")
        instrumentation.runOnMainSync {
            view().evaluateJavascript("JSON.stringify((()=>{$source})())") { result.set(it); latch.countDown() }
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        return JSONObject(JSONTokener(result.get()).nextValue().toString())
    }
}
