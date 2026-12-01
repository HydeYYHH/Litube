package com.hhst.youtubelite.library

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.library.domain.LibraryContent
import com.hhst.youtubelite.library.domain.LibraryUiState
import com.hhst.youtubelite.library.presentation.YouScreen
import com.hhst.youtubelite.ui.theme.AppTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Logical viewport coverage fits inside the physical display without changing the frozen AVD. */
class YouSkeletonViewportAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun loadingStructureKeepsNavigationVisibleAcrossViewportsAndFonts() {
        data class Viewport(val width: Int, val height: Int, val font: Float)
        var viewport by mutableStateOf(Viewport(390, 844, 1f))
        var scale = 1f
        compose.mainClock.autoAdvance = false
        compose.setContent { AppTheme { BoxWithConstraints {
            val physicalWidth = constraints.maxWidth.coerceAtLeast(1)
            val physicalHeight = constraints.maxHeight.coerceAtLeast(1)
            scale = minOf(1f, physicalWidth.toFloat() / viewport.width, physicalHeight.toFloat() / viewport.height)
            CompositionLocalProvider(LocalDensity provides Density(scale, viewport.font)) {
                key(viewport) {
                    Box(Modifier.requiredSize(viewport.width.dp, viewport.height.dp)) {
                        YouScreen(LibraryUiState(signedIn = true, content = LibraryContent.Loading), {})
                    }
                }
            }
        } } }
        val directory = File(compose.activity.filesDir, "you-skeleton-viewports").apply { mkdirs() }
        val report = JSONArray()
        try {
            for (next in listOf(Viewport(390,844,1f), Viewport(390,500,1f), Viewport(844,390,1f),
                Viewport(1280,800,1f), Viewport(390,844,2f), Viewport(844,390,2f))) {
                compose.runOnIdle { viewport = next }
                compose.mainClock.advanceTimeBy(250)
                compose.waitForIdle()
                compose.onNodeWithTag("main-nav-Home").assertIsDisplayed()
                compose.onNodeWithTag("main-nav-You").assertIsDisplayed()
                val screen = compose.onNodeWithTag("you-screen")
                val bounds = screen.fetchSemanticsNode().boundsInRoot
                val navigation = compose.onNodeWithTag("main-navigation").fetchSemanticsNode().boundsInRoot
                assertTrue("Navigation must stay within the loading viewport", navigation.bottom <= bounds.bottom + 1f)
                val name = "you-loading-${next.width}x${next.height}-font${next.font}.png"
                val image = screen.captureToImage().asAndroidBitmap()
                File(directory, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG,100,it) }
                report.put(JSONObject().put("file",name).put("logicalWidth",next.width).put("logicalHeight",next.height)
                    .put("fontScale",next.font).put("renderScale",scale).put("physicalWidth",image.width).put("physicalHeight",image.height))
            }
        } finally {
            File(directory,"manifest.json").writeText(JSONObject().put("captures",report).put("formalPerformanceRounds",0).toString())
            compose.mainClock.autoAdvance = true
        }
    }
}
