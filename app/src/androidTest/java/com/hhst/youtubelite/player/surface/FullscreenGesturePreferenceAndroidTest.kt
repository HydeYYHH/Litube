package com.hhst.youtubelite.player.surface

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.R
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.player.PlayerUiState
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

class FullscreenGesturePreferenceAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun eachFullscreenSwipeScopeCanBeDisabledWhileItsButtonRemainsUsable() {
        val prefs = GlobalContext.get().get<ExtensionManager>()
        val keys = listOf(PreferenceKeys.GESTURE_FULLSCREEN_WINDOWED, PreferenceKeys.GESTURE_FULLSCREEN_FULLSCREEN)
        val original = keys.associateWith(prefs::isEnabled)
        val calls = mutableListOf<String>()
        val state = mutableStateOf(PlayerUiState(visible = true, controlsVisible = true, prepared = true))
        try {
            compose.setContent { AppTheme {
                PlayerSurface(state.value,
                    remember { mutableStateOf(0L) }, remember { mutableStateOf(0L) },
                    remember { mutableStateOf(null) }, remember { mutableStateOf(null) },
                    remember { mutableStateOf(emptyList()) },
                    proxyActions("FullscreenPreferenceActions") { method, _ ->
                        if (method.startsWith("onFullscreen")) calls += method
                    }, {}, {},
                    zoneEnabled = { zone -> prefs.isEnabled(PlayerViewModel.gesturePrefKey(zone, state.value.fullscreen)) },
                    managedByHost = true, modifier = Modifier.fillMaxSize().testTag("gesture-player"))
            } }
            for (fullscreen in listOf(false, true)) {
                val key = if (fullscreen) PreferenceKeys.GESTURE_FULLSCREEN_FULLSCREEN else PreferenceKeys.GESTURE_FULLSCREEN_WINDOWED
                compose.runOnIdle {
                    state.value = state.value.copy(fullscreen = fullscreen)
                    prefs.setEnabled(key, false)
                    calls.clear()
                }
                swipeUp()
                compose.runOnIdle { assertEquals(emptyList<String>(), calls) }
                compose.onNodeWithContentDescription(compose.activity.getString(R.string.action_fullscreen)).performClick()
                compose.runOnIdle { assertEquals(listOf("onFullscreenToggle"), calls) }
                compose.runOnIdle { prefs.setEnabled(key, true); calls.clear() }
                swipeUp()
                compose.runOnIdle {
                    assertEquals(listOf(if (fullscreen) "onFullscreenSwipeExit" else "onFullscreenToggle"), calls)
                }
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { prefs.importPreferences(original, null) }
        }
    }

    private fun swipeUp() {
        compose.onNodeWithTag("gesture-player").performTouchInput {
            swipe(Offset(center.x, height * .75f), Offset(center.x, height * .2f), 300)
        }
        compose.waitForIdle()
    }
}
