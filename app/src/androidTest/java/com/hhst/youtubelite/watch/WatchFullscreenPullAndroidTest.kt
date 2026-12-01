package com.hhst.youtubelite.watch

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.player.surface.FullscreenSwipeHandle
import com.hhst.youtubelite.ui.design.rememberContentPreference
import com.hhst.youtubelite.watch.presentation.watchFullscreenPull
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

class WatchFullscreenPullAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun returningToZeroStillReleasesThePullAndTheNextGestureStartsCleanly() {
        val drags = mutableListOf<Float>()
        val releases = mutableListOf<Float>()
        val handle = FullscreenSwipeHandle().apply {
            dragContentPull = { drags += it }
            releaseContentPull = { distance, _ -> releases += distance; true }
        }
        compose.setContent {
            Box(Modifier.size(320.dp, 600.dp).then(watchFullscreenPull(handle, true) { 1 })) {
                LazyColumn(Modifier.fillMaxSize().testTag("pull-list")) {
                    item { Box(Modifier.fillMaxWidth().height(1600.dp)) }
                }
            }
        }
        val list = compose.onNodeWithTag("pull-list")
        list.performTouchInput {
            val start = Offset(center.x, height * .25f)
            down(start)
            moveTo(start + Offset(0f, height * .3f), 200)
            moveTo(start, 200)
            up()
        }
        compose.runOnIdle {
            assertTrue("The container must have received a pull", drags.any { it > 0f })
            assertEquals("Reversing to zero still ends the host gesture", 1, releases.size)
            assertEquals(0f, releases.single(), .01f)
        }
        list.performTouchInput {
            val start = Offset(center.x, height * .25f)
            down(start)
            moveTo(start + Offset(0f, height * .3f), 200)
            up()
        }
        compose.runOnIdle {
            assertEquals(2, releases.size)
            assertTrue("The next pull has independent positive travel", releases.last() < 0f)
        }
    }

    @Test fun persistedWindowedPreferenceCancelsAnActivePullAndAllowsReenablingIt() {
        val prefs = GlobalContext.get().get<ExtensionManager>()
        val key = PreferenceKeys.GESTURE_FULLSCREEN_WINDOWED
        val original = prefs.isEnabled(key)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val drags = mutableListOf<Float>()
        val releases = mutableListOf<Float>()
        val ends = mutableListOf<Boolean>()
        val handle = FullscreenSwipeHandle().apply {
            dragContentPull = { drags += it }
            releaseContentPull = { distance, _ -> releases += distance; true }
            end = { ends += it }
        }
        try {
            instrumentation.runOnMainSync { prefs.setEnabled(key, true) }
            compose.setContent {
                val enabled = rememberContentPreference(key, true)
                Box(Modifier.size(320.dp, 600.dp).then(watchFullscreenPull(handle, enabled) { 1 })) {
                    LazyColumn(Modifier.fillMaxSize().testTag("pull-list")) {
                        item { Box(Modifier.fillMaxWidth().height(1600.dp)) }
                    }
                }
            }
            val list = compose.onNodeWithTag("pull-list")
            list.performTouchInput {
                down(Offset(center.x, height * .25f))
                moveTo(Offset(center.x, height * .55f), 200)
            }
            compose.runOnIdle { assertTrue(drags.any { it > 0f }) }
            instrumentation.runOnMainSync { prefs.setEnabled(key, false) }
            compose.waitForIdle()
            list.performTouchInput { up() }
            compose.runOnIdle {
                assertEquals(listOf(false), ends)
                assertTrue(releases.isEmpty())
                drags.clear()
            }
            list.performTouchInput { swipe(Offset(center.x, height * .25f), Offset(center.x, height * .55f), 300) }
            compose.runOnIdle {
                assertTrue("Disabled content pull must not animate the fullscreen host", drags.isEmpty())
                assertTrue(releases.isEmpty())
            }
            instrumentation.runOnMainSync { prefs.setEnabled(key, true) }
            compose.waitForIdle()
            list.performTouchInput { swipe(Offset(center.x, height * .25f), Offset(center.x, height * .55f), 300) }
            compose.runOnIdle {
                assertTrue(drags.any { it > 0f })
                assertEquals(1, releases.size)
                assertTrue(releases.single() < 0f)
            }
        } finally { instrumentation.runOnMainSync { prefs.setEnabled(key, original) } }
    }
}
