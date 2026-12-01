package com.hhst.youtubelite.ui.design

import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MotionScaleAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun shell(command: String): String {
        val fd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes().decodeToString().trim() }
    }

    @Test fun motionScaleFollowsTheSystemAnimatorScale() {
        val original = shell("settings get global animator_duration_scale")
        try {
            // A fresh activity per scale: AppTheme reads the setting when it resumes.
            listOf("0" to 0, "0.5" to 300, "1" to 300, "2" to 300).forEach { (scale, expectedMs) ->
                shell("settings put global animator_duration_scale $scale")
                val reported = intArrayOf(-1)
                ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        activity.setContent {
                            AppTheme {
                                reported[0] = motionDuration(300, LocalMotionScale.current)
                                Box(Modifier.testTag("motion-probe"))
                            }
                        }
                    }
                    compose.waitUntil(10_000) { reported[0] == expectedMs }
                    compose.onNodeWithTag("motion-probe").assertExists()
                    assertEquals("scale $scale", expectedMs, reported[0])
                }
            }
        } finally {
            if (original.isBlank() || original == "null") shell("settings delete global animator_duration_scale")
            else shell("settings put global animator_duration_scale $original")
        }
    }
    @Test fun composeAppliesTheDurationScaleExactlyOnce() = runBlocking {
        for (scale in listOf(0f, 0.5f, 1f, 2f)) {
            val clock = BroadcastFrameClock()
            val durationScale = object : MotionDurationScale {
                override val scaleFactor = scale
            }
            var frameMs = 0L
            var finishedAt = -1L
            val animation = launch(clock + durationScale) {
                Animatable(0f).animateTo(1f,
                    tween(motionDuration(300, scale)))
                finishedAt = frameMs
            }
            yield()
            while (!animation.isCompleted && frameMs <= 1000L) {
                clock.sendFrame(frameMs * 1_000_000)
                yield()
                if (!animation.isCompleted) frameMs += 10
            }
            animation.cancel()
            assertEquals("scale $scale", (300 * scale).toLong(), finishedAt)
        }
    }

}
