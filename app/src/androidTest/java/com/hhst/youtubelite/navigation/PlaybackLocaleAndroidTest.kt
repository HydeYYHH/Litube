package com.hhst.youtubelite.navigation

import android.content.Intent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.AppLocale
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.home.HomeActivity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Explicit measurement setup, before the playback matrix; no elapsed setup time is a playback sample. */
class PlaybackLocaleAndroidTest {
    @Test fun requestedPlaybackLocaleIsActuallyApplied() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val tag = InstrumentationRegistry.getArguments().getString("playbackLocale") ?: "en"
        require(tag == "en" || tag == "ar")
        instrumentation.runOnMainSync { AppLocale.apply(instrumentation.targetContext, tag) }
        val intent = Intent(instrumentation.targetContext, HomeActivity::class.java)
            .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true)
        ActivityScenario.launch<HomeActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                val direction = activity.resources.configuration.layoutDirection
                assertEquals(if (tag == "ar") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR, direction)
                assertEquals(tag, AppLocale.tag(activity))
                File(activity.filesDir, "playback-locale-environment.json").writeText(JSONObject()
                    .put("requestedTag", tag).put("actualTag", AppLocale.tag(activity))
                    .put("layoutDirection", direction).put("includedInPlaybackLatency", false).toString())
            }
        }
    }
}
