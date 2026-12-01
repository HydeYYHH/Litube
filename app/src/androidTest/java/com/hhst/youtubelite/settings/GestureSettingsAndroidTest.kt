package com.hhst.youtubelite.settings

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.settings.domain.SettingsPage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

class GestureSettingsAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun everyPlayerGestureEditsOnlyItsOwnTwoScopesAndSurvivesRecreation() = withPreferences { prefs ->
        val context = ApplicationProvider.getApplicationContext<Context>()
        val rows = listOf(
            PreferenceKeys.GESTURE_TAP_WINDOWED to PreferenceKeys.GESTURE_TAP_FULLSCREEN,
            PreferenceKeys.GESTURE_DOUBLE_TAP_WINDOWED to PreferenceKeys.GESTURE_DOUBLE_TAP_FULLSCREEN,
            PreferenceKeys.GESTURE_LONG_PRESS_WINDOWED to PreferenceKeys.GESTURE_LONG_PRESS_FULLSCREEN,
            PreferenceKeys.GESTURE_BRIGHTNESS_WINDOWED to PreferenceKeys.GESTURE_BRIGHTNESS_FULLSCREEN,
            PreferenceKeys.GESTURE_VOLUME_WINDOWED to PreferenceKeys.GESTURE_VOLUME_FULLSCREEN,
            PreferenceKeys.GESTURE_SEEK_WINDOWED to PreferenceKeys.GESTURE_SEEK_FULLSCREEN,
            PreferenceKeys.GESTURE_FULLSCREEN_WINDOWED to PreferenceKeys.GESTURE_FULLSCREEN_FULLSCREEN,
        )
        ActivityScenario.launch<SettingsActivity>(SettingsActivity.intent(context)).use { host ->
            compose.onNodeWithTag("settings-row-gestures").performScrollTo().performClick()
            for ((windowed, fullscreen) in rows) {
                val unrelated = prefs.allPreferences() - setOf(windowed, fullscreen)
                val windowedToggle = compose.onNodeWithTag("gesture-toggle-$windowed")
                val fullscreenToggle = compose.onNodeWithTag("gesture-toggle-$fullscreen")
                for ((expectWindowed, expectFullscreen) in listOf(
                    true to false,
                    true to true,
                    false to true,
                    false to false,
                )) {
                    if (prefs.isEnabled(windowed) != expectWindowed) windowedToggle.performScrollTo().performClick()
                    if (prefs.isEnabled(fullscreen) != expectFullscreen) fullscreenToggle.performScrollTo().performClick()
                    compose.runOnIdle {
                        assertEquals(expectWindowed, prefs.isEnabled(windowed))
                        assertEquals(expectFullscreen, prefs.isEnabled(fullscreen))
                        assertEquals(unrelated, prefs.allPreferences() - setOf(windowed, fullscreen))
                    }
                    if (expectWindowed) windowedToggle.assertIsOn() else windowedToggle.assertIsOff()
                    if (expectFullscreen) fullscreenToggle.assertIsOn() else fullscreenToggle.assertIsOff()
                }
                windowedToggle.performScrollTo().performClick()
                fullscreenToggle.performScrollTo().performClick()
                host.recreate()
                compose.onNodeWithTag("settings-page-gestures").assertIsDisplayed()
                compose.onNodeWithTag("gesture-toggle-$windowed").performScrollTo().assertIsOn()
                compose.onNodeWithTag("gesture-toggle-$fullscreen").performScrollTo().assertIsOn()
            }
        }
    }

    @Test fun miniAndNavigationSwitchesPersistWithoutChangingPlayerGestureScopes() = withPreferences { prefs ->
        val context = ApplicationProvider.getApplicationContext<Context>()
        val keys = listOf(PreferenceKeys.GESTURE_MINI_MOVE_RESIZE, PreferenceKeys.GESTURE_MINI_COLLAPSE,
            PreferenceKeys.AUTO_HIDE_NAVIGATION)
        val playerGestures = PreferenceKeys.GESTURE_KEYS.associateWith(prefs::isEnabled)
        ActivityScenario.launch<SettingsActivity>(SettingsActivity.intent(context, SettingsPage.Gestures)).use { host ->
            for (key in keys) {
                val old = prefs.isEnabled(key)
                compose.onNodeWithTag("settings-toggle-$key").performScrollTo().performClick()
                compose.runOnIdle { assertEquals(!old, prefs.isEnabled(key)) }
                host.recreate()
                val row = compose.onNodeWithTag("settings-toggle-$key").performScrollTo()
                if (old) row.assertIsOff() else row.assertIsOn()
                assertEquals(playerGestures, PreferenceKeys.GESTURE_KEYS.associateWith(prefs::isEnabled))
            }
        }
    }

    private fun withPreferences(block: (ExtensionManager) -> Unit) {
        val prefs = GlobalContext.get().get<ExtensionManager>()
        val original = prefs.allPreferences()
        try { block(prefs) }
        finally { InstrumentationRegistry.getInstrumentation().runOnMainSync { prefs.importPreferences(original, null) } }
    }
}
