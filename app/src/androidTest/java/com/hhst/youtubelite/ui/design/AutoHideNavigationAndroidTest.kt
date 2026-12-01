package com.hhst.youtubelite.ui.design

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AutoHideNavigationAndroidTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun scrollingHidesTheBarAndReversingOrDisablingShowsItAgain() {
        val enabled = mutableStateOf(true)
        rule.setContent {
            AppTheme {
                NavigationScrollScope(enabled.value) {
                    Column(Modifier.fillMaxSize()) {
                        LazyColumn(Modifier.weight(1f).testTag("navigation-list")) {
                            items(80) { AppText("$it", Modifier.fillMaxWidth().height(56.dp)) }
                        }
                        AutoHideNavigationBar {
                            Box(Modifier.fillMaxWidth().height(56.dp).background(DesignTokens.Surface)
                                .testTag("test-bottom"))
                        }
                    }
                }
            }
        }
        rule.onNodeWithTag("test-bottom").assertIsDisplayed()
        rule.onNodeWithTag("navigation-list").performTouchInput { swipeUp() }
        rule.onNodeWithTag("test-bottom").assertIsNotDisplayed()
        rule.onNodeWithTag("navigation-list").performTouchInput { swipeDown() }
        rule.onNodeWithTag("test-bottom").assertIsDisplayed()
        rule.onNodeWithTag("navigation-list").performTouchInput { swipeUp() }
        rule.onNodeWithTag("test-bottom").assertIsNotDisplayed()
        rule.runOnIdle { enabled.value = false }
        rule.onNodeWithTag("test-bottom").assertIsDisplayed()
    }

    @Test fun aShortPageKeepsItsNavigationWhenTheGestureCannotScrollContent() {
        rule.setContent {
            AppTheme {
                NavigationScrollScope(true) {
                    Column(Modifier.fillMaxSize()) {
                        LazyColumn(Modifier.weight(1f).testTag("navigation-list")) {
                            item { AppText("1", Modifier.height(56.dp)) }
                        }
                        AutoHideNavigationBar {
                            Box(Modifier.fillMaxWidth().height(56.dp).testTag("test-bottom"))
                        }
                    }
                }
            }
        }
        rule.onNodeWithTag("navigation-list").performTouchInput { swipeUp() }
        rule.onNodeWithTag("test-bottom").assertIsDisplayed()
    }

    @Test fun returningToThePageKeepsItsHiddenBarUntilTheUserReversesScroll() {
        rule.setContent {
            AppTheme {
                NavigationScrollScope(true) {
                    Column(Modifier.fillMaxSize()) {
                        LazyColumn(Modifier.weight(1f).testTag("navigation-list")) {
                            items(80) { AppText("$it", Modifier.fillMaxWidth().height(56.dp)) }
                        }
                        AutoHideNavigationBar {
                            Box(Modifier.fillMaxWidth().height(56.dp).testTag("test-bottom"))
                        }
                    }
                }
            }
        }
        fun barHeight() = rule.onNodeWithTag("test-bottom").fetchSemanticsNode().boundsInRoot.height
        rule.onNodeWithTag("test-bottom").assertIsDisplayed()
        val shownHeight = barHeight()
        rule.onNodeWithTag("navigation-list").performTouchInput { swipeUp() }
        rule.onNodeWithTag("test-bottom").assertIsNotDisplayed()
        val hiddenHeight = barHeight()

        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()

        rule.onNodeWithTag("test-bottom").assertIsNotDisplayed()
        assertEquals("Resuming must preserve the page's measured chrome", hiddenHeight, barHeight(), .5f)
        rule.onNodeWithTag("navigation-list").performTouchInput { swipeDown() }
        rule.onNodeWithTag("test-bottom").assertIsDisplayed()
        assertEquals(shownHeight, barHeight(), .5f)
    }
}
