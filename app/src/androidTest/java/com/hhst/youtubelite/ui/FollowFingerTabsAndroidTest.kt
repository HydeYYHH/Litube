package com.hhst.youtubelite.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.components.SwipeTabs
import com.hhst.youtubelite.ui.components.mainTabSwipe
import com.hhst.youtubelite.ui.theme.AppTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

class FollowFingerTabsAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun rootSwipeMovesBeforeReleaseInLtr() = rootSwipe(false, false)
    @Test fun rootSwipeMovesBeforeReleaseInRtl() = rootSwipe(true, false)
    @Test fun rootSwipeReversesAndCancelsInLtr() = rootSwipe(false, true)
    @Test fun rootSwipeReversesAndCancelsInRtl() = rootSwipe(true, true)
    @Test fun rootSwipeTakesOverAnUnfinishedReboundInLtr() = rebound(false)
    @Test fun rootSwipeTakesOverAnUnfinishedReboundInRtl() = rebound(true)

    private fun rebound(rtl: Boolean) {
        val selected = mutableListOf<MainTab>()
        compose.mainClock.autoAdvance = false
        compose.setContent { AppTheme {
            CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                Box(Modifier.size(360.dp, 600.dp).testTag("swipe-viewport")) {
                    Box(Modifier.fillMaxSize().mainTabSwipe(MainTab.Music, false, onSelect = selected::add)) {
                        Box(Modifier.absoluteOffset(160.dp, 240.dp).size(20.dp).testTag("swipe-marker"))
                    }
                }
            }
        } }
        compose.mainClock.advanceTimeBy(100)
        val viewport = compose.onNodeWithTag("swipe-viewport")
        val marker = compose.onNodeWithTag("swipe-marker")
        val origin = marker.fetchSemanticsNode().positionInRoot.x
        val width = viewport.fetchSemanticsNode().boundsInRoot.width
        val start = Offset(width*.5f, 200f)
        val direction = if (rtl) 1f else -1f
        viewport.performTouchInput { down(start); moveBy(Offset(width*.1f*direction,0f),80); up() }
        compose.mainClock.advanceTimeBy(48)
        val rebounding = marker.fetchSemanticsNode().positionInRoot.x
        assertTrue("The second drag must begin during the rebound", abs(rebounding-origin)>2f)
        var held = false
        try {
            viewport.performTouchInput { down(start); moveBy(Offset(width*.15f*direction,0f),80) }
            held = true
            compose.mainClock.advanceTimeByFrame()
            assertEquals("A new held drag must take over without jumping or waiting for release",
                rebounding+width*.15f*direction,marker.fetchSemanticsNode().positionInRoot.x,2f)
            assertTrue(selected.isEmpty())
        } finally {
            if(held) viewport.performTouchInput { cancel() }
            compose.mainClock.advanceTimeBy(500)
        }
        assertEquals(origin,marker.fetchSemanticsNode().positionInRoot.x,2f)
        assertTrue(selected.isEmpty())
    }

    private fun rootSwipe(rtl: Boolean, cancel: Boolean) {
        val selected = mutableListOf<MainTab>()
        compose.setContent { AppTheme {
            CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                Box(Modifier.size(360.dp, 600.dp).testTag("swipe-viewport")) {
                    Box(Modifier.fillMaxSize().mainTabSwipe(MainTab.Music, false, onSelect = selected::add).background(Color.Red)) {
                        Box(Modifier.absoluteOffset(160.dp, 240.dp).size(20.dp).testTag("swipe-marker"))
                    }
                }
            }
        } }
        val viewport = compose.onNodeWithTag("swipe-viewport")
        val marker = compose.onNodeWithTag("swipe-marker")
        val initial = marker.fetchSemanticsNode().boundsInRoot.center
        val density = compose.activity.resources.displayMetrics.density
        val delta = (if (rtl) 96f else -96f) * density
        val start = Offset(viewport.fetchSemanticsNode().boundsInRoot.width / 2, 200f * density)
        var held = false
        try {
            viewport.performTouchInput { down(start); advanceEventTime(80); moveTo(start + Offset(delta, 0f)) }
            held = true
            compose.waitForIdle()
            assertEquals("page must match the held finger", initial.x + delta, marker.fetchSemanticsNode().boundsInRoot.center.x, 2f)
            assertTrue("navigation must wait for release", selected.isEmpty())
            viewport.performTouchInput { advanceEventTime(60); moveTo(start + Offset(delta * 1.25f, 0f)) }
            compose.waitForIdle()
            assertEquals("later movement must keep the same ratio", initial.x + delta * 1.25f, marker.fetchSemanticsNode().boundsInRoot.center.x, 2f)
            if (cancel) viewport.performTouchInput { advanceEventTime(80); moveTo(start) }
            viewport.performTouchInput { up() }
            held = false
            compose.waitForIdle()
            if (cancel) {
                assertTrue(selected.isEmpty())
                assertEquals(initial.x, marker.fetchSemanticsNode().boundsInRoot.center.x, 2f)
            } else assertEquals(listOf(MainTab.Shorts), selected)
        } finally { if (held) viewport.performTouchInput { cancel() } }
    }

    @Test fun contentTabsExposeBothPagesWhileHeldAndKeepTheSelectedTabUntilSettled() {
        val selected = mutableStateOf(0)
        compose.setContent { AppTheme {
            Box(Modifier.size(360.dp, 600.dp).testTag("tabs-viewport")) {
                SwipeTabs(listOf(0, 1, 2), selected.value, { selected.value = it }, Modifier.fillMaxSize()) { page, _ ->
                    Box(Modifier.fillMaxSize().background(if (page == 0) Color.Red else Color.Blue).testTag("tab-page-$page"))
                }
            }
        } }
        val host = compose.onNodeWithTag("tabs-viewport")
        val width = host.fetchSemanticsNode().boundsInRoot.width
        var held = false
        try {
            host.performTouchInput { down(Offset(width * .8f, 240f)); advanceEventTime(80); moveTo(Offset(width * .15f, 240f)) }
            held = true
            compose.waitForIdle()
            compose.onNodeWithTag("tab-page-0").assertIsDisplayed()
            compose.onNodeWithTag("tab-page-1").assertIsDisplayed()
            assertEquals(0, selected.value)
            host.performTouchInput { up() }
            held = false
            compose.waitForIdle()
            compose.waitUntil(5_000) { selected.value == 1 }
            assertEquals(1, selected.value)
        } finally { if (held) host.performTouchInput { cancel() } }
    }
}
