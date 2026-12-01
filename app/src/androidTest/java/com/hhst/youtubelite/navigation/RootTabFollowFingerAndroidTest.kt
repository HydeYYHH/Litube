package com.hhst.youtubelite.navigation
import android.graphics.Bitmap.CompressFormat.PNG

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.InputDevice
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hhst.youtubelite.core.AppLocale
import com.hhst.youtubelite.core.SystemAnimationsRule
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MemoryAuthStore
import com.hhst.youtubelite.data.media.PreferencesAuthStore
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.library.YouActivity
import com.hhst.youtubelite.music.MusicActivity
import com.hhst.youtubelite.shorts.ShortsActivity
import com.hhst.youtubelite.subscriptions.SubscriptionsActivity
import com.hhst.youtubelite.ui.components.MainTab
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpReply
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext
import kotlin.math.abs

/** Real input, real Compose clocks and real windows across every visible root destination. */
@SdkSuppress(minSdkVersion = 28)
class RootTabFollowFingerAndroidTest {
    @get:Rule val animations = SystemAnimationsRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val roots = ConcurrentHashMap<MainTab, Activity>()
    private fun tab(activity: Activity): MainTab? = when (activity) {
        is HomeActivity -> MainTab.Home
        is MusicActivity -> MainTab.Music
        is ShortsActivity -> MainTab.Shorts
        is SubscriptionsActivity -> MainTab.Subscriptions
        is YouActivity -> MainTab.You
        else -> null
    }

    @Test fun everyRootFollowsHeldMovesCancelsAndCommitsInLtr() = checkMatrix(rtl = false)
    @Test fun everyRootFollowsHeldMovesCancelsAndCommitsInRtl() = checkMatrix(rtl = true)

