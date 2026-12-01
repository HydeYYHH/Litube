package com.hhst.youtubelite.downloader.android

import android.content.pm.ActivityInfo
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.R
import com.hhst.youtubelite.downloader.core.BatchSnapshot
import com.hhst.youtubelite.downloader.core.BatchSource
import com.hhst.youtubelite.downloader.core.DownloadRequest
import com.hhst.youtubelite.downloader.ui.BatchConfirmSheet
import com.hhst.youtubelite.downloader.ui.SingleVideoConfirmSheet
import com.hhst.youtubelite.ui.theme.AppTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.hhst.youtubelite.core.DeviceEvidence

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
class DownloadConfirmSheetAndroidTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun singleConfirmSheet_tokensAndQuality() {
        val harness = DownloadAndroidHarness()
        composeRule.setContent {
            AppTheme(darkTheme = true, dynamicColor = false) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SingleVideoConfirmSheet(
                    videoId = "dQw4w9wgGcQ",
                    title = "Sample clip",
                    author = "Channel",
                    thumbnailUrl = null,
                    viewModel = harness.viewModel,
                    onDismiss = {},
                    onSubmitted = {},
                    embedded = true,
                    )
                }
            }
        }
        composeRule.waitUntil(8_000) {
            composeRule.onAllNodesWithText("1080p").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_video)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_audio)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_quality)).performScrollTo().performClick()
        composeRule.onNodeWithText("720p").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("720p").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_more_options)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_attachments_only))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.download))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        DeviceEvidence.captureScene("04-quality-settings")
    }

    @Test
    fun batchConfirmSheet_selectAllAndTouchTargets() {
        val harness = DownloadAndroidHarness()
        val snapshot = BatchSnapshot(
            source = BatchSource.PLAYLIST,
            name = "Playlist batch",
            items = listOf(
                DownloadRequest("dQw4w9wgGcQ", "One"),
                DownloadRequest("jNQXAC9IVRw", "Two"),
            ),
        )
        composeRule.setContent {
            AppTheme(darkTheme = true, dynamicColor = false) {
                BatchConfirmSheet(
                    snapshot = snapshot,
                    viewModel = harness.viewModel,
                    onDismiss = {},
                    onSubmitted = {},
                    onRejected = {},
                    embedded = true,
                )
            }
        }
        val summary = composeRule.activity.getString(R.string.download_batch_meta, 2, BatchSource.PLAYLIST.name)
        composeRule.waitUntil(8_000) {
            composeRule.onAllNodesWithText(summary).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(summary).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_select_all)).assertIsDisplayed()
        composeRule.onNodeWithText("One").assertIsDisplayed()
        composeRule.onNodeWithText("Two").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.download))
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun musicConfirmSheet_landscapeInitiallySelectsAudio() {
        composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        composeRule.waitForIdle()
        val harness = DownloadAndroidHarness()
        composeRule.setContent {
            AppTheme(darkTheme = false, dynamicColor = false) {
                SingleVideoConfirmSheet(
                    videoId = "dQw4w9wgGcQ",
                    title = "Sample clip",
                    author = "Channel",
                    thumbnailUrl = null,
                    viewModel = harness.viewModel,
                    onDismiss = {},
                    onSubmitted = {},
                    embedded = true,
                    preferAudio = true,
                )
            }
        }
        composeRule.waitUntil(8_000) {
            composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.download_video))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_video)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_audio)).assertIsDisplayed().assertIsSelected()
        composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    @Test
    fun modalConfirmSheet_backFromPickerReturnsToMainOptionsBeforeDismissing() {
        val harness = DownloadAndroidHarness()
        var dismissed = false
        composeRule.setContent {
            AppTheme(darkTheme = true, dynamicColor = false) {
                SingleVideoConfirmSheet(
                    videoId = "dQw4w9wgGcQ",
                    title = "Sample clip",
                    author = "Channel",
                    thumbnailUrl = null,
                    viewModel = harness.viewModel,
                    onDismiss = { dismissed = true },
                    onSubmitted = {},
                    embedded = false,
                )
            }
        }
        composeRule.waitUntil(8_000) {
            composeRule.onAllNodesWithText("1080p").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.download_quality)).performScrollTo().performClick()
        composeRule.onNodeWithText("720p").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitUntil(3_000) {
            composeRule.onAllNodesWithText(composeRule.activity.getString(R.string.download_video))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertFalse(dismissed)
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitUntil(3_000) { dismissed }
        assertTrue(dismissed)
    }
}
