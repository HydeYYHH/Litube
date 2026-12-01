@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.player

import com.hhst.youtubelite.data.media.signInTestAccount

import android.content.ContextWrapper
import android.view.SurfaceView
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.hhst.youtubelite.cast.CastController
import com.hhst.youtubelite.cast.CastUiState
import com.hhst.youtubelite.cast.DlnaController
import com.hhst.youtubelite.cast.DlnaEngine
import com.hhst.youtubelite.cast.protocol.CastV2Session
import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MemoryAuthStore
import com.hhst.youtubelite.diagnostics.PlaybackFailureReport
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.MemoryPrefStore
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.extractor.Format
import com.hhst.youtubelite.extractor.VideoId
import com.hhst.youtubelite.player.engine.CastSource
import com.hhst.youtubelite.music.domain.MusicMetadata
import com.hhst.youtubelite.player.engine.LoopMode
import com.hhst.youtubelite.player.engine.PlaybackApi
import com.hhst.youtubelite.player.engine.PlaybackSnapshot
import com.hhst.youtubelite.player.engine.QualityUnavailableException
import com.hhst.youtubelite.player.service.PlaybackCommandRouter
import com.hhst.youtubelite.player.surface.GestureMath.GestureZone
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerTracking
import com.yinnho.upnpcast.DLNACast
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelTest {

    private lateinit var engine: FakeEngine
    private lateinit var viewModel: PlayerViewModel
    private lateinit var queue: QueueRepository
    private lateinit var preferences: ExtensionManager
    private lateinit var cast: CastController
    private var previousCommandHandler: PlaybackCommandRouter.Handler? = null


    @Test fun explicitPlayNextFromPlainWatchDoesNotRequireTheCurrentVideoInSavedQueue() = runTest {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        val plays = engine.playCalls.size
        viewModel.onQueueAddNext(QueueItem(shortsId, title = "Requested next song",
            music = MusicMetadata()))
        assertEquals("Queue edits must not restart the current video", plays, engine.playCalls.size)
        viewModel.onNext()
        assertEquals("The explicit next intent must be playable", shortsId, VideoId.parse(engine.playCalls.last()))
    }

    @Test fun appendDuringExplicitVideoPlaylistKeepsTheRemainingPlaylistBeforeTheAppend() = runTest {
        bindViewModel()
        viewModel.startPlaylist(listOf(QueueItem(watchId, title = "Playlist first"),
            QueueItem(shortsId, title = "Playlist second")))
        engine.settle(watchId)
        val plays = engine.playCalls.size
        viewModel.onQueueAdd(QueueItem("ccccccccccc", title = "Appended last"))
        assertEquals(plays, engine.playCalls.size)
        viewModel.onNext()
        assertEquals("Appending must keep the next playlist item", shortsId, VideoId.parse(engine.playCalls.last()))
        engine.settle(shortsId)
        viewModel.onNext()
        assertEquals("The appended item follows the remaining list", "ccccccccccc", VideoId.parse(engine.playCalls.last()))
    }

    @Test fun playNextBindsToActualPlainPlaybackRatherThanTheSavedCursor() = runTest {
        bindViewModel()
        queue.setEnabled(true)
        queue.add(QueueItem("ccccccccccc", title = "Saved cursor"))
        viewModel.onQueueEntry("ccccccccccc")
        engine.settle("ccccccccccc")
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        assertNull(viewModel.uiState.value.queueEntryId)
        viewModel.onQueueAddNext(QueueItem(shortsId, title = "Requested next"))
        viewModel.onNext()
        assertEquals("Explicit next must follow the actual current playback", shortsId, VideoId.parse(engine.playCalls.last()))
    }

    @Test fun unrelatedPlaybackKeepsSavedCursorWithoutShowingItAsNowPlaying() = runTest {
        bindViewModel()
        queue.setEnabled(true)
        queue.add(QueueItem(watchId, watchUrl, "Queued"))
        viewModel.onQueueEntry(watchId)
        engine.settle(watchId)
        assertEquals(watchId, viewModel.uiState.value.queueEntryId)
        viewModel.openVideo(shortsId)
        engine.settle(shortsId)
        assertEquals(watchId, queue.state.value.currentEntryId)
        assertNull(viewModel.uiState.value.queueEntryId)
        queue.add(QueueItem("ccccccccccc", title = "Later"))
        assertNull(viewModel.uiState.value.queueEntryId)
        viewModel.onQueueEntry(watchId)
        engine.settle(watchId)
        assertEquals(watchId, viewModel.uiState.value.queueEntryId)
        assertEquals(watchId, VideoId.parse(engine.playCalls.last()))
    }

    @Test fun duplicateMusicOccurrencesAndOwnerChangesKeepTheActualEntryBinding() = runTest {
        var owner = QueueOwner.DEVICE
        val identity = MutableStateFlow(0L)
        bindViewModel(ownerProvider = { owner }, identity = identity)
        val metadata = MusicMetadata()
        viewModel.startPlaylist(listOf(QueueItem(watchId, title = "Song", entryId = "one", music = metadata),
            QueueItem(watchId, title = "Song", entryId = "two", music = metadata)))
        engine.settle(watchId)
        assertEquals("one", viewModel.uiState.value.queueEntryId)
        viewModel.onQueueEntry("two")
        engine.settle(watchId)
        assertEquals("two", viewModel.uiState.value.queueEntryId)
        owner = QueueOwner.account("other")
        identity.value += 1
        assertNull(viewModel.uiState.value.queueEntryId)
        assertEquals(watchId, viewModel.uiState.value.videoId)
    }

    @Test fun mixedQueueUsesOneEngineAndRestartsEachRepeatedSongOccurrence() = runTest {
        bindViewModel()
        val metadata = MusicMetadata()
        viewModel.startPlaylist(listOf(
            QueueItem(watchId, title = "Song", entryId = "one", music = metadata),
            QueueItem(watchId, title = "Song", entryId = "two", music = metadata),
            QueueItem(shortsId, title = "Video", entryId = "three")))
        engine.settle(watchId)
        assertEquals(metadata, viewModel.uiState.value.music)
        viewModel.skipToNext()
        assertEquals("two", viewModel.uiState.value.queueEntryId)
        assertTrue(engine.playCalls.last().endsWith("&t=0"))
        engine.settle(watchId)
        viewModel.skipToNext()
        assertEquals(shortsId, VideoId.parse(engine.playCalls.last()))
        assertNull(viewModel.uiState.value.music)
        // Continuous queue playback keeps the selected Song presentation.
        assertTrue(engine.audioOnlyEnabled)
    }


    private fun mixedProgram() = listOf(
        QueueItem(watchId, title = "First song", entryId = "song-a",
            music = MusicMetadata()),
        QueueItem(shortsId, title = "Ordinary video", entryId = "plain-b"),
        QueueItem("ccccccccccc", title = "Last song", entryId = "song-c",
            music = MusicMetadata()))

    @Test fun explicitLibraryVideoSelectionLeavesTheExistingMixedMusicPresentation() = runTest {
        bindViewModel()
        preferences.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, true)
        viewModel.startPlaylist(mixedProgram())
        engine.settle(watchId)
        viewModel.onQueueEntry("plain-b", preserveMusicPlayer = false)
        engine.settle(shortsId)
        assertFalse(viewModel.uiState.value.isMusicPlayer)
        assertFalse(engine.audioOnlyEnabled)
        assertTrue(engine.outputVisible)
        assertEquals("plain-b", viewModel.uiState.value.queueEntryId)
        assertNull(queue.state.value.items.single { it.entryId == "plain-b" }.music)
    }

    @Test fun explicitLibrarySelectionAfterReplacingTheMusicQueueUsesEachEntryKind() = runTest {
        bindViewModel()
        preferences.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, true)
        viewModel.startPlaylist(mixedProgram())
        engine.settle(watchId)
        queue.clear()
        queue.add(QueueItem(shortsId, title = "New video", entryId = "new-video"))
        viewModel.onQueueEntry("new-video", preserveMusicPlayer = false)
        engine.settle(shortsId)
        assertFalse(viewModel.uiState.value.isMusicPlayer)
        assertFalse(engine.audioOnlyEnabled)
        assertEquals("new-video", viewModel.uiState.value.queueEntryId)
        queue.add(QueueItem(watchId, title = "New song", entryId = "new-song",
            music = MusicMetadata()))
        viewModel.onQueueEntry("new-song", preserveMusicPlayer = false)
        engine.settle(watchId)
        assertTrue(viewModel.uiState.value.isMusicPlayer)
        assertTrue(engine.audioOnlyEnabled)
        assertEquals("new-song", viewModel.uiState.value.queueEntryId)
    }

    @Test fun mixedMusicQueueKeepsSongOutputWithoutChangingVideoIdentity() = runTest {
        bindViewModel()
        preferences.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, true)
        viewModel.startPlaylist(mixedProgram())
        engine.settle(watchId)
        viewModel.onQueueEntry("plain-b")
        engine.settle(shortsId)
        assertNull(queue.state.value.items.single { it.entryId == "plain-b" }.music)
        assertNull(viewModel.uiState.value.music)
        assertEquals("plain-b", viewModel.uiState.value.queueEntryId)
        assertTrue(engine.audioOnlyEnabled)
        assertFalse(engine.outputVisible)
        assertEquals("song-c", viewModel.previewMusicNeighbor(true)?.entryId)
        assertEquals("song-a", viewModel.previewMusicNeighbor(false)?.entryId)
    }

    @Test fun mixedMusicQueueKeepsVideoModeAcrossDifferentItems() = runTest {
        bindViewModel()
        viewModel.startPlaylist(mixedProgram())
        engine.settle(watchId)
        viewModel.onMusicVideoView(true)
        viewModel.skipToNext()
        engine.settle(shortsId)
        assertTrue(viewModel.uiState.value.musicVideoView)
        assertFalse(engine.audioOnlyEnabled)
        assertTrue(engine.outputVisible)
        viewModel.playMusicNeighbor("song-c", forward = true)
        engine.settle("ccccccccccc")
        assertTrue(viewModel.uiState.value.musicVideoView)
        assertTrue(engine.outputVisible)
        assertEquals("song-c", viewModel.uiState.value.queueEntryId)
    }

    @Test fun aPlainVideoInsideMusicCanChangeModeAndSwitchBackToSong() = runTest {
        bindViewModel()
        viewModel.startPlaylist(mixedProgram())
        engine.settle(watchId)
        viewModel.skipToNext()
        engine.settle(shortsId)
        viewModel.onMusicVideoView(true)
        assertTrue(viewModel.uiState.value.musicVideoView)
        assertFalse(engine.audioOnlyEnabled)
        viewModel.onMusicVideoView(false)
        assertFalse(viewModel.uiState.value.musicVideoView)
        assertTrue(engine.audioOnlyEnabled)
        viewModel.playMusicNeighbor("song-c", forward = true)
        engine.settle("ccccccccccc")
        assertFalse(viewModel.uiState.value.musicVideoView)
        assertTrue(engine.audioOnlyEnabled)
    }

    @Test fun directVideoEntryLeavesTheMixedMusicPresentationAtItsCurrentPosition() = runTest {
        bindViewModel()
        viewModel.startPlaylist(mixedProgram())
        engine.settle(watchId)
        viewModel.skipToNext()
        engine.settle(shortsId, 42_000L)
        viewModel.openVideo(shortsId)
        assertFalse(engine.audioOnlyEnabled)
        assertTrue(engine.outputVisible)
        assertNull(viewModel.previewMusicNeighbor(true))
        assertEquals(42_000L, engine.reloadPositions.last())
    }

    @Test fun plainVideoCompletionContinuesInsideTheMusicProgram() = runTest {
        bindViewModel()
        viewModel.startPlaylist(mixedProgram())
        engine.settle(watchId)
        viewModel.skipToNext()
        engine.settle(shortsId)
        engine.finish()
        runCurrent()
        assertEquals("ccccccccccc", VideoId.parse(engine.playCalls.last()))
        assertEquals("song-c", viewModel.uiState.value.queueEntryId)
        assertTrue(engine.audioOnlyEnabled)
    }

    @Test fun musicResumeCanRestoreThePlainVideoOccurrenceInItsSavedProgram() = runTest {
        bindViewModel()
        viewModel.startPlaylist(mixedProgram())
        engine.settle(watchId)
        viewModel.skipToNext()
        engine.settle(shortsId)
        engine.stop()
        assertTrue(viewModel.resumeMusicPlayer())
        assertEquals(shortsId, VideoId.parse(engine.playCalls.last()))
        assertEquals("plain-b", viewModel.uiState.value.queueEntryId)
        assertTrue(engine.audioOnlyEnabled)
    }

    @Test fun aProgramStartedWithAnOrdinaryVideoStillUsesTheVideoPlayer() = runTest {
        bindViewModel()
        viewModel.startPlaylist(mixedProgram().drop(1))
        engine.settle(shortsId)
        assertFalse(engine.audioOnlyEnabled)
        assertTrue(engine.outputVisible)
        assertNull(viewModel.previewMusicNeighbor(true))
    }

    @Test fun musicLinkSubmitsItsStartPositionBeforePreparation() = runTest {
        bindViewModel()
        viewModel.startPlaylist(
            listOf(QueueItem(watchId, title = "Song", music = MusicMetadata())),
            startSeconds = 60L,
        )
        assertEquals(60_000L, VideoId.startPositionMs(engine.playCalls.single()))
        assertEquals(watchId, engine.snapshot.value.videoId)
        assertFalse(engine.snapshot.value.prepared)
    }

    @Test fun closedMusicOpensTheSameVideoWithAFreshSourceAndPlayIntent() = runTest {
        bindViewModel()
        viewModel.startPlaylist(listOf(QueueItem(watchId, title = "Song",
            music = MusicMetadata())))
        engine.settle(watchId, 5_000L)
        viewModel.onMiniClose()
        assertFalse(viewModel.uiState.value.visible)
        viewModel.openVideo(watchId)
        assertEquals(listOf(0L), engine.reloadPositions)
        assertNull(viewModel.uiState.value.music)
        assertFalse(engine.audioOnlyEnabled)
        assertTrue(engine.snapshot.value.userWantsPlay)
    }

    @Test fun anActivePausedSongKeepsItsPositionAndPauseWhenOpenedAsVideo() = runTest {
        bindViewModel()
        viewModel.startPlaylist(listOf(QueueItem(watchId, title = "Song",
            music = MusicMetadata())))
        engine.settle(watchId, 5_000L)
        engine.pause()
        viewModel.openVideo(watchId)
        assertEquals(listOf(5_000L), engine.reloadPositions)
        assertNull(viewModel.uiState.value.music)
        assertFalse(engine.snapshot.value.userWantsPlay)
    }

    @Test fun clearingMusicQueueCannotFallThroughToWatchRecommendations() = runTest {
        var relatedRequests = 0
        bindViewModel(nextVideo = { relatedRequests++; shortsId })
        viewModel.startPlaylist(
            listOf(QueueItem(watchId, title = "Song", music = MusicMetadata())),
        )
        engine.settle(watchId)
        viewModel.onQueueClear()
        engine.finish()
        runCurrent()
        assertEquals(0, relatedRequests)
        assertEquals(1, engine.playCalls.size)
    }

    @Test fun changingFiltersUpdatesQueueNavigationAndStopsNewlyBlockedMetadata() = runTest {
        val original = KeywordFilters.state.value.rules
        try {
            bindViewModel()
            queue.setEnabled(true)
            queue.add(QueueItem(watchId, watchUrl, "Allowed first"))
            queue.add(QueueItem(shortsId, VideoId.watchUrl(shortsId), "Blocked second"))
            val last = "ccccccccccc"
            queue.add(QueueItem(last, VideoId.watchUrl(last), "Allowed last"))
            viewModel.openVideo(watchId)
            engine.metadata("Allowed first", "Safe author", listOf("Visible caption", "Blocked caption"))
            engine.settle(watchId)
            KeywordFilters.update(KeywordFilterRules(true, listOf("blocked")))
            runCurrent()
            assertEquals(listOf(watchId, last), viewModel.uiState.value.queueItems.map { it.videoId })
            assertEquals(listOf("Visible caption"), viewModel.subtitleCuesState.value)
            viewModel.skipToNext()
            assertEquals(VideoId.watchUrl(last), engine.playCalls.last())
            engine.metadata("Allowed last", "Safe author", listOf("Visible caption", "Blocked caption"))
            runCurrent()
            assertEquals(listOf("Visible caption"), viewModel.subtitleCuesState.value)
            engine.metadata("Blocked late metadata", "Safe author")
            runCurrent()
            assertEquals(listOf(watchId), viewModel.uiState.value.queueItems.map { it.videoId })
            assertFalse(viewModel.uiState.value.visible)
            assertEquals("", viewModel.uiState.value.title)
            assertNull(viewModel.uiState.value.author)
            assertEquals(1, engine.stopCalls)
            assertFalse(engine.snapshot.value.userWantsPlay)
            KeywordFilters.update(KeywordFilterRules())
            runCurrent()
            assertEquals(3, viewModel.uiState.value.queueItems.size)
            assertEquals(2, engine.playCalls.size)
        } finally { KeywordFilters.update(original) }
    }

    @Test fun filteringHiddenPausedPlaybackClearsTheRetainedEngineSource() = runTest {
        filterHiddenPlayback(casting = false)
    }

    @Test fun filteringHiddenPausedCastingEndsItsReceiverAndDoesNotResumeFromALateEcho() = runTest {
        filterHiddenPlayback(casting = true)
    }

    private fun TestScope.filterHiddenPlayback(casting: Boolean) {
        val original = KeywordFilters.state.value.rules
        try {
            KeywordFilters.update(KeywordFilterRules())
            bindViewModel()
            viewModel.openVideo(watchId)
            engine.settle(watchId)
            engine.metadata("Blocked retained title", "Allowed author")
            if (casting) installChromecastSession()
            engine.pause()
            viewModel.onMiniClose()
            runCurrent()
            assertFalse(viewModel.uiState.value.visible)
            assertFalse(engine.snapshot.value.userWantsPlay)
            assertEquals(watchId, engine.snapshot.value.videoId)
            assertTrue(engine.snapshot.value.prepared)

            engine.beforeStop = {
                engine.metadata("Blocked retained title", "Allowed author", listOf("Late old cue"))
            }
            KeywordFilters.update(KeywordFilterRules(true, listOf("blocked")))
            runCurrent()

            assertEquals(1, engine.stopCalls)
            assertNull(engine.snapshot.value.videoId)
            assertFalse(engine.snapshot.value.prepared)
            assertEquals("", viewModel.uiState.value.title)
            assertFalse(viewModel.uiState.value.casting)
            assertNull(cast.state.value.linkUrl)
            val pending = cast.javaClass.getDeclaredField("currentSession").apply { isAccessible = true }.get(cast)
            assertNull(pending)
            if (casting) {
                cast.onSessionEnded!!.invoke()
                cast.onSessionFailed!!.invoke()
                runCurrent()
                assertEquals(0, engine.resumeCalls)
                assertEquals(1, engine.stopCalls)
            }
        } finally {
            KeywordFilters.update(original)
        }
    }

    @Test fun anUnsupportedExplicitQualityShowsFeedbackAndPreservesCurrentPlayback() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId, 12_000)
        val previous = engine.snapshot.value
        engine.qualityUnavailable = true
        viewModel.onQuality("2160p")
        assertEquals("This quality is not supported on this device", viewModel.hintState.value)
        assertEquals(previous, engine.snapshot.value)
        assertTrue(engine.snapshot.value.isPlaying)
        assertNull(engine.snapshot.value.error)
    }

    @Before
    fun setMainDispatcher() {
        previousCommandHandler = PlaybackCommandRouter.handler
        // viewModelScope (init collectors, cast-handoff waiter) runs on Main.
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun resetMainDispatcher() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        PlaybackCommandRouter.handler = previousCommandHandler
        Dispatchers.resetMain()
    }

    @Test fun nativeEntryLoadsOnceAndRestoresThePreservedEngine() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId, 42_000)
        engine.pause()
        viewModel.enterMiniPlayer()
        viewModel.openVideo(watchId)
        assertEquals(listOf(watchUrl), engine.playCalls)
        assertEquals(42_000L, engine.snapshot.value.positionMs)
        assertFalse(engine.snapshot.value.isPlaying)
        assertFalse(viewModel.uiState.value.mini)
    }

    @Test fun swipePausesNeverBecomeAnExplicitShortPause() {
        bindViewModel()
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.settle(watchId)
        viewModel.holdShortsForSwipe()
        assertFalse(viewModel.uiState.value.shortPausedByUser)
        viewModel.resumeShortsAfterSwipe(watchId)
        assertFalse(viewModel.uiState.value.shortPausedByUser)
        viewModel.onPlayPause()
        assertTrue(viewModel.uiState.value.shortPausedByUser)
        viewModel.holdShortsForSwipe()
        viewModel.resumeShortsAfterSwipe(watchId)
        assertTrue(viewModel.uiState.value.shortPausedByUser)
        viewModel.onPlayPause()
        assertFalse(viewModel.uiState.value.shortPausedByUser)
    }

    @Test fun settlingOnANewShortDoesNotResumeThePreviousSwipe() {
        bindViewModel()
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.settle(watchId)
        viewModel.holdShortsForSwipe()
        viewModel.openShort(shortsId)
        viewModel.resumeShortsAfterSwipe(shortsId)
        assertEquals(0, engine.resumeCalls)
        assertEquals(shortsId, engine.snapshot.value.videoId)
        assertFalse(engine.snapshot.value.prepared)
        viewModel.holdShortsForSwipe()
        viewModel.resumeShortsAfterSwipe(shortsId)
        assertEquals(1, engine.resumeCalls)
    }

    @Test fun dismissedFailureStaysClosedUntilAnotherFailureAndCanBeReopened() {
        bindViewModel()
        viewModel.openVideo(watchId)
        val report = PlaybackFailureReport("first", watchId, "Failed", "diagnostics")
        engine.fail(report)
        assertTrue(viewModel.uiState.value.failureDialogVisible)
        viewModel.dismissPlaybackFailure()
        engine.fail(report)
        assertFalse(viewModel.uiState.value.failureDialogVisible)
        assertEquals(report, viewModel.uiState.value.failureReport)
        val loads = engine.playCalls.size
        viewModel.openShort(watchId)
        assertEquals(loads, engine.playCalls.size)
        assertFalse(viewModel.uiState.value.failureDialogVisible)
        viewModel.onErrorDetails()
        assertTrue(viewModel.uiState.value.failureDialogVisible)
        viewModel.dismissPlaybackFailure()
        engine.fail(report.copy(id = "second"))
        assertTrue(viewModel.uiState.value.failureDialogVisible)
        engine.settle(watchId)
        assertNull(viewModel.uiState.value.failureReport)
        assertFalse(viewModel.uiState.value.failureDialogVisible)
    }

    @Test fun nativeAutoplayUsesTheServiceOncePerPlayback() {
        var calls = 0
        bindViewModel { calls++; "bbbbbbbbbbb" }
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        engine.finish()
        assertEquals(1, calls)
        assertEquals(VideoId.watchUrl("bbbbbbbbbbb"), engine.playCalls.last())
    }

    @Test fun pausedOrReplacedPlaybackRejectsDelayedNativeAutoplay() {
        val answer = CompletableDeferred<String?>()
        bindViewModel { answer.await() }
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        engine.finish()
        PlaybackCommandRouter.handler!!.onPause()
        answer.complete("bbbbbbbbbbb")
        assertEquals(listOf(watchUrl), engine.playCalls)
    }

    @Test fun explicitPlaylistPreservesItsHeadAndOverridesAnOldQueue() {
        bindViewModel()
        queue.setEnabled(true)
        queue.add(QueueItem("ccccccccccc", title = "Old queue"))
        val items = listOf(watchId, "bbbbbbbbbbb", "ddddddddddd").map { QueueItem(it, title = it) }
        viewModel.startPlaylist(items, startId = "bbbbbbbbbbb")
        engine.settle("bbbbbbbbbbb")
        viewModel.skipToPrevious()
        assertEquals(watchUrl, engine.playCalls.last())
        assertEquals(1, queue.state.value.items.size)
        engine.settle(watchId)
        viewModel.skipToNext()
        assertEquals(VideoId.watchUrl("bbbbbbbbbbb"), engine.playCalls.last())
    }

    @Test fun autoplayPreferenceStopsServiceRequestsWithoutBreakingManualQueue() {
        var calls = 0
        bindViewModel { calls++; "bbbbbbbbbbb" }
        preferences.setEnabled(PreferenceKeys.ENABLE_AUTOPLAY, false)
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        // One prefetch resolves the Next target when opening; ending must not re-request.
        val prefetched = calls
        engine.finish()
        assertEquals(prefetched, calls)
        assertEquals(listOf(watchUrl), engine.playCalls)
        viewModel.onQueueAdd(QueueItem("bbbbbbbbbbb", title = "Next"))
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.skipToNext()
        assertEquals(VideoId.watchUrl("bbbbbbbbbbb"), engine.playCalls.last())
    }

    @Test
    fun gesturePrefKey_picksEmbeddedOrFullscreen() {
        assertEquals(
            PreferenceKeys.GESTURE_TAP_WINDOWED,
            PlayerViewModel.gesturePrefKey(GestureZone.TAP, fullscreen = false),
        )
        assertEquals(
            PreferenceKeys.GESTURE_TAP_FULLSCREEN,
            PlayerViewModel.gesturePrefKey(GestureZone.TAP, fullscreen = true),
        )
        assertEquals(
            PreferenceKeys.GESTURE_SEEK_WINDOWED,
            PlayerViewModel.gesturePrefKey(GestureZone.SEEK, fullscreen = false),
        )
        assertEquals(
            PreferenceKeys.GESTURE_FULLSCREEN_FULLSCREEN,
            PlayerViewModel.gesturePrefKey(GestureZone.FULLSCREEN_SWIPE, fullscreen = true),
        )
    }

    @Test
    fun loadSettledFor_whenNewVideoPrepared() {
        val snapshot = PlaybackSnapshot(videoId = "abc", prepared = true)
        assertTrue(PlayerViewModel.loadSettledFor(snapshot, "abc"))
    }

    @Test
    fun castHandoff_notReadyWhileStillLoading() {
        val snapshot = PlaybackSnapshot(videoId = "abc", prepared = false)
        assertFalse(PlayerViewModel.loadSettledFor(snapshot, "abc"))
    }

    @Test
    fun castHandoff_neverCastsPreviousVideo() {
        val snapshot = PlaybackSnapshot(videoId = "old", prepared = true)
        assertFalse(PlayerViewModel.loadSettledFor(snapshot, "new"))
    }

    @Test
    fun castHandoff_readyOnExtractionError() {
        val snapshot = PlaybackSnapshot(videoId = "abc", error = "extract failed")
        assertTrue(PlayerViewModel.loadSettledFor(snapshot, "abc"))
    }

    @Test
    fun castHandoff_staleErrorDoesNotSettleNewVideo() {
        val snapshot = PlaybackSnapshot(videoId = "old", error = "extract failed")
        assertFalse(PlayerViewModel.loadSettledFor(snapshot, "new"))
    }

    @Test
    fun castHandoff_neverWithoutVideoId() {
        val snapshot = PlaybackSnapshot(videoId = "abc", prepared = true)
        assertFalse(PlayerViewModel.loadSettledFor(snapshot, null))
    }

    private val watchId = "watchAAAAA1"
    private val shortsId = "shortszzzz1"
    private val watchUrl = "https://www.youtube.com/watch?v=$watchId"

    @Test fun attachingToAnAlreadyPreparedEngineInitializesNavigationBeforeCollecting() {
        bindViewModel(prepared = true)
        assertEquals(watchId, viewModel.uiState.value.videoId)
        assertTrue(viewModel.uiState.value.prepared)
        assertEquals(MediaKind.NONE, viewModel.currentMediaKind)
        assertFalse(viewModel.uiState.value.hasPrevious)
        viewModel.openVideo(watchId)
        assertTrue(engine.playCalls.isEmpty())
    }

    private fun bindViewModel(
        prepared: Boolean = false,
        identity: Flow<Long>? = null,
        ownerProvider: (() -> QueueOwner)? = null,
        dlna: DlnaController? = null,
        sleepClockMs: () -> Long = System::currentTimeMillis,
        nextVideo: (suspend (String) -> String?)? = null,
    ) {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        engine = FakeEngine()
        if (prepared) engine.settle(watchId)
        val cache = MemJsonCache()
        cast = CastController(ContextWrapper(null), OkHttpClient())
        queue = if (ownerProvider != null) QueueRepository(cache, ownerProvider) else QueueRepository(cache)
        preferences = ExtensionManager(MemoryPrefStore())
        viewModel = if (identity == null) {
            PlayerViewModel(engine, queue, preferences, cache, cast, dlna = dlna, nextVideo = nextVideo, sleepClockMs = sleepClockMs)
        } else {
            PlayerViewModel(engine, queue, preferences, cache, cast, dlna = dlna, nextVideo = nextVideo, identityChanges = identity, sleepClockMs = sleepClockMs)
        }
    }

    @Test fun leavingForShortsPausesAndReopeningTheVideoPreservesPosition() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId, 42_000L)
        viewModel.onShortsOpened()
        assertFalse(viewModel.uiState.value.visible)
        assertFalse(engine.snapshot.value.isPlaying)
        viewModel.onShortsClosed()
        viewModel.openVideo(watchId)
        assertTrue(viewModel.uiState.value.visible)
        assertFalse(viewModel.uiState.value.mini)
        assertFalse(engine.snapshot.value.isPlaying)
        assertEquals(42_000L, engine.snapshot.value.positionMs)
        assertEquals(listOf(watchUrl), engine.playCalls)
    }

    @Test fun queueTakesPriorityOverServiceAutoplayAndPreviousAtTheHeadDoesNotChangeVideo() {
        var requests = 0
        bindViewModel { requests++; "ccccccccccc" }
        queue.setEnabled(true)
        queue.add(QueueItem(watchId, watchUrl, "First"))
        queue.add(QueueItem("bbbbbbbbbbb", VideoId.watchUrl("bbbbbbbbbbb"), "Second"))
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.skipToPrevious()
        assertEquals(listOf(watchUrl), engine.playCalls)
        engine.finish()
        assertEquals(VideoId.watchUrl("bbbbbbbbbbb"), engine.playCalls.last())
        assertEquals(0, requests)
    }

    @Test fun identitySwitchActivatesTheNewQueueAndDropsTheOldNavigationContext() {
        val identity = MutableStateFlow(0L)
        var owner = QueueOwner.DEVICE
        bindViewModel(ownerProvider = { owner }, identity = identity)
        queue.setEnabled(true)
        queue.add(QueueItem(watchId, watchUrl, "Device entry"))
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.startPlaylist(listOf(QueueItem("ccccccccccc", VideoId.watchUrl("ccccccccccc"), "Playlist entry")))
        engine.settle("ccccccccccc")
        assertTrue(viewModel.uiState.value.hasPrevious)

        owner = QueueOwner.account("A")
        identity.value += 1

        assertEquals(QueueOwner.account("A"), viewModel.uiState.value.queueOwner)
        assertTrue(viewModel.uiState.value.queueItems.isEmpty())
        viewModel.skipToNext()
        viewModel.skipToPrevious()
        assertEquals(VideoId.watchUrl("ccccccccccc"), engine.playCalls.last())
        assertFalse(viewModel.uiState.value.hasPrevious)
    }

    @Test fun identitySwitchKeepsTheCurrentVideoAndSurfaceRunning() {
        val identity = MutableStateFlow(0L)
        var owner = QueueOwner.DEVICE
        bindViewModel(ownerProvider = { owner }, identity = identity)
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        owner = QueueOwner.account("A")
        identity.value += 1
        assertTrue(viewModel.uiState.value.visible)
        assertEquals(watchId, viewModel.uiState.value.videoId)
        assertEquals(listOf(watchUrl), engine.playCalls)
    }

    @Test fun signingInActivatesTheAccountQueueWithoutRestartingPlayback() {
                try {
            MediaSession.initialize(MemoryAuthStore())
            val generation = MediaSession.snapshot().generation
            bindViewModel(ownerProvider = {
                val context = MediaSession.snapshot()
                QueueOwner.from(context.signedIn, context.accountId, context.onBehalfOfUser)
            })
            queue.setEnabled(true)
            queue.add(QueueItem(watchId, watchUrl, "Device entry"))
            viewModel.openVideo(watchId)
            engine.settle(watchId)
            viewModel.startPlaylist(listOf(QueueItem("ccccccccccc", VideoId.watchUrl("ccccccccccc"), "Device playlist")))
            engine.settle("ccccccccccc")
            assertTrue(viewModel.uiState.value.hasPrevious)
            val plays = engine.playCalls.toList()

            signInTestAccount()

            assertTrue(MediaSession.snapshot().generation > generation)
            assertEquals(QueueOwner.account("owner"), viewModel.uiState.value.queueOwner)
            assertTrue(viewModel.uiState.value.queueItems.isEmpty())
            assertFalse(viewModel.uiState.value.hasPrevious)
            assertEquals("ccccccccccc", viewModel.uiState.value.videoId)
            assertEquals(plays, engine.playCalls)
            viewModel.skipToPrevious()
            assertEquals(plays, engine.playCalls)
        } finally {
            if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
            MediaSession.initialize(MemoryAuthStore())
        }
    }

    @Test fun aRepeatedGenerationWithTheSameQueueOwnerKeepsTheBrowsingContext() {
        val identity = MutableSharedFlow<Long>(replay = 1).apply { tryEmit(1L) }
        bindViewModel(identity = identity)
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.openVideo("ccccccccccc")
        engine.settle("ccccccccccc")
        assertTrue(viewModel.uiState.value.hasPrevious)

        assertTrue(identity.tryEmit(1L))

        assertTrue(viewModel.uiState.value.hasPrevious)
        viewModel.skipToPrevious()
        assertEquals(watchUrl, engine.playCalls.last())
    }

    @Test fun aDragCommitFromThePreviousOwnerNeverReachesTheNewQueue() {
        val identity = MutableStateFlow(0L)
        var owner = QueueOwner.DEVICE
        bindViewModel(ownerProvider = { owner }, identity = identity)
        queue.setEnabled(true)
        queue.add(QueueItem(watchId, watchUrl, "First"))
        queue.add(QueueItem("bbbbbbbbbbb", VideoId.watchUrl("bbbbbbbbbbb"), "Second"))
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        val stale = viewModel.uiState.value.queueOwner

        owner = QueueOwner.account("A")
        identity.value += 1
        queue.add(QueueItem("ccccccccccc", VideoId.watchUrl("ccccccccccc"), "A entry"))
        queue.add(QueueItem("ddddddddddd", VideoId.watchUrl("ddddddddddd"), "A second"))

        viewModel.onQueueMove(0, 1, stale)
        assertEquals(listOf("ccccccccccc", "ddddddddddd"), viewModel.uiState.value.queueItems.map { it.videoId })
        viewModel.onQueueMove(0, 1, QueueOwner.account("A"))
        assertEquals(listOf("ddddddddddd", "ccccccccccc"), viewModel.uiState.value.queueItems.map { it.videoId })
    }

    @Test
    fun recastPublishedSource_withoutSessionIsNoOp() {
        bindViewModel()
        engine.onCastManifestReload?.invoke()
        assertTrue(engine.playCalls.isEmpty())
    }

    @Test
    fun onMiniClose_cancelsLongVideoWithoutRestoringIt() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.enterMiniPlayer()
        viewModel.onMiniClose()
        assertFalse(viewModel.uiState.value.visible)
        assertEquals(listOf(watchUrl), engine.playCalls)
    }

    @Test fun reopeningPreservesPausedPlaybackAndPosition() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId, 42_000)
        engine.pause()
        viewModel.openVideo(watchId)
        assertEquals(listOf(watchUrl), engine.playCalls)
        assertEquals(42_000L, engine.snapshot.value.positionMs)
        assertFalse(engine.snapshot.value.isPlaying)
        engine.settle(watchId, 120_000)
        engine.finish()
        viewModel.openVideo(watchId)
        assertEquals(listOf(watchUrl), engine.playCalls)
        assertEquals(120_000L, engine.snapshot.value.positionMs)
        assertTrue(engine.snapshot.value.ended)
    }

    @Test fun reopeningAClosedVideoResumesItsPreparedSource() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId, 42_000)
        viewModel.enterMiniPlayer()
        viewModel.onMiniClose()
        assertFalse(engine.snapshot.value.isPlaying)
        viewModel.openVideo(watchId)
        assertTrue(viewModel.uiState.value.visible)
        assertTrue(engine.snapshot.value.isPlaying)
        assertEquals(42_000L, engine.snapshot.value.positionMs)
        assertEquals(listOf(watchUrl), engine.playCalls)
    }

    @Test fun reopeningAClosedVideoWithExplicitZeroResumesAtZero() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId, 42_000)
        viewModel.onMiniClose()
        viewModel.openVideo(watchId, 0L)
        assertTrue(engine.snapshot.value.isPlaying)
        assertEquals(0L, engine.snapshot.value.positionMs)
        assertEquals(listOf(watchUrl), engine.playCalls)
    }

    @Test fun shortReentryPreservesManualPauseAndAvoidsReload() {
        bindViewModel()
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.settle(watchId, 9_000)
        engine.pause()
        viewModel.onShortsStopped()
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        assertEquals(listOf(watchUrl + "&t=0"), engine.playCalls)
        assertEquals(9_000L, engine.snapshot.value.positionMs)
        assertFalse(engine.snapshot.value.isPlaying)
    }

    @Test fun aFreshShortsHostStartsThePreparedFirstItemAfterThePreviousHostClosed() {
        bindViewModel()
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.settle(watchId, 9_000)
        viewModel.onShortsClosed()
        assertFalse(engine.snapshot.value.isPlaying)
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        assertTrue(engine.snapshot.value.isPlaying)
        assertEquals(9_000L, engine.snapshot.value.positionMs)
        assertEquals(listOf(watchUrl + "&t=0"), engine.playCalls)
    }

    @Test fun aFreshShortsHostPlaysAMatchingPreparedWatchItem() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId, 9_000)
        engine.pause()
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        assertTrue(engine.snapshot.value.isPlaying)
        assertEquals(listOf(watchUrl), engine.playCalls)
    }

    @Test fun shortsAlwaysPauseOutsideTheirHost() {
        bindViewModel()
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.settle(watchId)
        preferences.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, true)
        viewModel.onShortsStopped()
        assertFalse(engine.snapshot.value.isPlaying)
        preferences.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, false)
        viewModel.onShortsStopped()
        assertFalse(engine.snapshot.value.isPlaying)
    }

    @Test fun resumedShortContinuesWithoutReloadingItsMedia() {
        bindViewModel()
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.settle(watchId, 9_000)
        viewModel.onShortsStopped()
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        assertEquals(listOf(watchUrl + "&t=0"), engine.playCalls)
        assertEquals(9_000L, engine.snapshot.value.positionMs)
        assertTrue(engine.snapshot.value.isPlaying)
    }

    @Test fun aDepartingShortsHostCannotPauseTheNewWatchSession() {
        bindViewModel()
        viewModel.onShortsOpened()
        viewModel.openShort(shortsId)
        engine.settle(shortsId)
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.onShortsStopped()
        viewModel.onShortsClosed()
        assertTrue(engine.snapshot.value.isPlaying)
        assertEquals(watchId, engine.snapshot.value.videoId)
        assertTrue(viewModel.uiState.value.visible)
    }

    @Test fun leavingShortsNeverCollapsesIntoTheMiniPlayer() {
        bindViewModel()
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.settle(watchId)
        preferences.setEnabled(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER, true)
        preferences.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, true)
        // ContentActivity may resume before ShortsActivity stops: the browse hook must end
        // the shorts presentation, not park it as a mini player.
        viewModel.onBrowseOpened()
        assertFalse(viewModel.uiState.value.visible)
        assertFalse(viewModel.uiState.value.mini)
        assertFalse(engine.snapshot.value.isPlaying)
    }

    @Test fun shortsStopClearsFloatingStateAndBrowseKeepsItClosed() {
        bindViewModel()
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.settle(watchId)
        preferences.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, true)
        viewModel.onShortsStopped()
        assertFalse(viewModel.uiState.value.visible)
        assertFalse(viewModel.uiState.value.mini)
        assertFalse(engine.snapshot.value.isPlaying)
        viewModel.onBrowseOpened()
        assertFalse(viewModel.uiState.value.mini)
        preferences.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, false)
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.settle(watchId)
        viewModel.onShortsStopped()
        assertFalse(viewModel.uiState.value.mini)
        assertFalse(engine.snapshot.value.isPlaying)
    }

    @Test fun centerDownwardSwipeEntersTheMiniPlayerWhenEnabled() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        // Defaults to on, so it is set off first to cover the disabled branch.
        preferences.setEnabled(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER, false)
        viewModel.onMiniSwipeRequested()
        assertFalse(viewModel.uiState.value.mini)
        preferences.setEnabled(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER, true)
        viewModel.onMiniSwipeRequested()
        assertTrue(viewModel.uiState.value.mini)
        assertTrue(viewModel.uiState.value.visible)
        assertFalse(viewModel.uiState.value.fullscreen)
    }

    @Test fun centerDownwardSwipeIgnoresShortsAndFullscreenSurfaces() {
        bindViewModel()
        preferences.setEnabled(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER, true)
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.settle(watchId)
        viewModel.onMiniSwipeRequested()
        assertFalse(viewModel.uiState.value.mini)
        val previous = viewModel
        bindViewModel()
        assertFalse(requireNotNull(previous.viewModelScope.coroutineContext[Job]).isActive)
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.setFullscreenManual(true)
        viewModel.onMiniSwipeRequested()
        assertFalse(viewModel.uiState.value.mini)
        assertTrue(viewModel.uiState.value.fullscreen)
    }

    @Test fun contentPullPreservesOrientationWhileTheButtonKeepsItsNormalBehavior() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.setFullscreenManual(true)
        assertTrue(viewModel.uiState.value.fullscreenKeepsOrientation)
        viewModel.setFullscreenManual(false)
        assertFalse(viewModel.uiState.value.fullscreen)
        assertTrue(viewModel.uiState.value.fullscreenKeepsOrientation)
        viewModel.onFullscreenToggle()
        assertTrue(viewModel.uiState.value.fullscreen)
        assertFalse(viewModel.uiState.value.fullscreenKeepsOrientation)
    }

    @Test fun swipeExitAfterButtonEntryKeepsOrientationUntilTheNextButtonAction() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.onFullscreenToggle()
        assertFalse(viewModel.uiState.value.fullscreenKeepsOrientation)
        viewModel.onFullscreenSwipeExit()
        assertFalse(viewModel.uiState.value.fullscreen)
        assertTrue(viewModel.uiState.value.fullscreenKeepsOrientation)
        viewModel.onFullscreenToggle()
        viewModel.onFullscreenToggle()
        assertFalse(viewModel.uiState.value.fullscreen)
        assertFalse(viewModel.uiState.value.fullscreenKeepsOrientation)
    }

    @Test fun manualFullscreenExitWaitsForPortraitBeforeAutoEnteringAgain() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.onPhysicalOrientation(90, systemAutoRotate = true, inPip = false)
        assertTrue(viewModel.uiState.value.fullscreen)
        viewModel.onFullscreenToggle()
        viewModel.onPhysicalOrientation(270, systemAutoRotate = true, inPip = false)
        assertFalse(viewModel.uiState.value.fullscreen)
        viewModel.onPhysicalOrientation(0, systemAutoRotate = true, inPip = false)
        viewModel.onPhysicalOrientation(90, systemAutoRotate = true, inPip = false)
        assertTrue(viewModel.uiState.value.fullscreen)
        viewModel.onPhysicalOrientation(0, systemAutoRotate = true, inPip = false)
        assertFalse(viewModel.uiState.value.fullscreen)
        assertEquals(listOf(watchUrl), engine.playCalls)
    }

    @Test fun downwardSwipeRestoresThePreFullscreenPolicyWhileUpwardSwipeKeepsDirection() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        for (pullEntry in listOf(false, true)) {
            if (pullEntry) viewModel.setFullscreenManual(true) else viewModel.onFullscreenToggle()
            viewModel.onFullscreenSwipeRestore()
            assertFalse(viewModel.uiState.value.fullscreen)
            assertFalse(viewModel.uiState.value.fullscreenKeepsOrientation)
            assertTrue(viewModel.uiState.value.fullscreenRestoresEntryOrientation)
            viewModel.onFullscreenSwipeRestore()
            assertFalse("A duplicate downward exit must never reenter fullscreen", viewModel.uiState.value.fullscreen)
            viewModel.onFullscreenToggle()
            assertFalse(viewModel.uiState.value.fullscreenRestoresEntryOrientation)
            viewModel.onFullscreenSwipeExit()
            assertTrue(viewModel.uiState.value.fullscreenKeepsOrientation)
            assertFalse(viewModel.uiState.value.fullscreenRestoresEntryOrientation)
        }
    }

    @Test fun openingWatchAfterAHiddenLandscapeEventAppliesAutoFullscreen() {
        bindViewModel()
        viewModel.onPhysicalOrientation(90, systemAutoRotate = true, inPip = false)
        assertFalse(viewModel.uiState.value.fullscreen)
        viewModel.openVideo(watchId)
        assertTrue(viewModel.uiState.value.fullscreen)
        viewModel.enterMiniPlayer()
        viewModel.onPhysicalOrientation(0, systemAutoRotate = true, inPip = false)
        assertTrue(viewModel.uiState.value.mini)
        assertFalse(viewModel.uiState.value.fullscreen)
        assertEquals(listOf(watchUrl), engine.playCalls)
    }

    @Test fun endingAShortNeverRequestsWatchAutoplay() {
        var calls = 0
        bindViewModel { calls++; "bbbbbbbbbbb" }
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.settle(watchId)
        engine.finish()
        assertEquals(0, calls)
    }

    @Test fun endingAShortNeverConsumesAnActiveWatchQueue() {
        bindViewModel()
        queue.setEnabled(true)
        queue.add(QueueItem(watchId, title = "Current"))
        queue.add(QueueItem("bbbbbbbbbbb", title = "Next watch video"))
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.finish()
        assertEquals(listOf(watchUrl), engine.playCalls)
        assertEquals(MediaKind.SHORTS, viewModel.currentMediaKind)
    }

    @Test fun manualNextUsesRelatedVideosEvenWhenAutoplayIsOff() {
        var calls = 0
        bindViewModel { calls++; "bbbbbbbbbbb" }
        preferences.setEnabled(PreferenceKeys.ENABLE_AUTOPLAY, false)
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        assertTrue(viewModel.uiState.value.hasNext)
        viewModel.skipToNext()
        assertEquals(VideoId.watchUrl("bbbbbbbbbbb"), engine.playCalls.last())
        assertEquals(1, calls)
    }

    @Test fun relatedMissKeepsTheCurrentPlaybackAndDisablesNext() {
        var calls = 0
        bindViewModel { calls++; null }
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        assertFalse(viewModel.uiState.value.hasNext)
        viewModel.skipToNext()
        assertEquals(listOf(watchUrl), engine.playCalls)
        assertEquals(1, calls)
        assertFalse(viewModel.uiState.value.hasNext)
    }

    @Test fun aStaleQueueNeverSeizesAPlainWatch() {
        bindViewModel { "ccccccccccc" }
        queue.setEnabled(true)
        queue.add(QueueItem("ddddddddddd", title = "Leftover"))
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        assertEquals(listOf(watchUrl), engine.playCalls)
        engine.finish()
        assertEquals(listOf(watchUrl, VideoId.watchUrl("ccccccccccc")), engine.playCalls)
    }

    @Test fun previousRestartsTheCurrentVideoPastTheThreshold() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId, 42_000)
        assertTrue(viewModel.uiState.value.hasPrevious)
        viewModel.skipToPrevious()
        assertEquals(0L, engine.snapshot.value.positionMs)
        assertEquals(listOf(watchUrl), engine.playCalls)
    }

    @Test fun previousWalksBackThisSessionsTrail() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.openVideo("bbbbbbbbbbb")
        engine.settle("bbbbbbbbbbb")
        viewModel.openVideo("ccccccccccc")
        engine.settle("ccccccccccc")
        viewModel.skipToPrevious()
        assertEquals(VideoId.watchUrl("bbbbbbbbbbb"), engine.playCalls.last())
        engine.settle("bbbbbbbbbbb")
        viewModel.skipToPrevious()
        assertEquals(watchUrl, engine.playCalls.last())
        engine.settle(watchId)
        assertFalse(viewModel.uiState.value.hasPrevious)
    }

    @Test fun playbackModeSelectionUsesTheRequestedValue() {
        bindViewModel()
        viewModel.onLoopMode(LoopMode.PAUSE_AT_END)
        assertEquals(LoopMode.PAUSE_AT_END, engine.snapshot.value.loopMode)
        viewModel.onLoopMode(LoopMode.PAUSE_AT_END)
        assertEquals(LoopMode.PAUSE_AT_END, engine.snapshot.value.loopMode)
        viewModel.onLoopMode(LoopMode.QUEUE_NEXT)
        assertEquals(LoopMode.QUEUE_NEXT, engine.snapshot.value.loopMode)
    }

    @Test fun loopOneDoesNotBlockManualQueueNext() {
        bindViewModel()
        queue.setEnabled(true)
        queue.add(QueueItem(watchId, watchUrl, "First"))
        queue.add(QueueItem("bbbbbbbbbbb", VideoId.watchUrl("bbbbbbbbbbb"), "Second"))
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        engine.setLoopMode(LoopMode.LOOP_ONE)
        viewModel.skipToNext()
        assertEquals(VideoId.watchUrl("bbbbbbbbbbb"), engine.playCalls.last())
    }

    @Test fun shortsExposeNoWatchNavigation() {
        bindViewModel()
        viewModel.onShortsOpened()
        viewModel.openShort(watchId)
        engine.settle(watchId)
        assertFalse(viewModel.uiState.value.hasNext)
        assertFalse(viewModel.uiState.value.hasPrevious)
        viewModel.skipToNext()
        viewModel.skipToPrevious()
        assertEquals(listOf(watchUrl + "&t=0"), engine.playCalls)
    }

    @Test fun endingAnInactiveHoldPreservesSpeedAndStoppingRestoresAnActiveHoldOnce() {
        bindViewModel()
        viewModel.openShort(watchId)
        engine.settle(watchId)
        engine.setSpeed(1.5f)
        viewModel.onSpeedHoldEnd()
        assertEquals(1.5f, engine.snapshot.value.speed)
        viewModel.onSpeedHoldStart()
        assertEquals(2f, engine.snapshot.value.speed)
        viewModel.onShortsStopped()
        assertEquals(1.5f, engine.snapshot.value.speed)
        viewModel.onSpeedHoldEnd()
        assertEquals(1.5f, engine.snapshot.value.speed)
    }

    @Test fun pipDismissalStopsLocalPlaybackWithEitherBackgroundPreference() {
        bindViewModel()
        for (enabled in listOf(false, true)) {
            preferences.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, enabled)
            viewModel.openVideo(watchId)
            engine.settle(watchId)
            viewModel.onPipDismissed()
            assertFalse(viewModel.uiState.value.visible)
            assertFalse(engine.snapshot.value.isPlaying)
        }
        assertEquals(2, engine.stopCalls)
    }

    @Test fun explicitStopClearsPlaybackAndPresentationWithEitherBackgroundPreference() {
        bindViewModel()
        for (enabled in listOf(false, true)) {
            preferences.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, enabled)
            viewModel.openVideo(watchId)
            engine.settle(watchId)
            viewModel.setFullscreen(true)
            viewModel.setLocked(true)
            PlaybackCommandRouter.handler!!.onStop()
            assertNull(engine.snapshot.value.videoId)
            assertFalse(engine.snapshot.value.prepared)
            assertFalse(engine.snapshot.value.userWantsPlay)
            assertFalse(engine.snapshot.value.isPlaying)
            assertNull(viewModel.uiState.value.videoId)
            assertFalse(viewModel.uiState.value.visible)
            assertFalse(viewModel.uiState.value.fullscreen)
            assertFalse(viewModel.uiState.value.locked)
            assertFalse(viewModel.uiState.value.mini)
        }
        assertEquals(2, engine.stopCalls)
        assertEquals(listOf(true, true), engine.cancelPendingCalls)
    }

    @Test fun lockingKeepsControlsToggleableAndUnlockingRestoresControls() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.setFullscreen(true)
        viewModel.setLocked(true)
        assertTrue(viewModel.uiState.value.locked)
        assertTrue(viewModel.uiState.value.controlsVisible)

        viewModel.onHideControls()
        assertTrue(viewModel.uiState.value.locked)
        assertFalse(viewModel.uiState.value.controlsVisible)

        viewModel.onToggleControls()
        assertTrue(viewModel.uiState.value.locked)
        assertTrue(viewModel.uiState.value.controlsVisible)

        viewModel.setLocked(false)
        assertFalse(viewModel.uiState.value.locked)
        assertTrue(viewModel.uiState.value.controlsVisible)
    }

    @Test fun closingMiniRejectsALateEndOfTheQueuedVideo() {
        bindViewModel()
        queue.setEnabled(true)
        queue.add(QueueItem(watchId, watchUrl, "Current"))
        queue.add(QueueItem("bbbbbbbbbbb", VideoId.watchUrl("bbbbbbbbbbb"), "Next"))
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.enterMiniPlayer()
        viewModel.onMiniClose()

        engine.finish()

        assertEquals(listOf(watchUrl), engine.playCalls)
        assertFalse(viewModel.uiState.value.visible)
        assertFalse(engine.snapshot.value.userWantsPlay)
    }

    @Test fun closingMiniRejectsALateEndOfThePlaylistVideo() {
        bindViewModel()
        viewModel.startPlaylist(listOf(
            QueueItem(watchId, watchUrl, "Current"),
            QueueItem("bbbbbbbbbbb", VideoId.watchUrl("bbbbbbbbbbb"), "Next"),
        ))
        engine.settle(watchId)
        viewModel.enterMiniPlayer()
        viewModel.onMiniClose()

        engine.finish()

        assertEquals(listOf(watchUrl), engine.playCalls)
        assertFalse(viewModel.uiState.value.visible)
        assertFalse(engine.snapshot.value.userWantsPlay)
    }

    @Test fun pausingRejectsALateEndWithoutConsumingTheQueue() {
        bindViewModel()
        queue.setEnabled(true)
        queue.add(QueueItem(watchId, watchUrl, "Current"))
        queue.add(QueueItem("bbbbbbbbbbb", VideoId.watchUrl("bbbbbbbbbbb"), "Next"))
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.onPlayPause()

        engine.finish()

        assertEquals(listOf(watchUrl), engine.playCalls)
        assertFalse(engine.snapshot.value.userWantsPlay)
        viewModel.onPlayPause()
        engine.finish()
        assertEquals(listOf(watchUrl, VideoId.watchUrl("bbbbbbbbbbb")), engine.playCalls)
    }

    @Test fun hidingForBackgroundPlaybackStillAdvancesTheQueue() {
        bindViewModel()
        preferences.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, true)
        queue.setEnabled(true)
        queue.add(QueueItem(watchId, watchUrl, "Current"))
        queue.add(QueueItem("bbbbbbbbbbb", VideoId.watchUrl("bbbbbbbbbbb"), "Next"))
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.stopOnExit()
        assertFalse(viewModel.uiState.value.visible)
        assertTrue(engine.snapshot.value.userWantsPlay)

        engine.finish()

        assertEquals(listOf(watchUrl, VideoId.watchUrl("bbbbbbbbbbb")), engine.playCalls)
    }

    @Test fun explicitStopEndsAudioOnlyBackgroundAndReopeningLoadsFreshMedia() {
        bindViewModel()
        preferences.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, true)
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.playAudioOnlyInBackground()
        assertTrue(engine.audioOnlyEnabled)
        viewModel.stopPlayback()
        assertFalse(viewModel.audioOnlyBackground)
        assertFalse(engine.audioOnlyEnabled)
        assertFalse(viewModel.uiState.value.visible)
        assertEquals(1, engine.stopCalls)
        viewModel.openVideo(watchId)
        assertEquals(listOf(watchUrl, watchUrl), engine.playCalls)
        assertTrue(engine.outputVisible)
        assertFalse(engine.snapshot.value.prepared)
    }

    @Test fun explicitStopClosesTheCastLinkAndRejectsItsLateDisconnectEcho() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        castState().value = CastUiState(linkConnected = true, linkUrl = "http://127.0.0.1/player")
        viewModel.stopPlayback()
        cast.onSessionEnded!!.invoke()
        cast.onSessionFailed!!.invoke()
        assertNull(cast.state.value.linkUrl)
        assertFalse(cast.state.value.linkConnected)
        assertEquals(0, engine.resumeCalls)
        assertEquals(1, engine.stopCalls)
        assertNull(engine.snapshot.value.videoId)
    }

    @Test fun explicitStopEndsTheChromecastSessionWithoutResumingLocalPlayback() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        installChromecastSession()
        viewModel.stopPlayback()
        assertFalse(cast.state.value.chromecastSession)
        assertFalse(viewModel.uiState.value.casting)
        assertEquals(0, engine.resumeCalls)
        assertEquals(1, engine.stopCalls)
        assertNull(engine.snapshot.value.videoId)
    }

    @Test fun explicitStopRejectsACastSourceThatFinishesAfterPendingPlaybackWasCancelled() {
        bindViewModel()
        viewModel.openVideo(watchId)
        val source = CompletableDeferred<CastSource?>()
        engine.castSourceLoader = { source.await() }
        installChromecastSession()
        cast.onSessionStarted!!.invoke()
        viewModel.stopPlayback()
        source.complete(CastSource(watchId, "Pending", 60, null, null))
        assertEquals(listOf(true), engine.cancelPendingCalls)
        assertEquals(0, engine.attachCastCalls)
        assertEquals(0, engine.resumeCalls)
        assertEquals(1, engine.stopCalls)
        assertNull(engine.snapshot.value.videoId)
        assertFalse(viewModel.uiState.value.visible)
        assertFalse(viewModel.uiState.value.casting)
    }

    @Test fun explicitStopAlsoEndsAChromecastHandshakeBeforeItReportsConnected() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        installChromecastSession(connected = false)
        assertFalse(cast.state.value.chromecastSession)
        viewModel.stopPlayback()
        val pending = cast.javaClass.getDeclaredField("currentSession").apply { isAccessible = true }.get(cast)
        assertNull("A late handshake must no longer own a Cast session", pending)
        assertEquals(0, engine.resumeCalls)
        assertEquals(1, engine.stopCalls)
        assertNull(engine.snapshot.value.videoId)
    }

    @Test fun explicitStopRejectsADelayedAutoplayResult() {
        val next = CompletableDeferred<String?>()
        bindViewModel { next.await() }
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        engine.finish()
        viewModel.stopPlayback()
        next.complete("bbbbbbbbbbb")
        assertEquals(listOf(watchUrl), engine.playCalls)
        assertNull(engine.snapshot.value.videoId)
        assertFalse(viewModel.uiState.value.visible)
    }

    @Test fun explicitStopEndsTheDlnaReceiverWithoutAResumeEcho() = runTest {
        val remote = RecordingDlnaEngine()
        val dlna = DlnaController(ContextWrapper(null), remote, backgroundScope,
            initLibrary = {}, playerFactory = { _, _, _ -> null })
        bindViewModel(dlna = dlna)
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        dlna.setDiscoveryEnabled(true)
        runCurrent()
        dlna.selectDevice(dlna.state.value.devices.single().id)
        assertTrue(dlna.startCasting(CastSource(watchId, "Receiver", 60, null, null), 0, "http://phone/stream"))
        assertTrue(viewModel.uiState.value.casting)
        viewModel.stopPlayback()
        runCurrent()
        dlna.onSessionEnded!!.invoke()
        assertFalse(dlna.state.value.session)
        assertFalse(viewModel.uiState.value.casting)
        assertEquals(1, remote.stopCalls)
        assertEquals(0, engine.resumeCalls)
        assertEquals(1, engine.stopCalls)
    }

    @Test fun explicitStopCancelsThePendingDlnaTransferBeforeItPublishesAProxy() = runTest {
        val remote = RecordingDlnaEngine()
        val dlna = DlnaController(ContextWrapper(null), remote, backgroundScope,
            initLibrary = {}, playerFactory = { _, _, _ -> null })
        bindViewModel(dlna = dlna)
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        dlna.setDiscoveryEnabled(true)
        runCurrent()
        val source = CompletableDeferred<CastSource?>()
        var cancelled = false
        engine.muxedSourceLoader = {
            try { source.await() }
            finally { cancelled = true }
        }
        viewModel.onCastDevice(dlna.state.value.devices.single().id)
        assertFalse(cancelled)
        viewModel.stopPlayback()
        runCurrent()
        assertTrue("STOP must cancel the VM-owned transfer waiter", cancelled)
        source.complete(CastSource(watchId, "Late source", 60, null, null))
        runCurrent()
        assertEquals(0, remote.castCalls)
        assertFalse(dlna.state.value.session)
        assertEquals(0, engine.attachCastCalls)
        assertEquals(0, engine.resumeCalls)
        assertNull(engine.snapshot.value.videoId)
    }

    @Test fun ordinaryExitStillPreservesPlaybackWhenBackgroundPlayIsEnabled() {
        bindViewModel()
        preferences.setEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY, true)
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        viewModel.stopOnExit()
        assertFalse(viewModel.uiState.value.visible)
        assertTrue(engine.snapshot.value.prepared)
        assertTrue(engine.snapshot.value.isPlaying)
        assertEquals(watchId, engine.snapshot.value.videoId)
        assertEquals(0, engine.stopCalls)
        assertEquals(listOf(false), engine.cancelPendingCalls)
    }

    @Suppress("UNCHECKED_CAST")
    private fun castState() = cast.javaClass.getDeclaredField("_state").apply { isAccessible = true }
        .get(cast) as MutableStateFlow<CastUiState>

    private fun installChromecastSession(connected: Boolean = true) {
        // A session that has not opened a socket still exercises the controller's real
        // endSession callback and remote/proxy teardown without network IO.
        val session = CastV2Session.forDefaultMediaReceiver("127.0.0.1", 8009,
            object : CastV2Session.Listener {
                override fun onConnected() = Unit
                override fun onMediaStatus(playerState: String?, positionMs: Long, durationMs: Long, idleReason: String?) = Unit
                override fun onLaunchError(reason: String) = Unit
                override fun onChannelError(reason: String) = Unit
                override fun onClosed() = Unit
            })
        cast.javaClass.getDeclaredField("currentSession").apply { isAccessible = true }.set(cast, session)
        castState().value = CastUiState(chromecastSession = connected, deviceName = "Receiver")
    }

    @Test fun pipDismissalKeepsTheConnectedCastAndOnlyPausesLocalPlayback() {
        bindViewModel()
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        @Suppress("UNCHECKED_CAST")
        val state = cast.javaClass.getDeclaredField("_state").apply { isAccessible = true }
            .get(cast) as MutableStateFlow<CastUiState>
        state.value = state.value.copy(linkConnected = true, linkUrl = "http://127.0.0.1/player")
        viewModel.onPipDismissed()
        assertTrue(cast.state.value.linkConnected)
        assertEquals("http://127.0.0.1/player", cast.state.value.linkUrl)
        assertEquals(0, engine.stopCalls)
        assertFalse(engine.snapshot.value.isPlaying)
        assertFalse(viewModel.uiState.value.visible)
    }

    @Test fun audioQualitySelectionAndActiveBitrateMergeFromSnapshot() = runTest {
        bindViewModel()
        viewModel.openVideo(watchId)
        val format = Format(bitrate = 128_000, audioOnly = true, mimeType = "audio/mp4")
        engine.publishAudio(format, listOf(256_000, 128_000, 48_000))
        viewModel.onAudioQuality(128_000)
        assertEquals(128_000, engine.audioQualityBitrate)
        assertEquals(128_000, viewModel.uiState.value.audioBitrate)
        assertEquals(128_000, viewModel.uiState.value.audioQualityBitrate)
        assertEquals(listOf(256_000, 128_000, 48_000), viewModel.uiState.value.audioQualities)
    }

    @Test fun openingANewVideoRestoresOutputVisibilityAfterTheActivityStartsHidden() {
        bindViewModel()
        viewModel.setVideoVisible(false)
        viewModel.openVideo(watchId)
        assertTrue(engine.outputVisible)
    }

    @Test fun sleepTimerFadesVolumeLocallyAndPausesAtExpiry() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        bindViewModel(sleepClockMs = { testScheduler.currentTime })
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        runCurrent()
        viewModel.onSleepTimerMinutes(1)
        runCurrent()
        assertEquals(60_000L, viewModel.uiState.value.sleepTimerRemainingMs)
        assertTrue(viewModel.uiState.value.sleepTimerActive)
        advanceTimeBy(58_500L)
        runCurrent()
        assertTrue(engine.snapshot.value.isPlaying)
        assertTrue(engine.volumeScales.any { it < 1f })
        advanceTimeBy(2_000L)
        runCurrent()
        assertFalse(engine.snapshot.value.isPlaying)
        assertEquals(1f, engine.volumeScales.last())
        assertNull(viewModel.uiState.value.sleepTimerRemainingMs)
        assertFalse(viewModel.uiState.value.sleepTimerActive)
    }

    @Test fun sleepTimerSkipsLocalVolumeFadeWhileCastingAndStillPauses() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        bindViewModel(sleepClockMs = { testScheduler.currentTime })
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        installChromecastSession(connected = true)
        runCurrent()
        viewModel.onSleepTimerMinutes(1)
        advanceTimeBy(60_500L)
        runCurrent()
        assertFalse(engine.snapshot.value.isPlaying)
        assertTrue(engine.volumeScales.all { it == 1f })
        assertNull(viewModel.uiState.value.sleepTimerRemainingMs)
    }

    @Test fun sleepTimerExtendAddsFiveMinutesAndRestoresVolumeDuringFade() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        bindViewModel(sleepClockMs = { testScheduler.currentTime })
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        runCurrent()
        viewModel.onSleepTimerMinutes(1)
        advanceTimeBy(58_500L)
        runCurrent()
        assertTrue(engine.volumeScales.last() < 1f)
        viewModel.onSleepTimerExtend(5)
        runCurrent()
        assertEquals(1f, engine.volumeScales.last())
        assertTrue((viewModel.uiState.value.sleepTimerRemainingMs ?: 0L) > 60_000L)
        advanceTimeBy(10_000L)
        runCurrent()
        assertTrue(engine.snapshot.value.isPlaying)
        advanceTimeBy(300_000L)
        runCurrent()
        assertFalse(engine.snapshot.value.isPlaying)
        assertNull(viewModel.uiState.value.sleepTimerRemainingMs)
    }

    @Test fun sleepTimerEndOfTrackStopsPlaybackAndPreventsAutoAdvance() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        bindViewModel(sleepClockMs = { testScheduler.currentTime })
        queue.setEnabled(true)
        queue.add(QueueItem(watchId, watchUrl, "First"))
        queue.add(QueueItem("bbbbbbbbbbb", VideoId.watchUrl("bbbbbbbbbbb"), "Second"))
        viewModel.openVideo(watchId)
        engine.settle(watchId)
        runCurrent()
        viewModel.onSleepTimerEndOfTrack()
        assertTrue(viewModel.uiState.value.sleepTimerEndOfTrack)
        assertTrue(viewModel.uiState.value.sleepTimerActive)
        engine.finish()
        runCurrent()
        assertFalse(engine.snapshot.value.isPlaying)
        assertEquals(listOf(watchUrl), engine.playCalls)
        assertFalse(viewModel.uiState.value.sleepTimerEndOfTrack)
        assertFalse(viewModel.uiState.value.sleepTimerActive)
    }

    /** Records playback commands; only [settle] marks the snapshot prepared so recast waiters resume when the test decides. */
    private class FakeEngine : PlaybackApi {
        private val _snapshot = MutableStateFlow(PlaybackSnapshot())
        override val snapshot: StateFlow<PlaybackSnapshot> = _snapshot.asStateFlow()

        val playCalls = mutableListOf<String>()
        val reloadPositions = mutableListOf<Long>()
        val volumeScales = mutableListOf<Float>()
        var resumeCalls = 0
        var qualityUnavailable = false
        var stopCalls = 0
        var beforeStop: (() -> Unit)? = null
        val cancelPendingCalls = mutableListOf<Boolean>()
        var audioOnlyEnabled = false
            private set
        var audioQualityBitrate: Int? = null
            private set
        fun publishAudio(format: Format, qualities: List<Int>) {
            _snapshot.value = _snapshot.value.copy(
                prepared = true,
                audioFormat = format,
                audioQualities = qualities,
            )
        }
        var castSourceLoader: (suspend () -> CastSource?)? = null
        var muxedSourceLoader: (suspend () -> CastSource?)? = null
        var attachCastCalls = 0
        var outputVisible = true
            private set
        override fun setVideoVisible(visible: Boolean) { outputVisible = visible }
        override fun setAudioOnly(enabled: Boolean, rebuildIfNeeded: Boolean) { audioOnlyEnabled = enabled }
        override fun setVolumeScale(scale: Float) { volumeScales += scale }

        fun metadata(title: String, author: String?, captions: List<String> = emptyList()) {
            _snapshot.value = _snapshot.value.copy(title = title, author = author, subtitleCues = captions)
        }

        fun fail(report: PlaybackFailureReport) {
            _snapshot.value = _snapshot.value.copy(error = report.summary, failureReport = report,
                positionMs = _snapshot.value.positionMs + 1, prepared = false, isPlaying = false)
        }

        fun finish() {
            _snapshot.value = _snapshot.value.copy(ended = true, isPlaying = false)
            onEnded?.invoke()
        }

        fun settle(videoId: String, positionMs: Long = 0L) {
            _snapshot.value = _snapshot.value.copy(
                videoId = videoId,
                positionMs = positionMs,
                prepared = true,
                error = null,
                failureReport = null,
                isPlaying = true,
                userWantsPlay = true,
                ended = false,
            )
        }

        override var onEnded: (() -> Unit)? = null
        override var onCastError: (() -> Unit)? = null
        override var onCastManifestReload: (() -> Unit)? = null
        override var onWatchContext: ((videoId: String, tracking: PlayerTracking?, sessionGeneration: Long) -> Unit)? = null

        override fun play(urlOrId: String) {
            playCalls += urlOrId
            _snapshot.value = _snapshot.value.copy(
                videoId = VideoId.parse(urlOrId),
                url = urlOrId,
                prepared = false,
                isPlaying = false,
                userWantsPlay = true,
            )
        }
        override fun playAt(urlOrId: String, positionMs: Long, playWhenReady: Boolean, reload: Boolean) {
            if (reload) reloadPositions += positionMs
            super<PlaybackApi>.playAt(urlOrId, positionMs, playWhenReady, reload)
        }
        override fun retry() = Unit
        override fun stop() { stopCalls++; beforeStop?.invoke(); _snapshot.value = PlaybackSnapshot() }
        override fun setVideoSurface(surface: SurfaceView?) = Unit
        override fun playOrPause() { if (_snapshot.value.userWantsPlay) pause() else play() }
        override fun play() { resumeCalls++; _snapshot.value = _snapshot.value.copy(isPlaying = true, userWantsPlay = true) }
        override fun pause() { _snapshot.value = _snapshot.value.copy(isPlaying = false, userWantsPlay = false) }
        override fun cancelPending(pausePlayback: Boolean) {
            cancelPendingCalls += pausePlayback
            if (pausePlayback) _snapshot.value = _snapshot.value.copy(isPlaying = false, userWantsPlay = false)
        }

        override fun pauseLocal() {
            _snapshot.value = _snapshot.value.copy(isPlaying = false)
        }

        override fun markReceiverIdentity(videoId: String, title: String, author: String?) = Unit
        override fun seekTo(positionMs: Long) { _snapshot.value = _snapshot.value.copy(positionMs = positionMs, ended = false) }
        override fun seekRelative(offsetMs: Long) = Unit
        override fun setSpeed(speed: Float) { _snapshot.value = _snapshot.value.copy(speed = speed) }
        override fun setSpeedHold(active: Boolean) = Unit
        override fun setLoopMode(mode: LoopMode) { _snapshot.value = _snapshot.value.copy(loopMode = mode) }
        override fun setQuality(label: String?) {
            if (qualityUnavailable) throw QualityUnavailableException()
        }
        override fun setAudioQuality(bitrate: Int?) {
            audioQualityBitrate = bitrate
            _snapshot.value = _snapshot.value.copy(audioQualityBitrate = bitrate)
        }
        override fun setSubtitle(trackKey: String?): Boolean = true
        override fun setAudioTrack(trackKey: String?) = Unit
        override fun currentCastSource(): CastSource? = null
        override suspend fun prepareCastSource(): CastSource? = castSourceLoader?.invoke()
        override fun currentMuxedCastSource(): CastSource? = null
        override suspend fun prepareMuxedCastSource(): CastSource? = muxedSourceLoader?.invoke()
        override fun refreshCastUrl(token: String, videoId: String?, itag: Int?): String? = null
        override fun attachCastPlayer(delegate: Player?): Boolean { attachCastCalls++; return false }
        override fun setQueueNavigation(hasNext: Boolean, hasPrevious: Boolean) = Unit
        override fun cancelSponsorSkip() = Unit
        override fun skipSponsorNow() = Unit
        override fun skipSponsorChipSegment() = Unit
    }

    private class RecordingDlnaEngine : DlnaEngine {
        var stopCalls = 0
        var castCalls = 0
        override suspend fun search(timeoutMs: Long) = listOf(
            DLNACast.Device("http://192.168.1.2/desc", "Receiver", "192.168.1.2", true))
        override suspend fun cast(device: DLNACast.Device, url: String, title: String, mimeType: String): Boolean {
            castCalls++
            return true
        }
        override suspend fun play() = true
        override suspend fun pause() = true
        override suspend fun stop(): Boolean { stopCalls++; return true }
        override suspend fun seek(positionMs: Long) = true
        override suspend fun progress(): Pair<Long, Long> = 0L to 60_000L
        override suspend fun transportState() = DLNACast.PlaybackState.PLAYING
        override fun clearProgressCache() = Unit
    }
}
