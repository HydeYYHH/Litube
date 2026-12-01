package com.hhst.youtubelite.ui.about
import android.graphics.Bitmap.CompressFormat.PNG

import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.R
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Exercises real Activity actions and one held HTTP response; never contacts a receiver. */
class AboutLocalActionsAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val prefix = InstrumentationRegistry.getArguments().getString("evidenceRun")
        ?.takeIf { it.matches(Regex("[a-z0-9-]+")) } ?: "about-${SystemClock.elapsedRealtime()}"
    private val output = File(app.filesDir, "about-local-actions/$prefix").apply { mkdirs() }

    @Test fun pendingUpdateKeepsOtherActionsUsableAndResultsIndependent() = fixture("independent-actions") { activity, wire, report ->
        val update = app.getString(R.string.about_check_update)
        val clear = app.getString(R.string.about_clear_cache)
        val share = app.getString(R.string.about_export_logs)
        val save = app.getString(R.string.about_save_logs)
        click(activity, update)
        assertTrue(wire.received.await(10, TimeUnit.SECONDS))
        await { !enabled(activity, update) }
        val cacheEnabled = enabled(activity, clear)
        val shareEnabled = enabled(activity, share)
        val saveEnabled = enabled(activity, save)
        report.put("cacheEnabledDuringUpdate", cacheEnabled).put("shareEnabledDuringUpdate", shareEnabled)
            .put("saveEnabledDuringUpdate", saveEnabled)
        capture("independent-actions-pending")
        assertTrue("A GitHub read must not disable cache maintenance", cacheEnabled)
        assertTrue("A GitHub read must not disable diagnostics sharing", shareEnabled)
        assertTrue("A GitHub read must not disable diagnostics saving", saveEnabled)

        // A second real tap on the disabled update row cannot duplicate the read.
        tap(activity, update)
        SystemClock.sleep(100)
        assertEquals(1, wire.requests.get())
        click(activity, save)
        await { !activity.hasWindowFocus() }
        assertFalse("Only one diagnostics export/picker can be active", enabled(activity, share))
        assertTrue("The diagnostics picker does not own the cache action", enabled(activity, clear))
        capture("independent-actions-picker")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await { activity.hasWindowFocus() && enabled(activity, save) }
        await { contains(activity, app.getString(R.string.about_save_cancelled)) }
        assertFalse("The update is still waiting for its own response", enabled(activity, update))
        wire.release.countDown()
        await { contains(activity, "v99.0.0") && enabled(activity, update) }
        assertTrue("A later update result must keep the save cancellation result", contains(activity, app.getString(R.string.about_save_cancelled)))
        report.put("diagnosticsPickerCancelled", true).put("independentResultsPreserved", true)
            .put("requests", wire.requests.get()).put("complete", true)
        capture("independent-actions-complete")
    }

    @Test fun leavingAboutCancelsOnlyItsPendingUpdateRequest() = fixture("cancel-owner") { activity, wire, report ->
        click(activity, app.getString(R.string.about_check_update))
        assertTrue(wire.received.await(10, TimeUnit.SECONDS))
        capture("cancel-owner-pending")
        instrumentation.runOnMainSync {
            val label = app.getString(R.string.navigate_back)
            val node = find(activity.window.decorView) {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
            }
            val button = actionNode(requireNotNull(node))
            assertTrue(button.config[SemanticsActions.OnClick].action?.invoke() == true)
        }
        await { activity.isDestroyed }
        val deadline = SystemClock.elapsedRealtime() + 3_000
        while (wire.cancelled.get() == 0 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20)
        report.put("activityDestroyed", activity.isDestroyed).put("actualCallCancellationsBeforeCleanup", wire.cancelled.get())
            .put("requests", wire.requests.get()).put("bodyReleasedBeforeCheck", wire.release.count == 0L)
        assertEquals("Disposing the screen must cancel the actual pending call", 1, wire.cancelled.get())
        assertEquals(1, wire.requests.get())
        assertEquals(1L, wire.release.count)
        report.put("complete", true)
    }

    private fun fixture(name: String, work: (AboutActivity, Wire, JSONObject) -> Unit) {
        val koin = GlobalContext.get()
        val original = koin.get<OkHttpClient>()
        val wire = Wire(original)
        val report = JSONObject().put("case", name).put("evidenceRun", prefix)
            .put("complete", false).put("receiverContacted", false)
        koin.declare<OkHttpClient>(wire.client, allowOverride = true)
        try {
            ActivityScenario.launch<AboutActivity>(android.content.Intent(app, AboutActivity::class.java)).use { scenario ->
                lateinit var activity: AboutActivity
                scenario.onActivity { activity = it }
                await { activity.hasWindowFocus() && contains(activity, app.getString(R.string.about_check_update)) }
                try { work(activity, wire, report) }
                finally { wire.release.countDown() }
            }
        } finally {
            File(output, "$name.json").writeText(report.toString())
            // Cleanup belongs to this isolated client, not the app's shared pool.
            wire.close()
            koin.declare<OkHttpClient>(original, allowOverride = true)
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20)
        assertTrue("About action did not reach its required state", condition())
    }

    private fun contains(activity: AboutActivity, text: String): Boolean {
        var found = false
        instrumentation.runOnMainSync { found = find(activity.window.decorView) { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(text) } == true
        } != null }
        return found
    }

    private fun enabled(activity: AboutActivity, label: String): Boolean {
        var value = false
        instrumentation.runOnMainSync {
            val node = find(activity.window.decorView) { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true }
            if (node != null) value = actionNode(node).config.getOrNull(SemanticsProperties.Disabled) == null
        }
        return value
    }

    private fun click(activity: AboutActivity, label: String) {
        instrumentation.runOnMainSync {
            val node = find(activity.window.decorView) { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true }
            val button = actionNode(requireNotNull(node))
            assertNull("Action must be enabled: $label", button.config.getOrNull(SemanticsProperties.Disabled))
            assertTrue(button.config[SemanticsActions.OnClick].action?.invoke() == true)
        }
    }

    private fun tap(activity: AboutActivity, label: String) {
        var x = 0f; var y = 0f
        instrumentation.runOnMainSync {
            val node = requireNotNull(find(activity.window.decorView) { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true })
            val location = IntArray(2).also(activity.window.decorView::getLocationOnScreen)
            x = node.boundsInRoot.center.x + location[0]
            y = node.boundsInRoot.center.y + location[1]
        }
        val now = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).forEachIndexed { index, action ->
            MotionEvent.obtain(now, now + index * 50L, action, x, y, 0).also {
                try { instrumentation.sendPointerSync(it) } finally { it.recycle() }
            }
        }
    }

    private fun actionNode(node: SemanticsNode): SemanticsNode {
        var current: SemanticsNode? = node
        while (current != null && current.config.getOrNull(SemanticsActions.OnClick)?.action == null) current = current.parent
        return requireNotNull(current)
    }

    private fun find(view: View, predicate: (SemanticsNode) -> Boolean): SemanticsNode? {
        fun match(node: SemanticsNode): SemanticsNode? = if (predicate(node)) node else node.children.firstNotNullOfOrNull(::match)
        val owner = runCatching { view.javaClass.getMethod("getSemanticsOwner").invoke(view) as SemanticsOwner }.getOrNull()
        owner?.let { match(it.rootSemanticsNode) }?.let { return it }
        if (view is ViewGroup) for (index in 0 until view.childCount) find(view.getChildAt(index), predicate)?.let { return it }
        return null
    }

    private fun capture(name: String) {
        instrumentation.waitForIdleSync()
        // Settle the 240/300ms fades for pictures only; not a latency sample.
        SystemClock.sleep(400)
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try { File(output, "$name.png").outputStream().use { assertTrue(bitmap.compress(PNG, 100, it)) } }
        finally { bitmap.recycle() }
    }

    private class Wire(original: OkHttpClient) : AutoCloseable {
        val received = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        val cancelled = AtomicInteger()
        private val server = object : NanoHTTPD("127.0.0.1", 0) {
            override fun serve(session: IHTTPSession): Response {
                requests.incrementAndGet(); received.countDown()
                check(release.await(45, TimeUnit.SECONDS))
                return newFixedLengthResponse("{\"tag_name\":\"v99.0.0\",\"draft\":false,\"prerelease\":false}")
            }
        }.apply { start() }
        val client = original.newBuilder().connectionPool(ConnectionPool()).dispatcher(Dispatcher())
            .eventListener(object : EventListener() { override fun canceled(call: Call) { cancelled.incrementAndGet() } })
            .addInterceptor { chain ->
                val request = chain.request()
                check(request.url.host == "api.github.com") { "Unexpected network in the isolated About fixture" }
                chain.proceed(request.newBuilder().url("http://127.0.0.1:${server.listeningPort}/release").build())
            }.build()
        override fun close() {
            release.countDown(); client.dispatcher.cancelAll(); client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown(); server.stop()
        }
    }
}
