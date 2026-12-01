package com.hhst.youtubelite.music

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.R
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.music.presentation.*
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.design.AppTheme
import com.hhst.youtubelite.ui.design.LocalMotionScale
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.Before
import org.junit.After
import org.koin.core.context.GlobalContext
import com.hhst.youtubelite.ui.theme.AppAppearance
import com.hhst.youtubelite.ui.theme.ThemeMode
import com.hhst.youtubelite.library.domain.AccountProfile
import com.hhst.youtubelite.library.domain.LibraryContent
import com.hhst.youtubelite.library.domain.LibraryUiState
import com.hhst.youtubelite.library.domain.YouPage
import com.hhst.youtubelite.library.presentation.YouScreen

class MusicExperienceAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var theme = AppAppearance.mode
    private var previousHideShorts: Boolean? = null
    @Before fun darkTheme() { compose.runOnUiThread { theme = AppAppearance.mode; AppAppearance.update(ThemeMode.Dark) } }
    @After fun restoreSettings() {
        compose.runOnUiThread {
            AppAppearance.update(theme)
            previousHideShorts?.let {
                GlobalContext.get().get<ExtensionManager>().setEnabled(PreferenceKeys.ENABLE_HIDE_SHORTS, it)
            }
        }
    }

    @Test fun youDoesNotExposeMusicLibraryOption() {
        val album = MusicEntry(MusicKind.ALBUM, "Saved album", browseId = "MPRE_album")
        compose.setContent {
            AppTheme {
                YouScreen(
                    LibraryUiState(content =
                        LibraryContent.Ready(
                            YouPage(
                                AccountProfile("Device", "", "", "", true),
                                emptyList(), emptyList()))), {})
            }
        }
        compose.onNodeWithTag("you-music-library").assertDoesNotExist()
        compose.onNodeWithText(album.title).assertDoesNotExist()
    }

    @Test fun musicRemainsAvailableWithoutShortsAcrossScreenSizesAndFontScales() {
        val preferences = GlobalContext.get().get<ExtensionManager>()
        compose.runOnUiThread {
            previousHideShorts = preferences.isEnabled(PreferenceKeys.ENABLE_HIDE_SHORTS)
            preferences.setEnabled(PreferenceKeys.ENABLE_HIDE_SHORTS, false)
        }
        var width by mutableIntStateOf(390)
        var font by mutableFloatStateOf(1f)
        var tab by mutableStateOf(MusicTab.Home)
        var navigation: MainTab? = null
        val page = MusicPage(sections = listOf(MusicSection("Listen again", listOf(
            MusicEntry(MusicKind.ALBUM, "An album", browseId = "MPRE_album", subtitle = "Album • Artist"),
            MusicEntry(MusicKind.PODCAST, "A podcast", browseId = "MPSP_podcast", subtitle = "Podcast • Creator")))))
        compose.setContent {
            AppTheme {
                val density = minOf(1f, compose.activity.resources.displayMetrics.widthPixels.toFloat() / width)
                CompositionLocalProvider(LocalDensity provides Density(density, font)) {
                    Box(Modifier.requiredSize(width.dp, 844.dp)) {
                        MusicScreen(MusicState(tab = tab, page = page), false, { tab = it }, { navigation = it },
                            {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {})
                    }
                }
            }
        }
        compose.onNodeWithTag("music-nav-Shorts").assertIsDisplayed()
        compose.onNodeWithTag("music-nav-Music").assertIsSelected().performClick()
        compose.runOnIdle {
            assertEquals(MainTab.Music, navigation)
            preferences.setEnabled(PreferenceKeys.ENABLE_HIDE_SHORTS, true)
        }
        compose.onNodeWithTag("music-nav-Shorts").assertDoesNotExist()
        compose.onNodeWithTag("music-nav-Music").assertIsDisplayed()
        val output = File(compose.activity.getExternalFilesDir(null), "music-experience").apply { mkdirs() }
        for ((w, f) in listOf(320 to 2f, 390 to 1f, 820 to 1f, 1280 to 1f)) {
            compose.runOnIdle { width = w; font = f }
            compose.onNodeWithTag("music-screen").assertExists()
            compose.onNodeWithTag("music-nav-Music").assertIsDisplayed()
            compose.onNodeWithTag("music-screen").captureToImage().asAndroidBitmap().let { image ->
                File(output, "music-$w-font$f.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        compose.onNodeWithTag("music-explore-button").performClick()
        compose.runOnIdle { assertEquals(MusicTab.Explore, tab) }
    }

    @Test fun wavyMusicProgressKeepsTheAccessibleSeekAction() {
        var duration by mutableLongStateOf(60_000)
        var sought: Long? = null
        compose.setContent {
            AppTheme {
                CompositionLocalProvider(LocalMotionScale provides 0f) {
                    MusicProgress("entry", 15_000, duration, playing = true, onSeek = { sought = it })
                }
            }
        }
        val slider = compose.onNodeWithTag("music-progress").assertIsEnabled()
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
        compose.runOnIdle { assertEquals(30_000L, sought); duration = 0 }
        slider.assertIsNotEnabled()
    }

    @Test fun compactMusicTransportFitsAboveThePanelsWithLargeText() {
        val player = GlobalContext.get().get<PlayerViewModel>()
        compose.setContent {
            AppTheme {
                val screen = compose.activity.resources.displayMetrics
                val density = minOf(screen.widthPixels / 320f, screen.heightPixels / 480f, 1f)
                CompositionLocalProvider(LocalDensity provides Density(density, 2f), LocalMotionScale provides 0f) {
                    Box(Modifier.requiredSize(320.dp, 480.dp)) {
                        MusicPlayerScreen(player, onBack = {}, onMenu = {}, onOpen = {}, onAlternative = {}, onCast = {})
                    }
                }
            }
        }
        val play = compose.onNodeWithTag("music-play-pause").assertIsDisplayed()
        val panels = compose.onNodeWithTag("music-panel-tabs").assertIsDisplayed()
        val playBounds = play.fetchSemanticsNode().boundsInRoot
        val panelBounds = panels.fetchSemanticsNode().boundsInRoot
        assertTrue("The full Play/Pause circle should fit above the panels.", playBounds.height >= playBounds.width - 1f)
        assertTrue(playBounds.bottom <= panelBounds.top)
        val output = File(compose.activity.getExternalFilesDir(null), "music-experience").apply { mkdirs() }
        compose.onNodeWithTag("music-player").captureToImage().asAndroidBitmap().let { image ->
            File(output, "player-320x480-font2.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun touchChevronCompletesMiniTransitionWithoutBlockingTheMainThread() = assertTouchMinimizes {
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.a11y_back))
            .performTouchInput { click() }
    }

    @Test fun holdingTheCoverCompletesMiniTransitionWithoutBlockingTheMainThread() = assertTouchMinimizes {
        compose.onNodeWithTag("music-cover-artwork").performTouchInput {
            down(center)
            advanceEventTime(650)
            moveTo(center + Offset(width * 0.25f, height * 5f), 250)
            up()
        }
    }

    private fun assertTouchMinimizes(gesture: () -> Unit) {
        val player = GlobalContext.get().get<PlayerViewModel>()
        var minimized by mutableStateOf(false)
        compose.setContent {
            AppTheme {
                if (!minimized) {
                    CompositionLocalProvider(LocalMotionScale provides 1f) {
                        MusicPlayerScreen(player, onBack = {}, onMenu = {}, onOpen = {}, onAlternative = {},
                            onCast = {}, onMinimizeComplete = { minimized = true })
                    }
                }
            }
        }
        gesture()
        compose.waitUntil(4000) { minimized }
        compose.onNodeWithTag("music-player").assertDoesNotExist()
    }
}
