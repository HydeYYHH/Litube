package com.hhst.youtubelite.content

import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.home.domain.HomeAction
import com.hhst.youtubelite.home.presentation.HomeViewModel
import com.hhst.youtubelite.settings.SettingsActivity
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

class KeywordPolicyRefreshAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test fun aForegroundRuleChangeRetiresTheOldModelAndRestorationCannotResurrectItsRows() = withOriginalRules {
        ActivityScenario.launch<HomeActivity>(homeIntent()).use { host ->
            compose.onNodeWithText(BUNNY_TITLE).assertIsDisplayed()
            lateinit var original: HomeActivity
            lateinit var model: HomeViewModel
            lateinit var modelJob: Job
            host.onActivity {
                original = it
                model = it.homeViewModel
                modelJob = requireNotNull(model.viewModelScope.coroutineContext[Job])
                model.onAction(HomeAction.QueryChanged("retained query"))
                model.onAction(HomeAction.Refresh)
                assertTrue(modelJob.isActive)
            }
            instrumentation.runOnMainSync { KeywordFilters.update(KeywordFilterRules(true, listOf("Big Buck Bunny"))) }
            awaitReplacement(host, original)
            host.onActivity {
                assertNotSame(model, it.homeViewModel)
                assertTrue("Retired requests must be cancelled before the new page can draw", modelJob.isCancelled)
                assertEquals("retained query", it.homeViewModel.uiState.value.query)
            }
            assertFilteredHome()
            host.recreate()
            assertFilteredHome()
            host.onActivity { assertEquals("retained query", it.homeViewModel.uiState.value.query) }
        }
    }

    @Test fun changingRulesBehindSettingsRetiresTheBackStackPageBeforeItReturns() = withOriginalRules {
        ActivityScenario.launch<HomeActivity>(homeIntent()).use { host ->
            compose.onNodeWithText(BUNNY_TITLE).assertIsDisplayed()
            lateinit var original: HomeActivity
            lateinit var model: HomeViewModel
            lateinit var modelJob: Job
            val monitor = instrumentation.addMonitor(SettingsActivity::class.java.name, null, false)
            var settings: SettingsActivity? = null
            try {
                host.onActivity {
                    original = it
                    model = it.homeViewModel
                    modelJob = requireNotNull(model.viewModelScope.coroutineContext[Job])
                    it.startActivity(SettingsActivity.intent(it))
                }
                settings = monitor.waitForActivityWithTimeout(10_000) as? SettingsActivity
                    ?: error("Settings did not open")
                compose.onNodeWithTag("settings-page-home").assertIsDisplayed()
                instrumentation.runOnMainSync {
                    assertFalse(original.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                    KeywordFilters.update(KeywordFilterRules(true, listOf("Big Buck Bunny")))
                }
                compose.waitForIdle()
                instrumentation.runOnMainSync {
                    assertFalse(original.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                    assertSame("A paused page refreshes when it returns", model, original.homeViewModel)
                    assertFalse(original.isDestroyed)
                    assertFalse("The covered page must not retire its ViewModel before returning", modelJob.isCancelled)
                }
                compose.onNodeWithContentDescription(context.getString(R.string.a11y_back)).performClick()
                awaitReplacement(host, original)
                host.onActivity {
                    assertNotSame(model, it.homeViewModel)
                    assertTrue(modelJob.isCancelled)
                }
                assertFilteredHome()
                host.recreate()
                assertFilteredHome()
            } finally {
                instrumentation.runOnMainSync { settings?.finish() }
                instrumentation.removeMonitor(monitor)
            }
        }
    }

    private fun assertFilteredHome() {
        compose.onNodeWithTag("home-screen").assertIsDisplayed()
        compose.onNodeWithTag("feed-item-bunny", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(BUNNY_TITLE, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(DREAM_TITLE).assertIsDisplayed()
    }

    private fun awaitReplacement(host: ActivityScenario<HomeActivity>, original: HomeActivity) {
        compose.waitUntil(timeoutMillis = 10_000) {
            var replaced = false
            host.onActivity { replaced = it !== original && it.lifecycle.currentState == Lifecycle.State.RESUMED }
            replaced
        }
        compose.waitForIdle()
    }

    private fun homeIntent() = Intent(context, HomeActivity::class.java)
        .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)
        .putExtra(HomeActivity.EXTRA_SCENARIO, "feed")
        .putExtra(HomeActivity.EXTRA_SIGNED_IN, false)

    private fun withOriginalRules(block: () -> Unit) {
        GlobalContext.get().get<ExtensionManager>()
        val original = KeywordFilters.state.value.rules
        try {
            instrumentation.runOnMainSync { KeywordFilters.update(KeywordFilterRules()) }
            block()
        } finally { instrumentation.runOnMainSync { KeywordFilters.update(original) } }
    }

    companion object {
        private const val BUNNY_TITLE = "Big Buck Bunny | A short film by the Blender Foundation"
        private const val DREAM_TITLE = "Elephants Dream — the world's first open movie"
    }
}
