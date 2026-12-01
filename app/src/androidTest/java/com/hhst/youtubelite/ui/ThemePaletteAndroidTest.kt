package com.hhst.youtubelite.ui

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.ui.design.AppPalette
import com.hhst.youtubelite.ui.design.AppTheme as BrowseTheme
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.LocalAppColors
import com.hhst.youtubelite.ui.theme.AppAppearance
import com.hhst.youtubelite.ui.theme.AppStyle
import com.hhst.youtubelite.ui.theme.AppTheme
import com.hhst.youtubelite.ui.theme.ThemeMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class ThemePaletteAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var original = ThemeMode.System

    @Before fun rememberAppearance() { original = AppAppearance.mode }
    @After fun restoreAppearance() { compose.runOnIdle { AppAppearance.update(original) } }

    @Test fun darkGrayReachesBrowseTokensAndPanelsWithoutBecomingBlack() {
        var panel = Color.Unspecified
        var foreground = Color.Unspecified
        compose.runOnIdle { AppAppearance.update(ThemeMode.DarkGray) }
        compose.setContent {
            BrowseTheme {
                panel = AppStyle.Panel
                foreground = DesignTokens.Ink
                Box(Modifier.size(80.dp).background(DesignTokens.Background).testTag("theme-page"))
            }
        }
        val pixels = compose.onNodeWithTag("theme-page").captureToImage().toPixelMap()
        val background = pixels[pixels.width / 2, pixels.height / 2]
        assertEquals(Color(0xFF141414), background)
        assertTrue(panel.luminance() > background.luminance())
        assertTrue((foreground.luminance() + .05f) / (background.luminance() + .05f) >= 7f)
    }

    @Test fun wallpaperColorsReachBothMaterialAndCustomControlsInLightAndDark() {
        var dark by mutableStateOf(false)
        var scheme: ColorScheme? = null
        var palette: AppPalette? = null
        var action = Color.Unspecified
        compose.runOnIdle { AppAppearance.update(ThemeMode.Dynamic) }
        compose.setContent {
            AppTheme(darkTheme = dark) {
                scheme = MaterialTheme.colorScheme
                palette = LocalAppColors.current
                action = AppStyle.Action
                Box(Modifier.size(80.dp).background(DesignTokens.Background).testTag("theme-page"))
            }
        }
        for (night in listOf(false, true)) {
            compose.runOnIdle { dark = night }
            compose.waitForIdle()
            val actual = requireNotNull(scheme)
            val custom = requireNotNull(palette)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val expected = if (night) dynamicDarkColorScheme(compose.activity) else dynamicLightColorScheme(compose.activity)
                assertEquals(expected.background, actual.background)
                assertEquals(expected.primary, action)
            }
            assertEquals(actual.background, custom.background)
            assertEquals(actual.surfaceContainer, custom.surface)
            assertEquals(actual.surfaceContainerHighest, custom.ghost)
            assertEquals(actual.primary, custom.link)
            assertEquals(actual.primary, custom.red)
            val pixels = compose.onNodeWithTag("theme-page").captureToImage().toPixelMap()
            assertEquals(actual.background, pixels[pixels.width / 2, pixels.height / 2])
            val luminances = listOf(actual.onBackground.luminance(), actual.background.luminance())
            assertTrue((luminances.max() + .05f) / (luminances.min() + .05f) >= 4.5f)
        }
    }
}
