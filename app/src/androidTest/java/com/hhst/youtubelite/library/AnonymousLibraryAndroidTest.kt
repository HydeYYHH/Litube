package com.hhst.youtubelite.library

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.MediaSession
import org.junit.Assume.*
import org.junit.Rule
import org.junit.Test

class AnonymousLibraryAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun deviceLibraryDoesNotOfferAccountOnlyMenuRows() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("network") == "1")
        assumeFalse(MediaSession.signedIn())
        ActivityScenario.launch<YouActivity>(YouActivity.intent(ApplicationProvider.getApplicationContext(), false)).use {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            compose.waitUntil(10_000) { compose.onAllNodesWithText(context.getString(R.string.ui_on_this_device)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(context.getString(R.string.a11y_more)).performClick()
            compose.onNodeWithText(context.getString(R.string.ui_sign_in)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.ui_sign_out)).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.ui_switch_account)).assertDoesNotExist()
        }
    }
}
