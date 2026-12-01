package com.hhst.youtubelite.player.surface

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.core.PreferenceStore
import com.hhst.youtubelite.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test

class MiniPlayerPlacementAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun firstReadyFrameUsesTheMeasuredHostInsteadOfThePreviousWindowPlacement() {
        val store = MiniPlayerStore(PreferenceStore.of(compose.activity, "mini-host-placement").apply { clearAll() })
        // The full-window host stored a translation that is not a dock in the inset host.
        store.save(180, 0f, -200f, MiniPlayerLayout.Corner.TOP_LEFT)
        var hostBounds = Rect.Zero
        var currentBounds = Rect.Zero
        var firstReady: Rect? = null
        var edge = 0f
        compose.setContent { AppTheme {
            val density = LocalDensity.current.density
            edge = MiniPlayerLayout.computeSpec(390, 0, 180).rightMarginDp * density
            Box(Modifier.size(390.dp, 664.dp).padding(top = 64.dp)) {
                MiniPlayerWindow(390, 0, store, false, {},
                    initialBounds = Rect(12 * density, 76 * density, 192 * density, 176 * density),
                    modifier = Modifier.fillMaxSize().onGloballyPositioned { hostBounds = it.boundsInWindow() },
                    onBoundsChanged = { currentBounds = it },
                    onReadyForDisplay = { if (firstReady == null) firstReady = currentBounds },
                ) { Box(Modifier.fillMaxSize()) }
            }
        } }
        compose.waitForIdle()
        compose.runOnIdle {
            val first = firstReady
            assertNotNull("The measured mini must release the destination draw gate", first)
            assertEquals("First presentation must use the inset host's top dock", hostBounds.top + edge, first!!.top, 2f)
            assertEquals(hostBounds.left + edge, first.left, 2f)
            assertEquals("There must be no correction after the first presentation", first.top, currentBounds.top, 2f)
            assertEquals(first.left, currentBounds.left, 2f)
            assertEquals(first.width, currentBounds.width, 2f)
            assertEquals(first.height, currentBounds.height, 2f)
        }
    }
}