    private fun checkMatrix(rtl: Boolean) {
        val context = instrumentation.targetContext
        val preferences = GlobalContext.get().get<ExtensionManager>()
        val oldHidden = preferences.isEnabled(PreferenceKeys.ENABLE_HIDE_SHORTS)
        val oldLanguage = AppLocale.tag(context)
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val callback = ActivityLifecycleCallback { activity, stage ->
            tab(activity)?.let { owner ->
                if (stage == Stage.CREATED) {
                    roots[owner] = activity
                } else if (stage == Stage.DESTROYED) roots.remove(owner, activity)
            }
        }
        val report = JSONArray()
        instrumentation.runOnMainSync {
            AppLocale.apply(context, if (rtl) "ar" else "en")
            monitor.addLifecycleCallback(callback)
        }
        try {
            for (signedIn in listOf(false, true)) for (hideShorts in listOf(false, true)) {
                MediaSession.initialize(MemoryAuthStore())
                if (signedIn) MediaSession.completeSignIn(WebSession("SAPISID=matrix-fixture"), object : HttpClient {
                    override fun execute(request: HttpRequest) = HttpReply(200,
                        """{"accountItem":{"accountId":"matrix","accountName":{"simpleText":"Matrix account"},"isSelected":true}}""")
                })
                instrumentation.runOnMainSync { preferences.setEnabled(PreferenceKeys.ENABLE_HIDE_SHORTS, hideShorts) }
                val expected = buildList {
                    add(MainTab.Home); add(MainTab.Music)
                    if (!hideShorts) add(MainTab.Shorts)
                    if (signedIn) add(MainTab.Subscriptions)
                    add(MainTab.You)
                }
                val intent = Intent(context, HomeActivity::class.java)
                    .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)
                    .putExtra(HomeActivity.EXTRA_SIGNED_IN, signedIn)
                try {
                    ActivityScenario.launch<HomeActivity>(intent).use { source ->
                        source.onActivity { assertEquals(if (rtl) 1 else 0, it.resources.configuration.layoutDirection) }
                        expected.zipWithNext().forEach { (from, to) ->
                            sample(report, from, to, forward = true, rtl, signedIn, hideShorts)
                        }
                        expected.asReversed().zipWithNext().forEach { (from, to) ->
                            sample(report, from, to, forward = false, rtl, signedIn, hideShorts)
                        }
                    }
                } finally { finishRoots() }
            }
        } finally {
            finishRoots()
            instrumentation.runOnMainSync {
                monitor.removeLifecycleCallback(callback)
                preferences.setEnabled(PreferenceKeys.ENABLE_HIDE_SHORTS, oldHidden)
                AppLocale.apply(context, oldLanguage)
            }
            MediaSession.initialize(PreferencesAuthStore(context)) {
                preferences.isEnabled(PreferenceKeys.PRIVATE_BROWSING)
            }
            File(context.filesDir, "root-tab-follow-finger-${if (rtl) "rtl" else "ltr"}.json").writeText(report.toString())
        }
    }

    private fun sample(report: JSONArray, from: MainTab, to: MainTab, forward: Boolean,
                       rtl: Boolean, signedIn: Boolean, hideShorts: Boolean) {
        val source = requireNotNull(roots[from])
        await { source.hasWindowFocus() }
        val view = source.window.decorView
        val tag = when(from) {
            MainTab.Home -> "nav-Home"
            MainTab.Music -> "music-nav-Home"
            MainTab.Shorts -> "shorts-screen"
            else -> "main-nav-Home"
        }
        var origin = 0f
        await { taggedX(view,tag)?.also { origin=it } != null }
        val sign = if (forward != rtl) -1f else 1f
        val density = source.resources.displayMetrics.density
        val top = ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.systemBars())?.top ?: 0
        val y = top + 28f * density
        val start = view.width * if (sign < 0) .8f else .2f
        val name = "${from.name}-${to.name}-$signedIn-$hideShorts-$rtl"
        val samples = JSONArray()
        var down = 0L
        var held = false
        var inputAt = 0L
        fun send(action: Int, fraction: Float) {
            if(action == MotionEvent.ACTION_DOWN) { down=SystemClock.uptimeMillis(); held=true }
            inputAt = SystemClock.elapsedRealtimeNanos()
            instrumentation.runOnMainSync {
                val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,start+view.width*fraction*sign,y,0)
                event.source=InputDevice.SOURCE_TOUCHSCREEN
                try { view.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(16)
            if(action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) held=false
        }
        fun assertHeld(fraction: Float) {
            val expected=origin+view.width*fraction*sign
            val requestedAt=inputAt
            var actual=Float.NaN
            await("$name held=$fraction expectedX=$expected; tag=$tag origin=$origin y=$y viewport=${view.width}x${view.height}") {
                taggedX(view,tag)?.also { actual=it }?.let { abs(it-expected)<=2f } == true
            }
            assertTrue("$name must stay on its source while held",source.hasWindowFocus())
            samples.put(JSONObject().put("fraction",fraction).put("expectedX",expected).put("actualX",actual)
                .put("observedLatencyMs",(SystemClock.elapsedRealtimeNanos()-requestedAt)/1e6))
        }
        val video=DisplayMotionRecording("follow-"+name).use { recording ->
            try {
                // A reversed held drag must settle back without opening a destination.
                send(MotionEvent.ACTION_DOWN,0f)
                send(MotionEvent.ACTION_MOVE,.12f);assertHeld(.12f)
                send(MotionEvent.ACTION_MOVE,.02f);assertHeld(.02f)
                send(MotionEvent.ACTION_UP,.02f)
                await { taggedX(view,tag)?.let { abs(it-origin)<=2f } == true }
                assertTrue(source.hasWindowFocus())
                // Two held positions establish travel ratio before the commit, including first visits.
                send(MotionEvent.ACTION_DOWN,0f)
                send(MotionEvent.ACTION_MOVE,.25f);assertHeld(.25f)
                send(MotionEvent.ACTION_MOVE,.35f);assertHeld(.35f)
                val image=instrumentation.uiAutomation.takeScreenshot()
                if(image!=null) {
                    File(instrumentation.targetContext.filesDir,"root-held-"+name+".png").outputStream().use {
                        image.compress(PNG,100,it)
                    }
                    image.recycle()
                }
                send(MotionEvent.ACTION_MOVE,.6f)
                send(MotionEvent.ACTION_UP,.6f)
                await { roots[to]?.hasWindowFocus()==true }
                SystemClock.sleep(300)
                recording.stop()
            } finally { if(held) send(MotionEvent.ACTION_CANCEL,0f) }
        }
        report.put(JSONObject().put("path",name).put("video",video.absolutePath).put("heldSamples",samples)
            .put("targetFocused",roots[to]?.hasWindowFocus()==true))
    }

    private fun taggedX(view: View, tag: String): Float? {
        fun node(root: SemanticsNode): SemanticsNode? =
            if(root.config.getOrNull(SemanticsProperties.TestTag)==tag) root
            else root.children.firstNotNullOfOrNull(::node)
        val owner=runCatching { view.javaClass.getMethod("getSemanticsOwner").invoke(view) as SemanticsOwner }.getOrNull()
        owner?.let { node(it.rootSemanticsNode) }?.let { return it.positionInWindow.x }
        if(view is ViewGroup) for(i in 0 until view.childCount) taggedX(view.getChildAt(i),tag)?.let { return it }
        return null
    }

    private fun await(description: String = "Root navigation must reach and focus the expected destination", condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 20_000L
        var ready = false
        while (!ready && SystemClock.elapsedRealtime() < until) {
            instrumentation.runOnMainSync { ready = condition() }
            if (!ready) SystemClock.sleep(20)
        }
        assertTrue(description, ready)
    }

    private fun finishRoots() = instrumentation.runOnMainSync {
        roots.values.toList().forEach { it.window.decorView.foreground = null; if (!it.isDestroyed) it.finish() }
        roots.clear()
    }
}
