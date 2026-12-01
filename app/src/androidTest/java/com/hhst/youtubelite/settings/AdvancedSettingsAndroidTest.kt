package com.hhst.youtubelite.settings

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

class AdvancedSettingsAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<AdvancedActivity>()

    @Test fun gestureShortcutOpensTheCentralPageAndBackUsesSettingsNavigation() {
        compose.onNodeWithTag("advanced-row-gestures").performScrollTo().performClick()
        compose.onNodeWithTag("settings-page-gestures").assertIsDisplayed()
        compose.onNodeWithTag("gesture-${PreferenceKeys.GESTURE_TAP_WINDOWED}").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("settings-page-home").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("advanced-screen")
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithTag("advanced-screen").assertIsDisplayed()
    }

    @Test fun togglesReflectTheirPersistedStateWithoutLeavingTheScreen() {
        val prefs = GlobalContext.get().get<ExtensionManager>()
        val key = PreferenceKeys.ENABLE_DISPLAY_DISLIKES
        val original = prefs.isEnabled(key)
        try {
            compose.runOnUiThread { prefs.setEnabled(key, false) }
            val row = compose.onNodeWithTag("settings-toggle-$key")
            row.performScrollTo().assertIsOff().performClick().assertIsOn()
            compose.runOnUiThread { check(prefs.isEnabled(key)) }
            row.performClick().assertIsOff()
        } finally { compose.runOnUiThread { prefs.setEnabled(key, original) } }
    }
}
