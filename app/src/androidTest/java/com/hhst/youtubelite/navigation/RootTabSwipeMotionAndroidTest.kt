package com.hhst.youtubelite.navigation

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.MotionEvent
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

/** Real input, real Compose clocks and real windows across every visible root destination. */
@SdkSuppress(minSdkVersion = 28)
class RootTabSwipeMotionAndroidTest {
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

    @Test fun allRootSwipesUseConsistentMotionAndOrderInLtr() = checkMatrix(rtl = false)
    @Test fun allRootSwipesMirrorTheirMotionAndOrderInRtl() = checkMatrix(rtl = true)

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
                    activity.window.decorView.foreground = ColorDrawable(Color.BLUE)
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
            File(context.filesDir, "root-tab-swipe-motion-${if (rtl) "rtl" else "ltr"}.json").writeText(report.toString())
        }
    }

    private fun sample(report: JSONArray, from: MainTab, to: MainTab, forward: Boolean,
                       rtl: Boolean, signedIn: Boolean, hideShorts: Boolean) {
        val source = requireNotNull(roots[from])
        await { source.hasWindowFocus() }
        instrumentation.runOnMainSync {
            source.window.decorView.foreground = ColorDrawable(Color.RED)
            roots[to]?.window?.decorView?.foreground = ColorDrawable(Color.BLUE)
        }
        val right = forward != rtl
        val name = "${from.name}-${to.name}-$signedIn-$hideShorts-$rtl"
        val video = DisplayMotionRecording(name).use { recording ->
            SystemClock.sleep(500)
            swipe(source, left = right)
            await { roots[to]?.hasWindowFocus() == true }
            SystemClock.sleep(500)
            recording.stop()
        }
        var mixed = 0
        var lastIncoming = 0
        val frames = JSONArray()
        DisplayMotionRecording.frames(video) { _, timeUs, bitmap ->
            val red = mutableListOf<Int>(); val blue = mutableListOf<Int>()
            for (x in 0 until bitmap.width) {
                val color = bitmap.getPixel(x, bitmap.height / 2)
                if (Color.red(color) > 180 && Color.green(color) < 60 && Color.blue(color) < 60) red += x
                if (Color.blue(color) > 180 && Color.green(color) < 60 && Color.red(color) < 60) blue += x
            }
            lastIncoming = blue.size
            frames.put(JSONObject().put("atUs", timeUs).put("red", red.size).put("blue", blue.size))
            if (red.size >= 3 && blue.size >= 3) {
                mixed++
                assertTrue("$name has the wrong physical direction", if (right) blue.average() > red.average() else blue.average() < red.average())
            }
        }
        report.put(JSONObject().put("path", name).put("video", video.absolutePath).put("mixedFrames", mixed).put("frames", frames))
        assertTrue("$name must expose intermediate movement", mixed > 0)
        assertTrue("$name must finish on its target window", lastIncoming >= 300)
    }

    private fun swipe(activity: Activity, left: Boolean) {
        val view = activity.window.decorView
        val density = activity.resources.displayMetrics.density
        val top = ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.systemBars())?.top ?: 0
        val y = top + 28f * density
        val start = view.width * if (left) .8f else .2f
        val end = view.width * if (left) .2f else .8f
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) = instrumentation.runOnMainSync {
            MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).let { event ->
                try { view.dispatchTouchEvent(event) } finally { event.recycle() }
            }
        }
        send(MotionEvent.ACTION_DOWN, start)
        for (step in 1..12) { SystemClock.sleep(16); send(MotionEvent.ACTION_MOVE, start + (end - start) * step / 12f) }
        send(MotionEvent.ACTION_UP, end)
    }

    private fun await(condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 20_000L
        var ready = false
        while (!ready && SystemClock.elapsedRealtime() < until) {
            instrumentation.runOnMainSync { ready = condition() }
            if (!ready) SystemClock.sleep(20)
        }
        assertTrue("Root navigation must reach and focus the expected destination", ready)
    }

    private fun finishRoots() = instrumentation.runOnMainSync {
        roots.values.toList().forEach { it.window.decorView.foreground = null; if (!it.isDestroyed) it.finish() }
        roots.clear()
    }
}
