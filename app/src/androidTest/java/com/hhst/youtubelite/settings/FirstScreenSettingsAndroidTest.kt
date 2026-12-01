package com.hhst.youtubelite.settings

import android.content.Context
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.settings.domain.SettingsPage
import com.hhst.youtubelite.ui.components.MainTab
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

class FirstScreenSettingsAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun selectingEveryExistingMainScreenPersistsAndRestoresItsRadioSelection() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = GlobalContext.get().get<ExtensionManager>()
        val original = manager.firstScreen()
        val originalToggles = manager.allPreferences()
        try {
            ActivityScenario.launch<SettingsActivity>(SettingsActivity.intent(context, SettingsPage.General)).use { host ->
                for (screen in MainTab.entries) {
                    compose.onNodeWithTag("settings-row-first-screen").performScrollTo().performClick()
                    compose.onNodeWithTag("first-screen-dialog-option-${screen.ordinal}").performClick()
                    compose.waitForIdle()
                    assertEquals(screen, manager.firstScreen())
                    assertEquals(originalToggles, manager.allPreferences())
                    host.recreate()
                    compose.onNodeWithTag("settings-row-first-screen").performScrollTo().performClick()
                    compose.onNodeWithTag("first-screen-dialog-option-${screen.ordinal}").assertIsSelected()
                    // Selecting the current value also closes the dialog without changing other settings.
                    compose.onNodeWithTag("first-screen-dialog-option-${screen.ordinal}").performClick()
                }
            }
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync { manager.setFirstScreen(original) }
        }
    }
}
