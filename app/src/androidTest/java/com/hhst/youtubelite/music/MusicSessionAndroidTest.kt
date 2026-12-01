@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.music
import android.graphics.Bitmap.CompressFormat.PNG

import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.player.QueueItem
import com.hhst.youtubelite.player.QueueRepository
import com.hhst.youtubelite.player.engine.OfflineWatchFixture
import com.hhst.youtubelite.player.service.PlaybackCommandRouter
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hhst.youtubelite.core.JsonCache
import com.hhst.youtubelite.player.PREF_TTL_MS
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.player.surface.MiniPlayerStore
import java.io.File

class MusicSessionAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Before fun beginEachTestInSongMode() {
        // The player is process-scoped and a preceding Video test may leave its mode intact; select this class's Song precondition without changing production session behavior.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            GlobalContext.get().get<PlayerViewModel>().onMusicVideoView(false)
        }
    }

    @Test fun verticalTrackDragMovesTitleAndTransportTogetherBeforeRelease() {
        OfflineWatchFixture("musicTest01").use { fixture ->
            val first = MusicEntry(MusicKind.SONG, "First full page", fixture.id).queueItem("first")!!
            val second = MusicEntry(MusicKind.SONG, "Second full page", "musicTest02").queueItem("second")!!
            ActivityScenario.launch<MusicPlayerActivity>(MusicPlayerActivity.intent(fixture.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)).use {
                fixture.instrumentation.runOnMainSync { fixture.model.startPlaylist(listOf(first, second)) }
                fixture.await { fixture.model.uiState.value.queueEntryId == "first" && fixture.engine.snapshot.value.isPlaying }
                val host = compose.onNodeWithTag("music-player")
                val title = compose.onNodeWithTag("music-track-title")
                val controls = compose.onNodeWithTag("music-transport-controls")
                val titleBefore = title.fetchSemanticsNode().boundsInRoot.center.y
                val controlsBefore = controls.fetchSemanticsNode().boundsInRoot.center.y
                val hostBounds = host.fetchSemanticsNode().boundsInRoot
                val start = Offset(hostBounds.width * .08f, hostBounds.height * .65f)
                var held = false
                try {
                    host.performTouchInput { down(start); advanceEventTime(80); moveTo(start - Offset(0f, 300f)) }
                    held = true
                    compose.waitForIdle()
                    assertEquals(titleBefore - 300f, title.fetchSemanticsNode().boundsInRoot.center.y, 2f)
                    assertEquals(controlsBefore - 300f, controls.fetchSemanticsNode().boundsInRoot.center.y, 2f)
                    assertEquals("first", fixture.model.uiState.value.queueEntryId)
                    host.performTouchInput { up() }
                    held = false
                    compose.waitForIdle()
                    fixture.await { fixture.model.uiState.value.queueEntryId == "second" }
                } finally { if (held) host.performTouchInput { cancel() } }
            }
        }
    }

    @Test fun automaticAudioQualityAndUnavailableRememberedQualityShowTheDecodedRendition() {
        OfflineWatchFixture("musicTest01", audioBitrates = listOf(128_000, 64_000)).use { fixture ->
            val cache = GlobalContext.get().get<JsonCache>()
            val remembered = cache.get("player:audio_quality", String::class.java)
            val first = MusicEntry(MusicKind.SONG, "First song", fixture.id).queueItem("first")!!
            val second = MusicEntry(MusicKind.SONG, "Lower rendition only", "musicTest02").queueItem("second")!!
            try {
                ActivityScenario.launch<MusicPlayerActivity>(MusicPlayerActivity.intent(fixture.app)
                    .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)).use {
                    fixture.instrumentation.runOnMainSync {
                        cache.invalidate("player:audio_quality")
                        fixture.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, true)
                        fixture.prefs.setEnabled(PreferenceKeys.REMEMBER_QUALITY, true)
                        fixture.prefs.setEnabled(PreferenceKeys.REMEMBER_AUDIO_QUALITY, true)
                        fixture.model.startPlaylist(listOf(first, second))
                    }
                    fixture.await { fixture.engine.snapshot.value.isPlaying && fixture.model.uiState.value.audioBitrate == 128_000 }
                    fixture.await { fixture.engine.snapshot.value.diagnostics.audioBitrate?.let { it in 115_200..140_800 } == true }
                    assertNull("Automatic choice must remain automatic", fixture.engine.snapshot.value.audioQualityBitrate)
                    compose.onNodeWithText("128 kbps").assertExists()
                    fixture.instrumentation.runOnMainSync { fixture.model.onAudioQuality(128_000) }
                    fixture.await { fixture.engine.snapshot.value.audioQualityBitrate == 128_000 }
                    fixture.instrumentation.runOnMainSync {
                        fixture.audioRenditions(setOf(64_000))
                        fixture.model.onNext()
                    }
                    fixture.await { fixture.model.uiState.value.queueEntryId == "second" && fixture.engine.snapshot.value.isPlaying &&
                        fixture.model.uiState.value.audioBitrate == 64_000 }
                    fixture.await { fixture.engine.snapshot.value.diagnostics.audioBitrate?.let { it in 57_600..70_400 } == true }
                    compose.onNodeWithText("64 kbps").assertExists()
                    compose.onNodeWithText("128 kbps").assertDoesNotExist()
                    fixture.instrumentation.runOnMainSync { fixture.model.onAudioQuality(null) }
                    fixture.await { fixture.engine.snapshot.value.audioQualityBitrate == null && fixture.engine.snapshot.value.isPlaying }
                    assertEquals(64_000, fixture.model.uiState.value.audioBitrate)
                }
            } finally {
                fixture.instrumentation.runOnMainSync {
                    if (remembered == null) cache.invalidate("player:audio_quality")
                    else cache.put("player:audio_quality", remembered, PREF_TTL_MS)
                }
            }
        }
    }

    @Test fun selectingTheActiveAudioQualityDoesNotPrepareTheSourceAgain() {
        OfflineWatchFixture("musicTest01", audioBitrates = listOf(128_000, 64_000)).use { fixture ->
            val first = MusicEntry(MusicKind.SONG, "First song", fixture.id).queueItem("first")!!
            val intent = MusicPlayerActivity.intent(fixture.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)
            ActivityScenario.launch<MusicPlayerActivity>(intent).use {
                fixture.instrumentation.runOnMainSync {
                    fixture.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, true)
                    fixture.model.startPlaylist(listOf(first))
                }
                fixture.await { fixture.engine.snapshot.value.isPlaying && fixture.model.uiState.value.audioBitrate == 128_000 }
                fixture.await { fixture.engine.snapshot.value.diagnostics.audioBitrate?.let { it in 115_200..140_800 } == true }
                val before = fixture.engine.mediaPrepareCount
                fixture.instrumentation.runOnMainSync { fixture.model.onAudioQuality(64_000) }
                fixture.await { fixture.engine.snapshot.value.isPlaying && fixture.model.uiState.value.audioBitrate == 64_000 }
                fixture.await { fixture.engine.snapshot.value.diagnostics.audioBitrate?.let { it in 57_600..70_400 } == true }
                compose.onNodeWithText("64 kbps").assertExists()
                assertEquals(before + 1, fixture.engine.mediaPrepareCount)
                val position = fixture.engine.snapshot.value.positionMs
                fixture.instrumentation.runOnMainSync { repeat(3) { fixture.model.onAudioQuality(64_000) } }
                fixture.await { fixture.engine.snapshot.value.positionMs >= position + 500L }
                assertEquals("Selecting the current rendition must keep its prepared media", before + 1, fixture.engine.mediaPrepareCount)
            }
        }
    }

    @Test fun closingMusicThenOpeningTheVideoDoesNotRedirectTheVideoHost() {
        OfflineWatchFixture("musicTest01").use { fixture ->
            val first = MusicEntry(MusicKind.SONG, "Closed song", fixture.id).queueItem("first")!!
            ActivityScenario.launch<MusicPlayerActivity>(MusicPlayerActivity.intent(fixture.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)).use {
                fixture.instrumentation.runOnMainSync { fixture.model.startPlaylist(listOf(first)) }
                fixture.await { fixture.engine.snapshot.value.isPlaying }
                fixture.instrumentation.runOnMainSync { fixture.model.onMiniClose() }
                fixture.await { !fixture.model.uiState.value.visible }
            }
            fixture.launch(settleUi = compose::waitForIdle)
            fixture.await { fixture.surface()?.let(fixture.model::hasRenderedFrame) == true }
            assertNull(fixture.model.uiState.value.music)
            assertFalse(fixture.activity.isFinishing)
        }
    }

    @Test fun verticalArtworkSwipesMoveAlongTheQueueEvenAfterSeeking() {
        OfflineWatchFixture("musicTest01").use { fixture ->
            val first = MusicEntry(MusicKind.SONG, "First song", fixture.id).queueItem("first")!!
            val second = first.copy(title = "Second song", entryId = "second")
            val intent = MusicPlayerActivity.intent(fixture.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)
            ActivityScenario.launch<MusicPlayerActivity>(intent).use {
                fixture.instrumentation.runOnMainSync { fixture.model.startPlaylist(listOf(first, second)) }
                fixture.await { fixture.model.uiState.value.queueEntryId == "first" && fixture.engine.snapshot.value.isPlaying }
                val stage = compose.onNodeWithTag("music-media-stage").assertIsDisplayed()
                stage.performTouchInput { swipeUp() }
                compose.waitForIdle()
                fixture.await { fixture.model.uiState.value.queueEntryId == "second" && fixture.engine.snapshot.value.isPlaying }
                fixture.instrumentation.runOnMainSync { fixture.model.onSeek(30_000) }
                fixture.await { fixture.engine.snapshot.value.positionMs >= 30_000 }
                stage.performTouchInput { swipeDown() }
                compose.waitForIdle()
                fixture.await { fixture.model.uiState.value.queueEntryId == "first" }
            }
        }
    }

    @Test fun shortMusicVideoSwipesFollowTheFingerAndUseTheSameQueueActions() {
        OfflineWatchFixture("musicTest01").use { fixture ->
            val first = MusicEntry(MusicKind.SONG, "First song", fixture.id).queueItem("first")!!
            val second = first.copy(videoId = "musicTest02", title = "Second song", entryId = "second")
            ActivityScenario.launch<MusicPlayerActivity>(MusicPlayerActivity.intent(fixture.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)).use {
                fixture.instrumentation.runOnMainSync {
                    fixture.prefs.setEnabled(PreferenceKeys.MUSIC_AUTOPLAY, false)
                    fixture.model.startPlaylist(listOf(first, second))
                }
                fixture.await { fixture.engine.snapshot.value.isPlaying }
                fun showVideo() {
                    fixture.instrumentation.runOnMainSync { fixture.model.onMusicVideoView(true) }
                    compose.waitForIdle()
                    fixture.await { fixture.engine.snapshot.value.firstFrameRendered }
                }
                showVideo()
                val root = compose.onNodeWithTag("music-player")
                val start = compose.onNodeWithTag("music-video-picture").fetchSemanticsNode().boundsInRoot
                val rootOrigin = root.fetchSemanticsNode().boundsInRoot.topLeft
                root.performTouchInput {
                    down(start.center - rootOrigin)
                    moveBy(Offset(0f, -100f), 100)
                }
                compose.waitForIdle()
                val moved = compose.onNodeWithTag("music-video-picture").fetchSemanticsNode().boundsInRoot
                assertEquals("A short video swipe follows the finger before choosing another track", -100f,
                    moved.center.y - start.center.y, 2f)
                root.performTouchInput { moveBy(Offset(0f, -200f), 100) }
                compose.waitForIdle()
                val farther = compose.onNodeWithTag("music-video-picture").fetchSemanticsNode().boundsInRoot
                assertEquals("Successive moves must keep the original gesture coordinate space", -300f,
                    farther.center.y - start.center.y, 2f)
                assertEquals("first", fixture.model.uiState.value.queueEntryId)
                root.performTouchInput { up() }
                compose.waitForIdle()
                fixture.await { fixture.model.uiState.value.queueEntryId == "second" && fixture.engine.snapshot.value.isPlaying }
                assertFalse(fixture.model.uiState.value.mini)
                fixture.instrumentation.runOnMainSync { fixture.model.onSeek(30_000) }
                fixture.await { fixture.engine.snapshot.value.positionMs >= 30_000 }
                showVideo()
                compose.onNodeWithTag("music-video-picture").performTouchInput { swipeDown(durationMillis = 220) }
                compose.waitForIdle()
                fixture.await { fixture.model.uiState.value.queueEntryId == "first" }
                assertFalse(fixture.model.uiState.value.mini)
                assertEquals(1f, fixture.engine.snapshot.value.speed, 0.01f)
            }
        }
    }

    @Test fun cancellingAHeldMusicVideoRestoresBothNormalAndFullscreenPictures() {
        OfflineWatchFixture("musicTest01").use { fixture ->
            val first = MusicEntry(MusicKind.SONG, "First song", fixture.id).queueItem("first")!!
            ActivityScenario.launch<MusicPlayerActivity>(MusicPlayerActivity.intent(fixture.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)).use {
                fixture.instrumentation.runOnMainSync { fixture.model.startPlaylist(listOf(first)) }
                fixture.await { fixture.engine.snapshot.value.isPlaying }
                fixture.instrumentation.runOnMainSync { fixture.model.onMusicVideoView(true) }
                compose.waitForIdle()
                fixture.await { fixture.engine.snapshot.value.firstFrameRendered }
                for (fullscreen in listOf(false, true)) {
                    fixture.instrumentation.runOnMainSync { fixture.model.setFullscreenManual(fullscreen) }
                    compose.waitForIdle()
                    fun recordGeometry(phase: String) {
                        val picture = compose.onNodeWithTag(if (phase == "held") "music-floating-picture" else "music-video-picture")
                            .fetchSemanticsNode().boundsInRoot
                        val host = compose.onNodeWithTag("music-player").fetchSemanticsNode().boundsInRoot
                        val screen = org.json.JSONObject().put("phase",phase).put("requestedFullscreen",fullscreen)
                            .put("actualFullscreen",fixture.model.uiState.value.fullscreen)
                            .put("atMs",android.os.SystemClock.elapsedRealtime()).put("picture",picture.toString()).put("host",host.toString())
                        fixture.instrumentation.runOnMainSync {
                            val activity = ActivityLifecycleMonitorRegistry.getInstance()
                                .getActivitiesInStage(Stage.RESUMED).firstOrNull()
                            activity?.window?.decorView?.let { view ->
                                val bars = ViewCompat.getRootWindowInsets(view)
                                    ?.getInsets(WindowInsetsCompat.Type.systemBars())
                                screen.put("systemBars",bars.toString()).put("decorWidth",view.width).put("decorHeight",view.height)
                            }
                        }
                        val run = InstrumentationRegistry.getArguments().getString("evidenceRun") ?: "local"
                        val name = "music-cancel-$run-$fullscreen-$phase"
                        File(fixture.app.filesDir,"$name.json").writeText(screen.toString())
                        fixture.instrumentation.uiAutomation.takeScreenshot()?.let { image ->
                            File(fixture.app.filesDir,"$name.png").outputStream().use {
                                image.compress(PNG,100,it)
                            }
                            image.recycle()
                        }
                    }
                    val original = compose.onNodeWithTag("music-video-picture").fetchSemanticsNode().boundsInRoot
                    recordGeometry("before")
                    val root = compose.onNodeWithTag("music-player")
                    val rootOrigin = root.fetchSemanticsNode().boundsInRoot.topLeft
                    val prepares = fixture.engine.mediaPrepareCount
                    root.performTouchInput { down(original.center - rootOrigin); advanceEventTime(650) }
                    compose.mainClock.advanceTimeBy(650)
                    compose.waitForIdle()
                    compose.onNodeWithTag("music-floating-picture").assertIsDisplayed()
                    recordGeometry("held")
                    root.performTouchInput { moveBy(Offset(30f, 80f), 100); cancel() }
                    compose.waitForIdle()
                    val returned = compose.onNodeWithTag("music-video-picture").fetchSemanticsNode().boundsInRoot
                    recordGeometry("returned")
                    assertEquals(original.center.x, returned.center.x, 2f)
                    assertEquals(original.center.y, returned.center.y, 2f)
                    assertFalse(fixture.model.uiState.value.mini)
                    assertEquals("first", fixture.model.uiState.value.queueEntryId)
                    assertEquals(prepares, fixture.engine.mediaPrepareCount)
                    assertEquals(1f, fixture.engine.snapshot.value.speed, 0.01f)
                }
            }
        }
    }

    @Test fun holdingAndPullingArtworkDiagonallyMinimizesWithoutSelectingAnotherTrack() =
        assertHeldPictureMinimizes(video = false)

    @Test fun holdingTheMusicVideoMinimizesWithoutChangingTrackOrPlaybackSpeed() =
        assertHeldPictureMinimizes(video = true)

    @Test fun artworkHeldAndDraggedLeftDocksOnTheLeft() =
        assertHeldPictureMinimizes(video = false, horizontal = -100f)

    @Test fun musicVideoHeldAndDraggedLeftDocksOnTheLeft() =
        assertHeldPictureMinimizes(video = true, horizontal = -100f)

    @Test fun fullscreenMusicVideoFollowsTheHeldFingerToTheRight() =
        assertHeldPictureMinimizes(video = true, fullscreen = true)

    @Test fun fullscreenMusicVideoFollowsTheHeldFingerToTheLeft() =
        assertHeldPictureMinimizes(video = true, horizontal = -100f, fullscreen = true)

    @Test fun verticalSwipesAtQueueEdgesSettleWithTheArtworkStillVisible() {
        OfflineWatchFixture("musicTest01").use { fixture ->
            val first = MusicEntry(MusicKind.SONG, "Only song", fixture.id).queueItem("first")!!
            val intent = MusicPlayerActivity.intent(fixture.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)
            ActivityScenario.launch<MusicPlayerActivity>(intent).use {
                fixture.instrumentation.runOnMainSync {
                    fixture.prefs.setEnabled(PreferenceKeys.MUSIC_AUTOPLAY, false)
                    fixture.model.startPlaylist(listOf(first))
                }
                fixture.await { fixture.engine.snapshot.value.isPlaying }
                val prepares = fixture.engine.mediaPrepareCount
                val stage = compose.onNodeWithTag("music-media-stage")
                stage.performTouchInput { swipeDown() }
                compose.waitForIdle()
                compose.onNodeWithTag("music-cover-artwork").assertIsDisplayed()
                stage.performTouchInput { swipeUp() }
                compose.waitForIdle()
                compose.onNodeWithTag("music-cover-artwork").assertIsDisplayed()
                assertEquals("first", fixture.model.uiState.value.queueEntryId)
                assertEquals(prepares, fixture.engine.mediaPrepareCount)
            }
        }
    }

    @Test fun heldArtworkKeepsItsFingerAnchorWhenTheHostIsResized() =
        assertHeldPictureMinimizes(video = false, horizontal = -100f, hostBottomInsetPx = 110)

    private fun assertHeldPictureMinimizes(video: Boolean, horizontal: Float = 100f, fullscreen: Boolean = false,
        hostBottomInsetPx: Int = 0) {
        OfflineWatchFixture("musicTest01").use { fixture ->
            val first = MusicEntry(MusicKind.SONG, "First song", fixture.id).queueItem("first")!!
            val second = first.copy(title = "Second song", entryId = "second")
            val intent = MusicPlayerActivity.intent(fixture.app)
                .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)
            ActivityScenario.launch<MusicPlayerActivity>(intent).use { scenario ->
                fixture.instrumentation.runOnMainSync { fixture.model.startPlaylist(listOf(first, second)) }
                fixture.await { fixture.model.uiState.value.queueEntryId == "first" && fixture.engine.snapshot.value.isPlaying }
                if (video) {
                    fixture.instrumentation.runOnMainSync { fixture.model.onMusicVideoView(true) }
                    compose.waitForIdle()
                    fixture.await { fixture.engine.snapshot.value.firstFrameRendered }
                }
                if (fullscreen) {
                    fixture.instrumentation.runOnMainSync { fixture.model.setFullscreenManual(true) }
                    compose.waitForIdle()
                    fixture.await { fixture.model.uiState.value.fullscreen }
                }
                assertEquals("Gesture must exercise the requested Song/Video mode", video,
                    fixture.model.uiState.value.musicVideoView)
                val prepares = fixture.engine.mediaPrepareCount
                val root = compose.onNodeWithTag("music-player")
                val rootBounds = root.fetchSemanticsNode().boundsInRoot
                val picture = compose.onNodeWithTag(if (video) "music-video-picture" else "music-cover-artwork")
                    .fetchSemanticsNode().boundsInRoot
                root.performTouchInput {
                    down(picture.center - rootBounds.topLeft)
                    advanceEventTime(650)
                }
                compose.mainClock.advanceTimeBy(650)
                compose.waitForIdle()
                val heldNode = compose.onNodeWithTag("music-floating-picture")
                val heldBounds = heldNode.fetchSemanticsNode().boundsInRoot
                heldNode.assertIsDisplayed()
                assertEquals("Arming mini intent must not move the picture before the finger moves", picture.center.x, heldBounds.center.x, 2f)
                assertEquals("Arming mini intent must preserve the picture's vertical center", picture.center.y, heldBounds.center.y, 2f)
                assertEquals("A held music picture owns mini intent before the first move, including fullscreen", 1f,
                    fixture.engine.snapshot.value.speed, 0.01f)
                if (hostBottomInsetPx > 0) {
                    scenario.onActivity { activity ->
                        val content = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
                        content.setPadding(content.paddingLeft, content.paddingTop, content.paddingRight,
                            content.paddingBottom + hostBottomInsetPx)
                    }
                    compose.waitForIdle()
                    val resized = heldNode.fetchSemanticsNode().boundsInRoot
                    assertEquals("Host resize must not move a picture away from the held finger horizontally", heldBounds.center.x,
                        resized.center.x, 2f)
                    assertEquals("Host resize must not move a picture away from the held finger vertically: held=$heldBounds resized=$resized", heldBounds.center.y,
                        resized.center.y, 2f)
                }
                root.performTouchInput { moveBy(Offset(horizontal, 250f), 100) }
                compose.waitForIdle()
                val movedBounds = compose.onNodeWithTag("music-floating-picture").fetchSemanticsNode().boundsInRoot
                assertEquals("The held picture must follow the finger vertically: held=$heldBounds moved=$movedBounds picture=$picture", 250f,
                    movedBounds.center.y - heldBounds.center.y, 2f)
                assertEquals("The held picture must follow the finger horizontally", horizontal,
                    movedBounds.center.x - heldBounds.center.x, 2f)
                assertEquals("first", fixture.model.uiState.value.queueEntryId)
                root.performTouchInput {
                    up()
                }
                compose.waitForIdle()
                fixture.await { fixture.model.uiState.value.mini }
                val store = GlobalContext.get().get<MiniPlayerStore>()
                assertEquals(if (horizontal < 0f) "BOTTOM_LEFT" else "BOTTOM_RIGHT", store.load().corner)
                assertEquals("first", fixture.model.uiState.value.queueEntryId)
                assertEquals(prepares, fixture.engine.mediaPrepareCount)
                assertEquals(1f, fixture.engine.snapshot.value.speed, 0.01f)
            }
        }
    }

    @Test fun repeatedSongsAndMixedVideoUseOneSessionAcrossBrowseAndNotificationControls() {
        OfflineWatchFixture("musicTest01").use { fixture ->
            val queue = GlobalContext.get().get<QueueRepository>()
            val first = MusicEntry(MusicKind.SONG, "First song", fixture.id).queueItem("first")!!
            val repeat = first.copy(entryId = "repeat")
            val video = QueueItem("musicTest02", title = "A video", entryId = "video")
            fixture.instrumentation.runOnMainSync {
                fixture.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, true)
                fixture.prefs.setEnabled(PreferenceKeys.MUSIC_AUTOPLAY, false)
                fixture.prefs.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, true)
            }
            ActivityScenario.launch<MusicPlayerActivity>(MusicPlayerActivity.intent(fixture.app)).use { music ->
                fixture.instrumentation.runOnMainSync { fixture.model.startPlaylist(listOf(first, repeat, video)) }
                fixture.await { fixture.engine.snapshot.value.isPlaying && fixture.model.uiState.value.queueEntryId == "first" }
                assertEquals(first.title, fixture.engine.snapshot.value.title)
                compose.onNodeWithTag("music-player").assertIsDisplayed()
                compose.onNodeWithTag("music-open-queue").performClick()
                compose.onNodeWithTag("queue-list").assertIsDisplayed()
                compose.onNodeWithTag("queue-row-repeat").assertExists()
                compose.onNodeWithContentDescription(fixture.app.getString(R.string.close)).performClick()
                fixture.instrumentation.runOnMainSync { PlaybackCommandRouter.pause() }
                fixture.await { !fixture.engine.snapshot.value.userWantsPlay }
                fixture.instrumentation.runOnMainSync { PlaybackCommandRouter.play() }
                fixture.await { fixture.engine.snapshot.value.isPlaying }
                fixture.instrumentation.runOnMainSync { fixture.model.onSeek(30_000) }
                fixture.await { fixture.engine.snapshot.value.positionMs >= 30_000 }
                fixture.instrumentation.runOnMainSync { PlaybackCommandRouter.next() }
                fixture.await { queue.state.value.currentEntryId == "repeat" && fixture.engine.snapshot.value.positionMs < 5_000 }
                assertEquals(3, queue.state.value.items.size)
                music.recreate()
                fixture.await { fixture.model.uiState.value.queueEntryId == "repeat" && fixture.engine.snapshot.value.isPlaying }
                ActivityScenario.launch<HomeActivity>(Intent(fixture.app, HomeActivity::class.java)
                    .putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true).putExtra("playback_test", true)).use {
                    fixture.await { fixture.model.uiState.value.mini && fixture.engine.snapshot.value.isPlaying }
                    compose.onNodeWithTag("music-mini").assertIsDisplayed()
                    compose.onNodeWithContentDescription(fixture.app.getString(R.string.action_restore_watch)).performClick()
                    compose.onNodeWithTag("music-player").assertIsDisplayed()
                    fixture.instrumentation.runOnMainSync { PlaybackCommandRouter.next() }
                    fixture.await { fixture.model.uiState.value.videoId == video.videoId && fixture.model.uiState.value.music == null }
                    assertEquals("video", queue.state.value.currentEntryId)
                    fixture.instrumentation.runOnMainSync { PlaybackCommandRouter.previous() }
                    fixture.await { fixture.model.uiState.value.queueEntryId == "repeat" && fixture.model.uiState.value.music != null }
                }
            }
        }
    }
}
