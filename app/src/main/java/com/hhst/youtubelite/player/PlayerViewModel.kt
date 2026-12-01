@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.player

import android.content.Context
import android.os.SystemClock
import android.view.SurfaceView
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.hhst.youtubelite.R
import com.hhst.youtubelite.cast.CastController
import com.hhst.youtubelite.cast.CastDevice
import com.hhst.youtubelite.cast.CastFailureReport
import com.hhst.youtubelite.cast.DlnaController
import com.hhst.youtubelite.cast.DlnaUiState
import com.hhst.youtubelite.cast.LocalStreamProxy
import com.hhst.youtubelite.core.HapticsController
import com.hhst.youtubelite.core.JsonCache
import com.hhst.youtubelite.core.PipSupport
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.PlaybackSample
import com.hhst.youtubelite.data.media.PlaybackWatchReporting
import com.hhst.youtubelite.data.media.ReportingVideo
import com.hhst.youtubelite.diagnostics.PlaybackFailureReport
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.extractor.Chapter
import com.hhst.youtubelite.extractor.VideoId
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.music.domain.MusicRepository
import com.hhst.youtubelite.music.presentation.MusicPlayback
import com.hhst.youtubelite.navigation.WatchTransition
import com.hhst.youtubelite.music.playback.MusicNextTrackPrewarmer
import com.hhst.youtubelite.music.domain.MusicMetadata
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.navigation.VideoCaptureResult
import com.hhst.youtubelite.navigation.VideoHandoffTicket
import com.hhst.youtubelite.player.datasource.AudioTrackChoice
import com.hhst.youtubelite.player.engine.CastSource
import com.hhst.youtubelite.player.engine.LoopMode
import com.hhst.youtubelite.player.engine.PlaybackApi
import com.hhst.youtubelite.player.engine.PlaybackDiagnostics
import com.hhst.youtubelite.player.engine.PlaybackContentKind
import com.hhst.youtubelite.player.engine.PlaybackNotice
import com.hhst.youtubelite.player.engine.PlaybackSnapshot
import com.hhst.youtubelite.player.engine.PlaybackProgressPulse
import com.hhst.youtubelite.player.engine.QualityUnavailableException
import com.hhst.youtubelite.player.engine.PlaybackViewport
import com.hhst.youtubelite.player.engine.SubtitleTrack
import com.hhst.youtubelite.player.service.PlaybackCommandRouter
import com.hhst.youtubelite.player.engine.WatchNextVideoPrewarmer
import com.hhst.youtubelite.player.sponsor.SponsorBlockManager
import com.hhst.youtubelite.player.surface.GestureMath.GestureZone
import com.hhst.youtubelite.player.surface.PlayerPlaybackActions
import com.hhst.youtubelite.player.surface.PlayerUi
import com.hhst.youtubelite.player.surface.ResizeMode
import com.hhst.youtubelite.player.surface.SubtitleStyle
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface GestureUi {
    data class DoubleTapSeek(val forward: Boolean, val accumMs: Long) : GestureUi
    data object SpeedHold : GestureUi
    data class Scrub(val targetMs: Long, val deltaMs: Long) : GestureUi
    data class EdgeSlider(val volume: Boolean, val percent: Int) : GestureUi
}

enum class MediaKind { NONE, WATCH, SHORTS }

data class PlayerUiState(
    val diagnostics: PlaybackDiagnostics = PlaybackDiagnostics(),
    val visible: Boolean = false,
    val fullscreen: Boolean = false,
    val fullscreenKeepsOrientation: Boolean = false,
    val fullscreenRestoresEntryOrientation: Boolean = false,
    val controlsVisible: Boolean = true,
    val loading: Boolean = false,
    val isPlaying: Boolean = false,
    val userWantsPlay: Boolean = false,
    val shortPausedByUser: Boolean = false,
    val durationMs: Long = 0L,
    val speed: Float = 1f,
    val title: String = "",
    val author: String? = null,
    val isLive: Boolean = false,
    val videoId: String? = null,
    /** Media is attached; the first video frame may still be pending. */
    val prepared: Boolean = false,
    val firstFrameRendered: Boolean = false,
    /** This load has rendered video, even if a replacement surface is still waiting for its frame. */
    val hasRenderedVideoFrame: Boolean = false,
    val url: String? = null,
    val loopMode: LoopMode = LoopMode.QUEUE_NEXT,
    val qualityLabel: String? = null,
    val qualities: List<String> = emptyList(),
    val audioQualityBitrate: Int? = null,
    val audioQualities: List<Int> = emptyList(),
    val audioQualityLoading: Boolean = false,
    val subtitleKey: String? = null,
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    val audioTracks: List<AudioTrackChoice> = emptyList(),
    val audioTrackKey: String? = null,
    val error: String? = null,
    val notice: PlaybackNotice? = null,
    val failureReport: PlaybackFailureReport? = null,
    val failureDialogVisible: Boolean = false,
    /** True while the time bar is being dragged; keeps chrome from auto-hiding. */
    val scrubbing: Boolean = false,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val locked: Boolean = false,
    val queueItems: List<QueueItem> = emptyList(),
    val queueEnabled: Boolean = false,
    /** Owner of the published queue; gesture commits carry it back for validation. */
    val queueOwner: QueueOwner = QueueOwner.DEVICE,
    val sponsorSegments: List<SponsorBlockManager.Segment> = emptyList(),
    val resizeMode: ResizeMode = ResizeMode.Fit,
    val pipAvailable: Boolean = false,
    val ended: Boolean = false,
    val mini: Boolean = false,
    val pageHeightDp: Int? = null,
    val pageTopDp: Int? = null,
    val pageLeftDp: Int = 0,
    val pageWidthDp: Int? = null,
    val pageViewportWidthDp: Int? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val chapters: List<Chapter> = emptyList(),
    /** Quality actually rendering; badge shows "Auto · 720p" when unpinned. */
    val activeQuality: String? = null,
    val subtitleEnabled: Boolean = false,
    val videoItag: Int? = null,
    val audioBitrate: Int = 0,
    val audioSampleRate: Int = 0,
    val audioChannels: Int = 0,
    val sponsorCountdownSec: Int? = null,
    val sponsorChip: Boolean = false,
    /** True when [sponsorChip] targets a highlight point (chip jumps TO it). */
    val sponsorChipHighlight: Boolean = false,
    /** Seek counter from the engine; watch reporting re-anchors its interval on change. */
    val discontinuityEpoch: Long = 0,
    val casting: Boolean = false,
    val castingDeviceName: String? = null,
    val castLinkUrl: String? = null,
    val castLinkConnected: Boolean = false,
    val castAvailable: Boolean = false,
    val castDevices: List<CastDevice> = emptyList(),
    val castFailure: CastFailureReport? = null,
    val subtitleStyle: SubtitleStyle = SubtitleStyle(),
    val music: MusicMetadata? = null,
    // UI host ownership is independent of the actual content metadata.
    val musicPresentation: Boolean = false,
    val artwork: String? = null,
    val queueEntryId: String? = null,
    val musicRepeatAll: Boolean = false,
    val musicShuffle: Boolean = false,
    val isMuted: Boolean = false,
    val isAutoplayEnabled: Boolean = true,
    val musicVideoView: Boolean = false,
    val loopedChapterIndex: Int? = null,
    val sleepTimerRemainingMs: Long? = null,
    val sleepTimerEndOfTrack: Boolean = false,
) {
    val isMusicPlayer: Boolean get() = music != null || musicPresentation

    val sleepTimerActive: Boolean
        get() = sleepTimerEndOfTrack || (sleepTimerRemainingMs != null && sleepTimerRemainingMs > 0L)
}

/** Process-scoped Koin single: background play and queue auto-advance must outlive the activity. */
class PlayerViewModel(
    private val engine: PlaybackApi,
    private val queue: QueueRepository,
    private val prefs: ExtensionManager,
    private val cache: JsonCache,
    private val cast: CastController,
    private val dlna: DlnaController? = null,
    private val appContext: Context? = null,
    private val haptics: HapticsController? = null,
    private val nextVideo: (suspend (String) -> String?)? = null,
    private val reporting: PlaybackWatchReporting? = null,
    private val identityChanges: Flow<Long> = MediaSession.changes.map { it.generation },
    musicRepository: MusicRepository? = null,
    private val sleepClockMs: () -> Long = System::currentTimeMillis,
    private val musicNextPrewarmer: MusicNextTrackPrewarmer? = null,
    private val watchNextPrewarmer: WatchNextVideoPrewarmer? = null,
) : ViewModel(), PlayerPlaybackActions {

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()
    private val _diagnosticsFallback = MutableStateFlow(PlaybackDiagnostics())
    /** Decoupled 1 Hz playback diagnostics collected only when Stats for Nerds is open. */
    val diagnosticsState: StateFlow<PlaybackDiagnostics> = engine.diagnostics ?: _diagnosticsFallback.asStateFlow()
    private val pipActive = MutableStateFlow(false)
    val musicPlayback = musicRepository?.let { MusicPlayback(it, queue, viewModelScope,
        autoplay = { prefs.isEnabled(PreferenceKeys.MUSIC_AUTOPLAY) }, autoLoadExtras = false) { MediaSession.snapshot().generation } }


    // Position and gesture overlays live outside [PlayerUiState] so high-frequency ticks recompose only their leaves.
    private val _positionState = mutableLongStateOf(0L)
    private val _bufferedPositionState = mutableLongStateOf(0L)

    private val _gestureState = mutableStateOf<GestureUi?>(null)
    private val _hintState = mutableStateOf<String?>(null)
    private val _subtitleCuesState = mutableStateOf<List<String>>(emptyList())

    val positionState: State<Long> get() = _positionState
    val bufferedPositionState: State<Long> get() = _bufferedPositionState

    val gestureState: State<GestureUi?> get() = _gestureState

    val hintState: State<String?> get() = _hintState

    val subtitleCuesState: State<List<String>> get() = _subtitleCuesState


    private val hintCastFailed: String by lazy {
        appContext?.getString(R.string.cast_failed) ?: "Cast failed"
    }

    private val hintSubtitleUnavailable: String by lazy {
        appContext?.getString(R.string.subtitle_unavailable) ?: "Subtitle unavailable"
    }

    private val hintSleepTimerStopped: String by lazy {
        appContext?.getString(R.string.sleep_timer_stopped) ?: "Sleep timer paused playback"
    }

    private var sleepTimerJob: Job? = null
    private var sleepTimerDeadlineMs: Long? = null
    private var sleepTimerEndOfTrackActive = false

    /** Avoid rewriting the queue on every 4 Hz snapshot tick. */
    private var queuedSignature: String? = null

    private var speedBeforeHold: Float? = null

    private val fullscreenState = FullscreenState()

    private var seekAccumMs = 0L
    private var lastSeekTapAt = 0L

    private var scrubAnchorMs: Long? = null

    /** Supersedes in-flight cast-handoff waiters when a newer play/close wins. */
    private var playbackRequestSeq = 0
    private var dlnaTransfer: Job? = null
    private var castReloadJob: Job? = null
    private var handledEndSeq: Int? = null
    private val autoplayRequestId = AtomicLong()

    /** Last notification nav push; snapshots tick on state transitions, refresh is not free. */
    private var lastNavNext: Boolean? = null
    private var lastNavPrev: Boolean? = null
    private var lastRestartAvailable: Boolean? = null
    private var lastChapterLoopSeekAt = 0L

    /** Held until the next session starts so a late session-end echo cannot resume local playback behind the user's back. */
    private var userCastStop = false
    private var stoppingFilteredPlayback = false

    /** Installed once in the init block; the process-scoped router is never re-pointed. */
    private val commandHandler = object : PlaybackCommandRouter.Handler {
        override fun onPlayPause() { this@PlayerViewModel.onPlayPause() }
        override fun onPlay() { autoplayRequestId.incrementAndGet(); engine.play() }
        override fun onPause() { autoplayRequestId.incrementAndGet(); engine.pause() }
        override fun onStop() { stopPlayback() }
        override fun onNext() { skipToNext() }
        override fun onPrevious() { skipToPrevious() }
    }

    fun gestureEnabled(zone: GestureZone): Boolean =
        prefs.isEnabled(gesturePrefKey(zone, _uiState.value.fullscreen))

    private var playlistItems: List<QueueItem> = emptyList()
    private var playlistActive = false
    private var currentMusicItem: QueueItem? = null
    private var activeQueueEntryId: String? = null
    private var activeQueueOwner: QueueOwner? = null
    private var musicQueueOwner: QueueOwner? = null
    private val musicShufflePlayed = mutableSetOf<String>()
    /** The first notification establishes the startup identity, rather than switching it. */
    private var identityGeneration: Long? = null
    @Volatile private var inShorts = false
    private var shortsHoldWasPlaying = false
    private var shortsHeldItemId: String? = null
    private var shortsResumeOnOpen = false
    @Volatile private var mediaKind = MediaKind.NONE
    val currentMediaKind: MediaKind get() = mediaKind
    private val sessionTrail = ArrayDeque<String>()
    private var relatedNext: Pair<String, String?>? = null
    private var relatedJob: Job? = null

    init {
        val rememberedResize = if (prefs.isEnabled(PreferenceKeys.REMEMBER_RESIZE_MODE)) {
            cache.get(KEY_RESIZE, String::class.java)
                ?.let { runCatching { ResizeMode.valueOf(it) }.getOrNull() }
        } else {
            null
        }
        val resize = rememberedResize ?: ResizeMode.Fit
        _uiState.update {
            it.copy(
                resizeMode = resize,
                pipAvailable = pipEnabled(),
                isAutoplayEnabled = prefs.isEnabled(PreferenceKeys.ENABLE_AUTOPLAY),
                subtitleStyle = SubtitleStyle.decode(
                    cache.get(KEY_SUBTITLE_STYLE, String::class.java),
                ),
            )
        }
        viewModelScope.launch {
            engine.snapshot.collect { s -> mergeSnapshot(s) }
        }
        engine.progress?.let { pulses ->
            viewModelScope.launch {
                pulses.collect { pulse -> onProgressPulse(pulse) }
            }
        }
        viewModelScope.launch {
            _uiState.map { it.controlsVisible || it.isMusicPlayer || it.loopedChapterIndex != null }
                .distinctUntilChanged()
                .collect { highFreq -> engine.setProgressHighFrequency(highFreq) }
        }
        // Playback responses carry short-lived watch-reporting endpoints; the session owner consumes them keyed by media identity.
        engine.onWatchContext = { videoId, tracking, generation -> reporting?.armTracking(videoId, tracking, generation) }
        engine.onWatchBoundary = { state, position ->
            reporting?.finishPlayback(PlaybackSample(state.videoId, position,
                state.durationMs, state.isPlaying, state.discontinuityEpoch, ended = state.ended))
        }
        viewModelScope.launch {
            combine(
                _uiState.map { it.fullscreen to it.mini }.distinctUntilChanged(),
                pipActive,
            ) { (fullscreen, mini), pip ->
                when {
                    pip -> PlaybackViewport.PIP
                    fullscreen -> PlaybackViewport.FULLSCREEN
                    mini -> PlaybackViewport.MINI
                    else -> PlaybackViewport.PORTRAIT
                }
            }.distinctUntilChanged().collect { viewport ->
                engine.setAutoViewport(viewport)
            }
        }
        viewModelScope.launch {
            queue.state.collect { q ->
                val nav = queueNavAvailability()
                pushNavIfChanged(nav.next, nav.previous)
                _uiState.update {
                    it.copy(
                        queueItems = q.items,
                        queueEnabled = q.enabled,
                        // Attribution for gesture commits (drag reorder), not display data.
                        queueOwner = queue.currentOwner(),
                        queueEntryId = activeQueueEntryId(engine.snapshot.value.videoId),
                        hasNext = nav.next,
                        hasPrevious = nav.previous,
                    )
                }
            }
        }
        viewModelScope.launch {
            var revision = KeywordFilters.state.value.revision
            KeywordFilters.state.collect { filters ->
                queue.refreshKeywordFilters()
                if (filters.revision != revision) {
                    revision = filters.revision
                    relatedJob?.cancel()
                    relatedNext = null
                    autoplayRequestId.incrementAndGet()
                    sessionTrail.clear()
                }
                val current = engine.snapshot.value
                if (filters.rules.blocks(current.title, current.author) ||
                    currentMusicItem?.takeIf { it.videoId == current.videoId }?.isBlocked(filters.rules) == true
                ) discardFilteredPlayback()
                else {
                    _subtitleCuesState.value = current.subtitleCues.filterNot { filters.rules.blocks(it) }
                    _uiState.update { state -> state.copy(chapters = current.chapters.filterNot { filters.rules.blocks(it.title) }) }
                }
                refreshNavAvailability()
            }
        }
        viewModelScope.launch {
            identityChanges.collect { generation ->
                val previousGeneration = identityGeneration
                val previousOwner = queue.currentOwner()
                queue.activate()
                // StateFlow skips structurally equal states: republish the owner or drag commits validate against a stale owner.
                _uiState.update { state -> state.copy(queueOwner = queue.currentOwner()) }
                identityGeneration = generation
                if (previousGeneration == null) return@collect
                if (previousGeneration == generation && previousOwner == queue.currentOwner()) return@collect
                // The previous identity's playlist, back trail and prefetch die with it; the current video keeps playing.
                playlistActive = false
                playlistItems = emptyList()
                sessionTrail.clear()
                musicShufflePlayed.clear()
                val currentMusic = currentMusicItem?.let { it.copy(music = it.music?.copy(playlistId = null)) }
                currentMusicItem = currentMusic
                musicPlayback?.reset()
                currentMusic?.let { musicPlayback?.open(it) }
                relatedNext = null
                relatedJob?.cancel()
                queuedSignature = null
                refreshNavAvailability()
            }
        }
        viewModelScope.launch {
            val dlnaState: Flow<DlnaUiState> = dlna?.state ?: flowOf(DlnaUiState())
            combine(cast.state, dlnaState) { c, d -> c to d }.collect { (c, d) ->
                _uiState.update {
                    it.copy(
                        casting = c.chromecastSession || d.session,
                        castingDeviceName = c.deviceName ?: d.deviceName,
                        castLinkUrl = c.linkUrl,
                        castLinkConnected = c.linkConnected,
                        castAvailable = c.available || d.available,
                        castDevices = c.devices + d.devices,
                        castFailure = d.failure ?: c.failure ?: it.castFailure,
                    )
                }
            }
        }
        dlna?.initialize()
        dlna?.let { d ->
            d.onSessionEnded = {
                if (!userCastStop) {
                    detachCastAndResumeLocal(d.stopCasting(), resume = true)
                }
                d.endSession()
                cast.stopLink()
            }
            d.onSessionFailed = {
                if (!userCastStop) {
                    detachCastAndResumeLocal(d.stopCasting(), resume = false)
                    onHint(hintCastFailed)
                }
                d.endSession()
                cast.stopLink()
            }
        }
        engine.onEnded = { onPlaybackEnded() }
        engine.onCastManifestReload = { recastPublishedSource() }
        cast.onSessionStarted = ::onCastSessionStarted
        cast.onSessionEnded = {
            if (!userCastStop) {
                detachCastAndResumeLocal(cast.stopCasting(), resume = true)
            }
        }
        cast.onSessionFailed = {
            if (!userCastStop) {
                detachCastAndResumeLocal(cast.stopCasting(), resume = false)
                onHint(hintCastFailed)
            }
        }
        // Already detached (and resumed local unless a recast was in flight); end whichever route is active.
        engine.onCastError = {
            if (!userCastStop) teardownCasting()
        }
        cast.urlRefresher = object : LocalStreamProxy.UrlRefresher {
            override fun refreshUrl(token: String, videoId: String?, itag: Int?) = engine.refreshCastUrl(token, videoId, itag)
            override fun backupUrl(token: String, videoId: String?, itag: Int?, failedProfile: String?) = engine.backupCastUrl(token, videoId, itag, failedProfile)
        }
        PlaybackCommandRouter.handler = commandHandler
        // Poll link liveness only while a link is live: 5 s stays snappy against the proxy's 30 s window without busy-polling an idle session.
        viewModelScope.launch {
            while (true) {
                if (cast.state.value.linkUrl == null) {
                    cast.state.first { it.linkUrl != null }
                }
                cast.refreshLinkBanner()
                delay(5_000)
            }
        }
    }

    private fun pushNavIfChanged(next: Boolean, prev: Boolean) {
        if (next == lastNavNext && prev == lastNavPrev) return
        lastNavNext = next
        lastNavPrev = prev
        engine.setQueueNavigation(next, prev)
    }

    private fun mergeSnapshot(s: PlaybackSnapshot) {
        if (KeywordFilters.blocks(s.title, s.author)) {
            maybeSyncQueue(s)
            discardFilteredPlayback()
            return
        }
        if (_uiState.value.ended && !s.ended) {
            // Replaying/seeking also invalidates any previous end-of-video query.
            autoplayRequestId.incrementAndGet()
            handledEndSeq = null
        }
        val hasSeparateProgress = engine.progress != null
        if (!hasSeparateProgress) {
            _positionState.longValue = s.positionMs
            _bufferedPositionState.longValue = s.bufferedPositionMs
        }
        if (engine.diagnostics == null) {
            _diagnosticsFallback.value = s.diagnostics
        }
        _subtitleCuesState.value = s.subtitleCues.filterNot { KeywordFilters.blocks(it) }
        if (!hasSeparateProgress) {
            maybePrewarmNextMusicTrack(s, s.positionMs)
            maybePrewarmNextWatchVideo(s, s.positionMs)
        }
        lastRestartAvailable = currentPositionMs() > PREVIOUS_RESTART_MS
        val nav = queueNavAvailability()
        pushNavIfChanged(nav.next, nav.previous)
        _uiState.update {
            it.copy(
                diagnostics = s.diagnostics,
                loading = s.isBuffering && s.userWantsPlay,
                isPlaying = s.isPlaying,
                userWantsPlay = s.userWantsPlay,
                durationMs = s.durationMs,
                speed = s.speed,
                title = if (it.music != null && it.videoId == s.videoId) it.title else s.title,
                author = if (it.music != null && it.videoId == s.videoId) it.author else s.author,
                isLive = s.isLive,
                videoId = s.videoId,
                queueEntryId = activeQueueEntryId(s.videoId),
                prepared = s.prepared,
                firstFrameRendered = s.firstFrameRendered,
                hasRenderedVideoFrame = s.hasRenderedVideoFrame,
                url = s.url,
                loopMode = s.loopMode,
                qualityLabel = s.qualityLabel,
                qualities = s.qualities,
                audioQualityBitrate = s.audioQualityBitrate,
                audioQualities = s.audioQualities,
                audioQualityLoading = s.audioQualityLoading,
                activeQuality = s.activeQuality,
                subtitleKey = s.subtitleKey,
                subtitleEnabled = s.subtitleEnabled,
                subtitleTracks = s.subtitleTracks,
                audioTracks = s.audioTracks,
                audioTrackKey = s.audioTrackKey,
                error = s.error,
                notice = s.notice,
                failureReport = s.failureReport,
                failureDialogVisible = s.failureReport != null &&
                    (it.failureReport?.id != s.failureReport.id || it.failureDialogVisible),
                hasNext = nav.next,
                hasPrevious = nav.previous,
                sponsorSegments = s.sponsorSegments,
                // Force controls on only when the screen ENTERS error/ended (retry/replay must show); afterwards the user's hide toggle must stick.
                controlsVisible = if ((s.error != null || s.notice != null || s.ended) && !(it.error != null || it.notice != null || it.ended)) {
                    true
                } else {
                    it.controlsVisible
                },
                ended = s.ended,
                videoWidth = s.videoWidth,
                videoHeight = s.videoHeight,
                chapters = s.chapters.filterNot { KeywordFilters.blocks(it.title) },

                videoItag = s.videoFormat?.itag,

                audioBitrate = s.audioFormat?.bitrate?.takeIf { it > 0 } ?: diagnosticsState.value.audioBitrate?.takeIf { it > 0 } ?: 0,
                audioSampleRate = s.audioFormat?.sampleRate ?: 0,
                audioChannels = s.audioFormat?.audioChannels ?: 0,
                sponsorCountdownSec = s.sponsorCountdownSec,
                sponsorChip = s.sponsorChip,
                sponsorChipHighlight = s.sponsorChipHighlight,
                discontinuityEpoch = s.discontinuityEpoch,
                loopedChapterIndex = if (it.videoId != s.videoId) null else it.loopedChapterIndex,
            )
        }
        if (!hasSeparateProgress) {
            maybeLoopChapter(s, s.positionMs)
        }
        maybeSyncQueue(s)
        maybePrefetchRelated(s)
    }

    private fun onProgressPulse(pulse: PlaybackProgressPulse) {
        _positionState.longValue = pulse.positionMs
        _bufferedPositionState.longValue = pulse.bufferedPositionMs
        val restart = pulse.positionMs > PREVIOUS_RESTART_MS
        if (lastRestartAvailable != restart) {
            lastRestartAvailable = restart
            refreshNavAvailability()
        }
        val s = engine.snapshot.value
        maybeLoopChapter(s, pulse.positionMs)
        maybePrewarmNextMusicTrack(s, pulse.positionMs)
        maybePrewarmNextWatchVideo(s, pulse.positionMs)
    }

    private fun maybeLoopChapter(s: PlaybackSnapshot, positionMs: Long) {
        val currentState = _uiState.value
        val loopIdx = currentState.loopedChapterIndex
        if (loopIdx != null && s.isPlaying) {
            val chapters = currentState.chapters
            val chapter = chapters.getOrNull(loopIdx)
            if (chapter != null) {
                val startMs = chapter.startSeconds * 1000L
                val endMs = chapters.getOrNull(loopIdx + 1)?.startSeconds?.times(1000L)
                    ?.takeIf { end -> end > startMs } ?: s.durationMs
                if (endMs > startMs && positionMs >= endMs - 250L) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastChapterLoopSeekAt > 600L) {
                        lastChapterLoopSeekAt = now
                        engine.seekTo(startMs)
                    }
                }
            }
        }
    }

    private fun discardFilteredPlayback() {
        if (stoppingFilteredPlayback) return
        val current = engine.snapshot.value
        if (!KeywordFilters.blocks(current.title, current.author) &&
            currentMusicItem?.takeIf { it.videoId == current.videoId }?.isBlocked() != true
        ) return
        stoppingFilteredPlayback = true
        try {
            stopPlayback()
            _subtitleCuesState.value = emptyList()
            _uiState.update { it.copy(title = "", author = null, videoId = null, url = null,
                visible = false, loading = false, isPlaying = false, userWantsPlay = false,
                prepared = false, firstFrameRendered = false, hasRenderedVideoFrame = false) }
        } finally {
            stoppingFilteredPlayback = false
        }
    }

    private fun maybeSyncQueue(s: PlaybackSnapshot) {
        val id = s.videoId ?: return
        val signature = "$id|${s.title}|${s.author}"
        if (signature == queuedSignature) return
        queuedSignature = signature
        // Only refresh metadata for videos the user already queued — watching must not silently grow a playlist (that made autoplay loop history).
        if (queue.state.value.items.any { it.videoId == id }) {
            queue.upsertPlaying(
                (queue.state.value.items.firstOrNull { it.entryId == queue.state.value.currentEntryId && it.videoId == id }
                    ?: QueueItem(videoId = id)).let { old -> old.copy(
                    url = s.url ?: VideoId.watchUrl(id), title = if (old.music != null) old.title else s.title,
                    author = if (old.music != null) old.author else s.author) },
            )
        }
    }

    /** PiP entry can resume the browse host before the mode callback arrives. */
    fun onPipEntered() {
        _uiState.update { it.copy(mini = false) }
    }

    fun onBrowseOpened() {
        if (!_uiState.value.visible || _uiState.value.mini) return
        if (mediaKind == MediaKind.SHORTS) {
            onShortsStopped()
            return
        }
        if (prefs.isEnabled(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER)) enterMiniPlayer()
        else onLeaveWatch()
    }

    fun openVideo(videoId: String, startSeconds: Long? = null) {
        val id = VideoId.parse(videoId) ?: return
        val returningFromShorts = mediaKind == MediaKind.SHORTS
        inShorts = false
        mediaKind = MediaKind.WATCH
        engine.setShortsMode(false)
        if (playlistActive && playlistItems.none { it.videoId == id }) {
            playlistItems = emptyList()
            playlistActive = false
        }
        val current = engine.snapshot.value
        val musicPresentation = current.videoId == id && _uiState.value.isMusicPlayer
        val switchingPresentation = musicPresentation && _uiState.value.visible
        val startMs = startSeconds?.let(::secondsToMs)
        if (!musicPresentation && current.videoId == id &&
            (current.prepared || startMs == null && _uiState.value.visible)
        ) {
            val reopening = !_uiState.value.visible
            startMs?.let(engine::seekTo)
            if (reopening && !returningFromShorts) engine.play()
            _uiState.update { it.copy(visible = true, mini = false, controlsVisible = true) }
            // A Shorts session turned the engine output off; a same-video restore must turn it back on or the surface stays black.
            engine.setVideoVisible(!audioOnlyBackground)
            return
        }
        queue.endProgram()
        startPlayback(
            VideoId.watchUrl(id),
            keepMini = false,
            kind = MediaKind.WATCH,
            selected = null,
            startPositionMs = startMs ?: current.positionMs.takeIf { switchingPresentation },
            playWhenReady = !switchingPresentation || current.userWantsPlay,
            forceReload = musicPresentation,
        )
    }

    fun resumeMusicPlayer(): Boolean {
        val playback = engine.snapshot.value
        val item = currentMusicItem?.takeIf { it.videoId == playback.videoId }
        if (item != null) {
            musicPlayback?.open(item, keepPlainVideo = _uiState.value.isMusicPlayer)
            _uiState.update { it.copy(visible = true, mini = false, controlsVisible = true) }
            configureAudioOutput(item.music, videoView = _uiState.value.musicVideoView, musicPresentation = _uiState.value.isMusicPlayer)
            return true
        }
        if (playback.videoId != null) return false
        val current = queue.state.value
        val saved = current.items.firstOrNull { it.entryId == current.currentEntryId } ?: return false
        playQueueEntry(saved, keepMini = false, forceMusicPlayer = true)
        return true
    }

    fun setVideoVisible(visible: Boolean) =
        engine.setVideoVisible(visible && !isMusicAudio(_uiState.value.music, _uiState.value.musicVideoView, _uiState.value.isMusicPlayer))

    fun setBackgroundVideoSuppressed(suppressed: Boolean) =
        engine.setBackgroundVideoSuppressed(suppressed && !isCasting())

    fun setPipActive(active: Boolean) {
        pipActive.value = active
    }

    fun onMusicVideoView(enabled: Boolean) {
        if (!_uiState.value.isMusicPlayer) return
        val next = enabled
        _uiState.update { it.copy(musicVideoView = next, fullscreen = if (!next) false else it.fullscreen) }
        val audioOnly = audioOnlyBackground || (!next && prefs.isEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY))
        engine.setAudioOnly(audioOnly, rebuildIfNeeded = true)
        engine.setVideoVisible(!audioOnlyBackground && next)
    }

    fun onShortsOpened() {
        mediaKind = MediaKind.SHORTS
        engine.setShortsMode(true)
        if (inShorts) {
            engine.setVideoVisible(true)
            if (shortsResumeOnOpen) engine.play()
            shortsResumeOnOpen = false
            return
        }
        inShorts = true
        shortsResumeOnOpen = true
        playbackRequestSeq++
        engine.cancelPending(pausePlayback = !_uiState.value.casting)
        engine.pauseLocal()
        if (speedBeforeHold != null) onSpeedHoldEnd()
        fullscreenState.clearAutoEntry()
        _uiState.update { it.copy(visible = false, mini = false, fullscreen = false, locked = false) }
    }

    fun onShortsClosed() {
        if (mediaKind != MediaKind.SHORTS) return
        onShortsStopped()
        inShorts = false
        shortsResumeOnOpen = false
        stopShortsPresentation()
    }

    fun onShortsStopped() {
        if (mediaKind != MediaKind.SHORTS || !inShorts) return
        if (_uiState.value.visible) shortsResumeOnOpen = engine.snapshot.value.userWantsPlay
        onSpeedHoldEnd()
        playbackRequestSeq++
        engine.cancelPending(pausePlayback = true)
        engine.setVideoVisible(false)
        engine.pause()
        stopShortsPresentation()
    }

    /** Shorts never keep a floating window: every presentation flag ends here. */
    private fun stopShortsPresentation() {
        _uiState.update { it.copy(visible = false, mini = false, fullscreen = false, locked = false, musicPresentation = false) }
    }

    fun openShort(videoId: String) {
        val id = VideoId.parse(videoId) ?: return
        inShorts = true
        mediaKind = MediaKind.SHORTS
        engine.setShortsMode(true)
        val current = engine.snapshot.value
        if (!_uiState.value.isMusicPlayer && current.videoId == id && (current.prepared || _uiState.value.visible)) {
            _uiState.update { it.copy(visible = true, mini = false, fullscreen = false) }
            engine.setVideoVisible(true)
            if (shortsResumeOnOpen) engine.play()
        } else {
            // A new short starts at zero; account/local resume belongs to watch playback. Re-entering the prepared short keeps its position.
            startPlayback(
                VideoId.watchUrl(id),
                keepMini = false,
                kind = MediaKind.SHORTS,
                startPositionMs = 0L,
                forceReload = current.videoId == id,
            )
        }
        shortsResumeOnOpen = false
    }

    fun pauseShort() {
        engine.pauseLocal()
        _uiState.update { it.copy(visible = false, fullscreen = false, mini = false) }
        inShorts = false
    }

    /** A swipe started: silence the settled short without leaving the Shorts session. */
    fun holdShortsForSwipe() {
        if (!inShorts) return
        shortsHeldItemId = engine.snapshot.value.videoId
        shortsHoldWasPlaying = engine.snapshot.value.userWantsPlay
        onSpeedHoldEnd()
        engine.pause()
    }

    /** A swipe cancelled back to its origin: only the short the engine still owns resumes; a user-paused short stays paused. */
    fun resumeShortsAfterSwipe(videoId: String) {
        if (!inShorts) return
        val expected = VideoId.parse(videoId)
        val resume = shortsHoldWasPlaying && expected != null && expected == shortsHeldItemId &&
            engine.snapshot.value.videoId == expected
        shortsHeldItemId = null
        shortsHoldWasPlaying = false
        if (resume) engine.play()
    }

    fun onLeaveWatch() {
        val state = _uiState.value
        if (state.mini || !state.visible) return
        if (prefs.isEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY) || state.casting) {
            fullscreenState.clearAutoEntry()
            _uiState.update { it.copy(visible = false, fullscreen = false, locked = false, mini = false) }
            if (state.casting) engine.pauseLocal()
        } else stopAndHide()
    }

    fun enterMiniPlayer() {
        fullscreenState.clearAutoEntry()
        _uiState.update {
            it.copy(
                visible = true,
                mini = true,
                fullscreen = false,
                locked = false,
                controlsVisible = true,
            )
        }
    }

    fun onMiniSwipeRequested() {
        if (mediaKind != MediaKind.WATCH || !prefs.isEnabled(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER)) return
        val state = _uiState.value
        if (!state.visible || state.mini || state.fullscreen) return
        enterMiniPlayer()
    }

    private fun stopAndHide(pausePlayback: Boolean = true) {
        musicNextPrewarmer?.cancel()
        watchNextPrewarmer?.cancel()
        musicPlayback?.reset()
        playbackRequestSeq++
        autoplayRequestId.incrementAndGet()
        fullscreenState.clearAutoEntry()
        if (audioOnlyBackground) {
            audioOnlyBackground = false
            configureAudioOutput(_uiState.value.music, visible = false, musicPresentation = _uiState.value.isMusicPlayer)
        }
        _uiState.update {
            it.copy(visible = false, fullscreen = false, locked = false, mini = false)
        }
        engine.cancelPending(pausePlayback)
    }

    /** Queue navigation keeps the current surface. */
    private fun startPlayback(
        url: String,
        keepMini: Boolean,
        kind: MediaKind? = null,
        recordHistory: Boolean = true,
        selected: QueueItem? = queue.state.value.let { q ->
            q.items.firstOrNull { it.entryId == q.currentEntryId && it.videoId == VideoId.parse(url) }
        }.takeUnless { kind == MediaKind.SHORTS },
        startPositionMs: Long? = null,
        playWhenReady: Boolean = true,
        forceReload: Boolean = false,
        preserveMusicPlayer: Boolean = false,
    ) {
        if (dlnaTransfer?.isActive == true) onCastStop()
        autoplayRequestId.incrementAndGet()
        playbackRequestSeq++
        val token = playbackRequestSeq
        val id = VideoId.parse(url)
        val music = selected?.music
        val musicPresentation = music != null || preserveMusicPlayer
        val videoView = musicPresentation && preserveMusicPlayer && _uiState.value.musicVideoView
        currentMusicItem = selected?.takeIf { musicPresentation }
        activeQueueEntryId = selected?.entryId
        activeQueueOwner = queue.currentOwner().takeIf { selected != null }
        musicQueueOwner = queue.currentOwner().takeIf { musicPresentation }
        engine.setQueuePresentation(selected?.takeIf { musicPresentation }, musicPlayer = musicPresentation)
        configureAudioOutput(music, videoView = videoView, musicPresentation = musicPresentation)
        musicPlayback?.open(selected, forceReload = forceReload, keepPlainVideo = musicPresentation)
        if (selected?.music != null) reporting?.publish(ReportingVideo(
            selected.videoId, selected.title, selected.author.orEmpty(), selected.music.artists.firstOrNull()?.id.orEmpty(),
            selected.thumbnailUrl.orEmpty(), null, music = selected.music))
        val previousId = _uiState.value.videoId
        val previousKind = mediaKind
        if (kind != null) mediaKind = kind
        engine.setShortsMode(mediaKind == MediaKind.SHORTS)
        val switching = id != null && id != previousId
        if (recordHistory && switching && previousKind == MediaKind.WATCH && previousId != null) {
            if (sessionTrail.lastOrNull() != previousId) sessionTrail.addLast(previousId)
            if (sessionTrail.size > MAX_SESSION_TRAIL) sessionTrail.removeFirst()
        }
        // A speed-hold or scrub interrupted by surface mode swaps never sees its End/Commit; drop the stale gesture state.
        speedBeforeHold = null
        engine.setSpeedHold(false)
        scrubAnchorMs = null
        seekAccumMs = 0L
        _gestureState.value = null
        _uiState.update {
            it.copy(
                visible = true,
                mini = if (keepMini) it.mini else false,
                musicPresentation = musicPresentation,
                musicVideoView = videoView,
                fullscreen = if (musicPresentation && !videoView) false else it.fullscreen,
                musicRepeatAll = it.musicRepeatAll && (music != null || queue.hasProgram()),
                musicShuffle = it.musicShuffle && (music != null || queue.hasProgram()),
                error = null,
                notice = null,
                failureReport = null,
                failureDialogVisible = false,
                locked = false,
                url = url,
                music = music,
                artwork = selected?.thumbnailUrl,
                queueEntryId = selected?.entryId,
                title = selected?.title ?: if (switching) "" else it.title,
                author = selected?.author ?: if (switching) null else it.author,
                videoId = id ?: it.videoId,
                loading = if (switching) playWhenReady else it.loading,
                prepared = if (switching || forceReload) false else it.prepared,
                firstFrameRendered = if (switching) false else it.firstFrameRendered,
                hasRenderedVideoFrame = if (switching) false else it.hasRenderedVideoFrame,
                isPlaying = if (switching) false else it.isPlaying,
                userWantsPlay = if (switching || forceReload) playWhenReady else it.userWantsPlay,
                shortPausedByUser = if (switching) false else it.shortPausedByUser,
                ended = if (switching) false else it.ended,
                pageHeightDp = null,
                pageTopDp = null,
                pageLeftDp = 0,
                pageWidthDp = null,
                pageViewportWidthDp = null,
                sponsorCountdownSec = null,
                sponsorChip = false,
                sponsorChipHighlight = false,
                pipAvailable = pipEnabled(),
            )
        }
        if (startPositionMs == null && !forceReload) engine.play(url)
        else engine.playAt(url, startPositionMs ?: 0L, playWhenReady, forceReload)
        applyAutoFullscreen()
        // Queue advance mid-cast: the receiver must switch videos too, or the TV keeps the old stream under the new title. Skipped when the receiver already plays this exact video — re-handing off would reload it at 0.
        if (
            isCasting() &&
            id != null &&
            engine.currentCastSource()?.videoId != id
        ) {
            viewModelScope.launch {
                val ready = withTimeoutOrNull(PREPARED_WAIT_TIMEOUT_MS) {
                    engine.snapshot.first { loadSettledFor(it, id) }
                }
                if (token != playbackRequestSeq) return@launch
                if (ready == null) return@launch
                if (engine.snapshot.value.error != null || engine.snapshot.value.notice != null) return@launch
                val source = recastToActiveRoute(startPositionMs ?: 0L, engine.snapshot.value.userWantsPlay)
                if (token != playbackRequestSeq) return@launch
                if (source != null) {
                    engine.markReceiverSource(source)
                } else {
                    teardownCasting()
                    onHint(hintCastFailed)
                }
            }
        }
    }

    override fun onPlayPause() {
        autoplayRequestId.incrementAndGet()
        if (mediaKind == MediaKind.SHORTS) {
            val pausing = engine.snapshot.value.userWantsPlay && !engine.snapshot.value.ended
            _uiState.update { it.copy(shortPausedByUser = pausing) }
        }
        engine.playOrPause()
    }
    override fun onSeek(positionMs: Long) { autoplayRequestId.incrementAndGet(); engine.seekTo(positionMs) }

    override fun onDoubleTapSeek(offsetMs: Long) {
        haptics?.perform(HapticsController.Event.SELECTION)
        autoplayRequestId.incrementAndGet()
        val now = SystemClock.uptimeMillis()
        if (now - lastSeekTapAt > SEEK_ACCUM_WINDOW_MS || (seekAccumMs > 0) != (offsetMs > 0)) seekAccumMs = 0L
        lastSeekTapAt = now
        seekAccumMs += offsetMs
        engine.seekRelative(offsetMs)
        _gestureState.value = GestureUi.DoubleTapSeek(forward = offsetMs > 0, accumMs = seekAccumMs)
        _hintState.value = null
    }

    /** Preview only: the bubble tracks the finger; the seek lands on commit. */
    override fun onScrubPreview(offsetMs: Long) {
        val anchor = scrubAnchorMs
            ?: _positionState.longValue.also { scrubAnchorMs = it }
        val target = scrubTarget(anchor + offsetMs)
        _gestureState.value = GestureUi.Scrub(targetMs = target, deltaMs = target - anchor)
    }

    override fun onScrubCommit(offsetMs: Long) {
        // Clear the bubble first: an anchor lost to a mid-scrub video switch must not strand the overlay on the new video.
        _gestureState.value = null
        val anchor = scrubAnchorMs ?: return
        scrubAnchorMs = null
        autoplayRequestId.incrementAndGet()
        haptics?.perform(HapticsController.Event.SELECTION)
        engine.seekTo(scrubTarget(anchor + offsetMs))
    }

    override fun onTimeBarPreview(targetMs: Long?) {
        if (targetMs == null) {
            _gestureState.value = null
            _uiState.update { it.copy(scrubbing = false) }
            return
        }
        val target = scrubTarget(targetMs)
        val delta = target - _positionState.longValue
        _gestureState.value = GestureUi.Scrub(targetMs = target, deltaMs = delta)
        _uiState.update { it.copy(scrubbing = true) }
    }

    override fun onTimeBarCommit() {
        _gestureState.value = null
        _uiState.update { it.copy(scrubbing = false) }
    }

    private fun scrubTarget(targetMs: Long): Long {
        val duration = _uiState.value.durationMs
        // duration <= 0 means unknown (live or not yet prepared); do not clamp to an empty range.
        return if (duration > 0) targetMs.coerceIn(0L, duration) else targetMs.coerceAtLeast(0L)
    }

    override fun onSpeed(speed: Float) {
        haptics?.perform(HapticsController.Event.SELECTION)
        engine.setSpeed(speed)
        onHint(PlayerUi.speedLabel(speed))
    }

    override fun onSpeedHoldStart() {
        if (speedBeforeHold != null) return
        haptics?.perform(HapticsController.Event.HOLD)
        speedBeforeHold = _uiState.value.speed
        engine.setSpeedHold(true)
        engine.setSpeed(2f)
        _gestureState.value = GestureUi.SpeedHold
        _hintState.value = null
    }

    override fun onSpeedHoldEnd() {
        val previousSpeed = speedBeforeHold ?: return
        engine.setSpeedHold(false)
        engine.setSpeed(previousSpeed)
        speedBeforeHold = null
        _gestureState.value = null
    }

    override fun onLoopMode(mode: LoopMode) {
        engine.setLoopMode(mode)
    }

    override fun onLoopChapter(index: Int?) {
        haptics?.perform(HapticsController.Event.SELECTION)
        val current = _uiState.value
        val next = if (current.loopedChapterIndex == index) null else index
        _uiState.update { it.copy(loopedChapterIndex = next) }
        if (next != null) {
            val chapters = current.chapters
            chapters.getOrNull(next)?.let { chapter ->
                val startMs = chapter.startSeconds * 1000L
                val endMs = chapters.getOrNull(next + 1)?.startSeconds?.times(1000L)
                    ?.takeIf { end -> end > startMs } ?: current.durationMs
                val pos = _positionState.longValue
                if (pos < startMs || (endMs > startMs && pos >= endMs)) {
                    lastChapterLoopSeekAt = SystemClock.elapsedRealtime()
                    engine.seekTo(startMs)
                }
            }
        }
    }

    override fun onQuality(label: String?) {
        haptics?.perform(HapticsController.Event.SELECTION)
        try {
            engine.setQuality(label)
        } catch (_: QualityUnavailableException) {
            onHint(appContext?.getString(R.string.player_quality_unavailable) ?: "This quality is not supported on this device")
        }
    }

    fun onAudioQuality(bitrate: Int?) {
        haptics?.perform(HapticsController.Event.SELECTION)
        engine.setAudioQuality(bitrate)
    }

    fun onAudioQualityMenuOpened() = engine.onAudioQualityMenuOpened()

    /** No "off" row: tapping the active language turns captions off; other picks enable and switch. */
    override fun onSubtitle(trackKey: String?) {
        haptics?.perform(HapticsController.Event.SELECTION)
        if (trackKey == null) return
        val current = _uiState.value
        val off = current.subtitleEnabled && current.subtitleKey == trackKey
        val applied = engine.setSubtitle(if (off) null else trackKey)
        onHint(if (applied || off) null else hintSubtitleUnavailable)
    }

    override fun onAudioTrack(trackKey: String?) = engine.setAudioTrack(trackKey)

    override fun onAudioMenuOpened() = engine.onAudioMenuOpened()

    override fun onSubtitleStyle(style: SubtitleStyle) {
        val snapped = style.clamped()
        if (snapped == _uiState.value.subtitleStyle) return
        _uiState.update { it.copy(subtitleStyle = snapped) }
        cache.put(KEY_SUBTITLE_STYLE, snapped.encode(), PREF_TTL_MS)
    }

    fun startPlaylist(
        items: List<QueueItem>,
        shuffle: Boolean = false,
        startId: String? = null,
        startEntryId: String? = null,
        startSeconds: Long? = null,
    ) {
        val clean = items.mapNotNull { item ->
            VideoId.parse(item.videoId)?.let { item.copy(videoId = it, url = VideoId.watchUrl(it)) }
        }
        if (clean.any { it.music != null }) {
            playlistActive = false
            playlistItems = emptyList()
            val allowed = clean.filterNot { it.isBlocked() }
            if (allowed.isEmpty()) return
            val first = allowed.firstOrNull { it.entryId == startEntryId } ?: allowed.firstOrNull { it.videoId == startId }
                ?: (if (shuffle) allowed.random() else allowed.first())
            val queued = queue.startProgram(allowed, first.entryId) ?: return
            musicShufflePlayed.clear()
            _uiState.update { it.copy(musicShuffle = shuffle, musicRepeatAll = false) }
            musicPlayback?.begin(seedQueue = allowed.size == 1 && prefs.isEnabled(PreferenceKeys.MUSIC_AUTOPLAY))
            playQueueEntry(queued, startPositionMs = startSeconds?.let(::secondsToMs))
            return
        }
        queue.endProgram()
        musicPlayback?.reset()
        playlistItems = if (shuffle) clean.shuffled() else clean
        playlistActive = playlistItems.isNotEmpty()
        val allowed = playlistItems.filterNot { KeywordFilters.blocks(it.title, it.author) }
        (allowed.firstOrNull { it.videoId == startId } ?: allowed.firstOrNull())?.let { openVideo(it.videoId, startSeconds) }
    }

    private fun playlistNeighbor(direction: Int): QueueItem? {
        val allowed = playlistItems.filterNot { KeywordFilters.blocks(it.title, it.author) }
        val index = allowed.indexOfFirst { it.videoId == playbackQueueId() }
        return if (index < 0) null else allowed.getOrNull(index + direction)
    }

    private fun queueActive(): Boolean {
        val q = queue.state.value
        return !playlistActive && q.enabled && q.items.isNotEmpty()
    }

    private fun playbackQueueId(): String? =
        engine.snapshot.value.videoId ?: _uiState.value.videoId

    /** The saved queue cursor survives unrelated playback; its playing marker must not. */
    private fun activeQueueEntryId(videoId: String?): String? {
        if (mediaKind == MediaKind.SHORTS || videoId == null || activeQueueOwner != queue.currentOwner()) return null
        return queue.state.value.items.firstOrNull {
            it.entryId == activeQueueEntryId && it.videoId == videoId
        }?.entryId
    }

    private fun currentInQueue(): Boolean {
        val id = playbackQueueId() ?: return false
        if (_uiState.value.isMusicPlayer) {
            val current = currentMusicItem?.entryId ?: return false
            return musicQueueOwner == queue.currentOwner() &&
                queue.state.value.items.any { it.entryId == current && it.videoId == id }
        }
        return queue.state.value.items.any { it.videoId == id }
    }

    /** Single navigation decision for surface buttons, media notification, PiP and headset keys; queue/playlist stay in their own context. */
    private fun nextTarget(id: String?): QueueItem? {
        if (id == null) return null
        val state = _uiState.value
        if (state.isMusicPlayer || queue.hasProgram()) {
            val items = musicNavigationItems()
            val at = items.indexOfFirst { it.entryId == queue.state.value.currentEntryId && it.videoId == id }
            if (state.musicShuffle) {
                val candidates = items.filterIndexed { index, item -> index != at && item.entryId !in musicShufflePlayed }
                return candidates.randomOrNull()
                    ?: items.filterIndexed { index, _ -> index != at }.randomOrNull().takeIf { state.musicRepeatAll }
                    ?: items.getOrNull(at).takeIf { state.musicRepeatAll }
            }
            return items.getOrNull(at + 1) ?: items.firstOrNull().takeIf { state.musicRepeatAll }
        }
        return when {
            queueActive() && currentInQueue() -> when (state.loopMode) {
                LoopMode.QUEUE_RANDOM -> queue.random(id)
                else -> queue.nextStrict(id)
            }
            playlistActive && playlistItems.any { it.videoId == id } -> playlistNeighbor(1)
            else -> null
        }
    }

    private fun previousTarget(id: String?): QueueItem? {
        if (id == null) return null
        val state = _uiState.value
        if (state.isMusicPlayer || queue.hasProgram()) {
            val items = musicNavigationItems()
            val at = items.indexOfFirst { it.entryId == queue.state.value.currentEntryId && it.videoId == id }
            if (at < 0) return null
            return items.getOrNull(at - 1) ?: items.lastOrNull().takeIf { state.musicRepeatAll }
        }
        return when {
            queueActive() && currentInQueue() -> queue.previous(id)
            playlistActive && playlistItems.any { it.videoId == id } -> playlistNeighbor(-1)
            else -> null
        }
    }

    private fun relatedAvailable(id: String?): Boolean {
        if (id == null || nextVideo == null) return false
        if (_uiState.value.isMusicPlayer || queue.hasProgram()) return false
        if (queueActive() && currentInQueue()) return false
        if (playlistActive && playlistItems.any { it.videoId == id }) return false
        val resolved = relatedNext
        return resolved?.first != id || resolved.second != null
    }

    private fun currentPositionMs(): Long =
        engine.progress?.value?.positionMs ?: engine.snapshot.value.positionMs

    private fun restartAvailable(): Boolean =
        currentPositionMs() > PREVIOUS_RESTART_MS

    private fun musicNavigationItems(): List<QueueItem> {
        val queueState = queue.state.value
        if (!queueState.enabled || _uiState.value.isMusicPlayer && musicQueueOwner != queueState.owner) return emptyList()
        val allowRecommendations = musicPlayback?.allowsRecommendations() == true
        return queueState.items.filter { !it.recommended || allowRecommendations || it.entryId == queueState.currentEntryId }
    }

    private fun extendMusicQueue(id: String, automatic: Boolean) {
        if (!currentInQueue()) return
        val playback = playbackRequestSeq
        val request = autoplayRequestId.get()
        musicPlayback?.extend {
            if (playback != playbackRequestSeq || playbackQueueId() != id || !currentInQueue()) return@extend
            val snapshot = engine.snapshot.value
            if (automatic && (request != autoplayRequestId.get() || !snapshot.ended || !snapshot.userWantsPlay)) {
                return@extend
            }
            nextTarget(id)?.let(::playNextQueueEntry)
        }
    }

    private fun queueNavAvailability(): QueueNav {
        val id = playbackQueueId()
        if (mediaKind == MediaKind.SHORTS || id == null) return QueueNav(false, false)
        val next = nextTarget(id) != null || relatedAvailable(id) ||
            (_uiState.value.isMusicPlayer && currentInQueue() && musicPlayback?.canExtend() == true)
        val previous = restartAvailable() || previousTarget(id) != null ||
            (!_uiState.value.isMusicPlayer && sessionTrail.isNotEmpty())
        return QueueNav(next, previous)
    }

    internal data class QueueNav(val next: Boolean, val previous: Boolean)

    fun skipToNext() {
        val id = playbackQueueId()
        if (mediaKind == MediaKind.SHORTS || id == null) return
        nextTarget(id)?.let { playNextQueueEntry(it); return }
        if (_uiState.value.isMusicPlayer) {
            extendMusicQueue(id, automatic = false)
            return
        }
        if (relatedAvailable(id)) startRelatedNext(id)
    }

    fun skipToPrevious() {
        autoplayRequestId.incrementAndGet()
        if (currentPositionMs() > PREVIOUS_RESTART_MS) {
            engine.seekTo(0)
            return
        }
        val id = playbackQueueId()
        if (mediaKind == MediaKind.SHORTS || id == null) return
        previousTarget(id)?.let { playQueueEntry(it); return }
        // Plain watch without queue/playlist: walk back this session's trail.
        if (!_uiState.value.isMusicPlayer && !queue.hasProgram()) {
            sessionTrail.removeLastOrNull()?.let { startPlayback(VideoId.watchUrl(it), keepMini = true, recordHistory = false) }
        }
    }

    internal fun skipToPreviousMusicEntry() {
        if (!_uiState.value.isMusicPlayer) return
        autoplayRequestId.incrementAndGet()
        previousTarget(playbackQueueId())?.let(::playQueueEntry)
    }

    internal fun hasPreviousMusicEntry(): Boolean =
        _uiState.value.isMusicPlayer && previousTarget(playbackQueueId()) != null

    /** Resolve once at gesture start, so shuffle previews the item that will actually play. */
    internal fun previewMusicNeighbor(forward: Boolean): QueueItem? =
        if (!_uiState.value.isMusicPlayer) null
        else if (forward) nextTarget(playbackQueueId()) else previousTarget(playbackQueueId())

    internal fun playMusicNeighbor(entryId: String, forward: Boolean) {
        if (!_uiState.value.isMusicPlayer) return
        val target = musicNavigationItems().firstOrNull { it.entryId == entryId } ?: return
        if (forward) playNextQueueEntry(target) else {
            autoplayRequestId.incrementAndGet()
            playQueueEntry(target)
        }
    }

    /** Manual next resolves the related target even when autoplay is off; a miss keeps playback untouched and refreshes the button. */
    private fun startRelatedNext(id: String, requireEnded: Boolean = false, honorAutoplay: Boolean = false) {
        val provider = nextVideo ?: return
        if (honorAutoplay &&
            (!prefs.isEnabled(PreferenceKeys.ENABLE_AUTOPLAY) || _uiState.value.loopMode != LoopMode.QUEUE_NEXT)
        ) return
        val resolved = relatedNext
        if (resolved?.first == id) {
            if (requireEnded && (!engine.snapshot.value.ended || !_uiState.value.visible)) return
            val next = resolved.second
            if (next != null && next != id) startPlayback(VideoId.watchUrl(next), keepMini = true)
            return
        }
        val token = playbackRequestSeq
        val request = autoplayRequestId.incrementAndGet()
        // The prefetch belongs to the identity it was requested under; an identity switch discards it.
        val owner = queue.currentOwner()
        viewModelScope.launch {
            val next = try { provider(id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            if (request != autoplayRequestId.get() || token != playbackRequestSeq) return@launch
            if (queue.currentOwner() != owner) return@launch
            if (honorAutoplay && (!prefs.isEnabled(PreferenceKeys.ENABLE_AUTOPLAY) ||
                _uiState.value.loopMode != LoopMode.QUEUE_NEXT || mediaKind != MediaKind.WATCH)) return@launch
            if (relatedNext?.first != id) relatedNext = id to next
            if (requireEnded && (!engine.snapshot.value.ended || !_uiState.value.visible)) return@launch
            if (next != null && next != id) startPlayback(VideoId.watchUrl(next), keepMini = true)
            else refreshNavAvailability()
        }
    }

    private fun refreshNavAvailability() {
        val nav = queueNavAvailability()
        pushNavIfChanged(nav.next, nav.previous)
        _uiState.update { it.copy(hasNext = nav.next, hasPrevious = nav.previous) }
    }

    /** Resolves the related next once per video so the Next button is honest. */
    private fun maybePrefetchRelated(s: PlaybackSnapshot) {
        val id = s.videoId ?: return
        if (mediaKind != MediaKind.WATCH || !s.prepared) return
        if (_uiState.value.isMusicPlayer || queue.hasProgram() || queueActive() || playlistActive || nextVideo == null) return
        if (relatedNext?.first == id || relatedJob?.isActive == true) return
        val provider = nextVideo!!
        val token = playbackRequestSeq
        val owner = queue.currentOwner()
        relatedJob = viewModelScope.launch {
            val next = try { provider(id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            if (token != playbackRequestSeq) return@launch
            if (queue.currentOwner() != owner) return@launch
            if (relatedNext?.first != id) relatedNext = id to next
            refreshNavAvailability()
        }
    }

    override fun onNext() = skipToNext()

    override fun onPrevious() = skipToPrevious()

    private fun playQueueEntry(item: QueueItem, startPositionMs: Long? = null, keepMini: Boolean = true, forceMusicPlayer: Boolean = false, preserveMusicPlayer: Boolean = true) {
        if (playlistActive && item in playlistItems) {
            startPlayback(item.url, keepMini, kind = MediaKind.WATCH, selected = null, startPositionMs = startPositionMs)
            return
        }
        val state = _uiState.value
        val duplicate = state.videoId == item.videoId &&
            (currentMusicItem?.entryId ?: queue.state.value.currentEntryId) != item.entryId
        val selected = queue.select(item.entryId) ?: return
        musicShufflePlayed += selected.entryId
        val content = PlaybackContentKind.from(selected.music?.kind)
        val restartMusic = selected.music != null && content.positionPreference?.let(prefs::isEnabled) != true
        val explicitPosition = startPositionMs ?: 0L.takeIf { duplicate || restartMusic }
        val keepMusicPlayer = forceMusicPlayer || preserveMusicPlayer && state.isMusicPlayer && musicQueueOwner == queue.currentOwner()
        val targetMusicPlayer = selected.music != null || keepMusicPlayer
        val targetVideoView = keepMusicPlayer && state.musicVideoView
        val presentationChanged = state.videoId == selected.videoId &&
            isMusicAudio(state.music, state.musicVideoView, state.isMusicPlayer) !=
                isMusicAudio(selected.music, targetVideoView, targetMusicPlayer)
        startPlayback(
            selected.url,
            keepMini = keepMini,
            kind = MediaKind.WATCH,
            selected = selected,
            startPositionMs = explicitPosition ?: 0L.takeIf { presentationChanged },
            forceReload = presentationChanged,
            preserveMusicPlayer = keepMusicPlayer,
        )
    }

    private fun playNextQueueEntry(item: QueueItem) {
        val state = _uiState.value
        val current = queue.state.value.currentEntryId
        if (state.musicShuffle && item.entryId in musicShufflePlayed && state.musicRepeatAll) {
            musicShufflePlayed.clear()
            current?.let(musicShufflePlayed::add)
        }
        playQueueEntry(item, startPositionMs = 0L.takeIf {
            item.entryId == current && (state.isMusicPlayer || queue.hasProgram())
        })
    }

    override fun onQueueEntry(entryId: String) = onQueueEntry(entryId, preserveMusicPlayer = true)

    fun onQueueEntry(entryId: String, preserveMusicPlayer: Boolean) {
        playlistActive = false
        playlistItems = emptyList()
        queue.state.value.items.firstOrNull { it.entryId == entryId }?.let {
            playQueueEntry(it, preserveMusicPlayer = preserveMusicPlayer)
        }
    }

    fun toggleMusicShuffle() {
        musicShufflePlayed.clear()
        queue.state.value.currentEntryId?.let(musicShufflePlayed::add)
        _uiState.update { it.copy(musicShuffle = !it.musicShuffle) }
        refreshNavAvailability()
    }

    fun cycleMusicRepeat() {
        val state = _uiState.value
        when {
            state.loopMode == LoopMode.LOOP_ONE -> { _uiState.update { it.copy(musicRepeatAll = false) }; onLoopMode(LoopMode.QUEUE_NEXT) }
            state.musicRepeatAll -> { _uiState.update { it.copy(musicRepeatAll = false) }; onLoopMode(LoopMode.LOOP_ONE) }
            else -> { _uiState.update { it.copy(musicRepeatAll = true) }; onLoopMode(LoopMode.QUEUE_NEXT) }
        }
    }

    fun switchMusic(entry: MusicEntry) {
        val permitted = musicPlayback?.state?.value?.alternatives?.any { it.available && it.videoId == entry.videoId } == true
        if (!permitted) return
        val current = currentMusicItem ?: return
        val replacement = entry.queueItem(current.entryId)?.copy(origin = current.origin) ?: return
        val item = if (queue.state.value.currentEntryId == current.entryId) {
            queue.replaceCurrent(replacement)?.also { queue.select(it.entryId) } ?: replacement
        } else replacement
        val playback = engine.snapshot.value
        startPlayback(
            VideoId.watchUrl(item.videoId),
            keepMini = false,
            selected = item,
            startPositionMs = playback.positionMs,
            playWhenReady = playback.userWantsPlay,
            forceReload = true,
            preserveMusicPlayer = _uiState.value.isMusicPlayer,
            recordHistory = false,
        )
    }

    fun startMusicRadio(item: QueueItem) {
        playlistActive = false
        playlistItems = emptyList()
        val seed = item.copy(entryId = UUID.randomUUID().toString())
        val selected = queue.startProgram(listOf(seed), seed.entryId) ?: return
        musicShufflePlayed.clear()
        _uiState.update { it.copy(musicShuffle = false, musicRepeatAll = false) }
        musicPlayback?.begin(true, radio = true)
        playQueueEntry(selected)
    }

    override fun onQueueItem(url: String) {
        playlistActive = false
        playlistItems = emptyList()
        startPlayback(url, keepMini = true)
    }

    override fun onToggleControls() =
        _uiState.update { it.copy(controlsVisible = !it.controlsVisible) }

    override fun onHideControls() =
        _uiState.update { it.copy(controlsVisible = false) }

    override fun onToggleMute() {
        val next = !_uiState.value.isMuted
        engine.setMuted(next)
        _uiState.update { it.copy(isMuted = next) }
    }

    override fun onToggleAutoplay() {
        val next = !_uiState.value.isAutoplayEnabled
        prefs.setEnabled(PreferenceKeys.ENABLE_AUTOPLAY, next)
        _uiState.update { it.copy(isAutoplayEnabled = next) }
    }

    override fun onHint(text: String?) {
        _hintState.value = text
    }

    override fun onFullscreenToggle() {
        val next = !_uiState.value.fullscreen
        fullscreenState.onManualChange(next)
        setFullscreen(next)
    }

    override fun onFullscreenSwipeExit() = setFullscreenManual(false)

    override fun onFullscreenSwipeRestore() {
        if (!_uiState.value.fullscreen) return
        fullscreenState.onManualChange(false)
        setFullscreen(false, restoreEntryOrientation = true)
    }

    /** Content pulls enter and fullscreen swipes exit in the current orientation. */
    fun setFullscreenManual(fullscreen: Boolean) {
        if (_uiState.value.fullscreen == fullscreen) return
        fullscreenState.onManualChange(fullscreen)
        setFullscreen(fullscreen, keepOrientation = true)
    }

    /** Physical device tilt: landscape + system auto-rotate enters; only an auto-entered session leaves on portrait. */
    fun onPhysicalOrientation(degrees: Int, systemAutoRotate: Boolean, inPip: Boolean) {
        if (fullscreenState.updateOrientation(degrees, systemAutoRotate, inPip)) applyAutoFullscreen()
    }

    /** Apply enter/exit using the last sensor band: watch can become visible while already landscape and the listener would otherwise skip a same-band event. */
    private fun applyAutoFullscreen() {
        val s = _uiState.value
        fullscreenState.evaluate(
            FullscreenState.Window(
                visible = s.visible,
                fullscreen = s.fullscreen,
                mini = s.mini,
                casting = s.casting,
                locked = s.locked,
            ),
        )?.let { setFullscreen(it) }
    }

    override fun onLockToggle() = setLocked(!_uiState.value.locked)

    override fun onResize(mode: ResizeMode) {
        _uiState.update { it.copy(resizeMode = mode) }
        if (prefs.isEnabled(PreferenceKeys.REMEMBER_RESIZE_MODE)) {
            cache.put(KEY_RESIZE, mode.name, PREF_TTL_MS)
        }
    }

    override fun onRetry() = engine.retry()
    override fun onErrorDetails() {
        _uiState.update { it.copy(failureDialogVisible = it.failureReport != null) }
    }
    fun dismissPlaybackFailure() {
        _uiState.update { it.copy(failureDialogVisible = false) }
    }

    override fun onQueueEnabled(enabled: Boolean) {
        playlistActive = false
        playlistItems = emptyList()
        queue.setEnabled(enabled)
    }
    override fun onQueueClear() {
        musicPlayback?.cancelQueueRequests()
        queue.clear()
    }

    override fun onQueueClearRecommendations() {
        musicPlayback?.cancelQueueRequests()
        queue.clearRecommendations()
    }

    override fun onQueueRemove(videoId: String) {
        if (queue.state.value.currentEntryId == videoId) musicPlayback?.cancelQueueRequests()
        queue.remove(videoId)
    }
    /** [owner] is the queue owner captured when the drag started; null applies to the active one. */
    override fun onQueueMove(fromIndex: Int, toIndex: Int, owner: QueueOwner?) = queue.move(fromIndex, toIndex, owner)

    /** An explicit queue edit adopts the visible Watch session without restarting its media. */
    private fun bindWatchQueueForEdit() {
        val state = _uiState.value
        if (mediaKind != MediaKind.WATCH || state.isMusicPlayer || queue.hasProgram() ||
            !state.visible && !state.isPlaying) return
        val id = state.videoId ?: return
        val source = playlistItems.takeIf { playlistActive && it.any { item -> item.videoId == id } }
        val current = queue.state.value
        val queued = current.items.firstOrNull { it.videoId == id && it.entryId == activeQueueEntryId }
            ?: current.items.firstOrNull { it.videoId == id && it.entryId == current.currentEntryId }
            ?: current.items.firstOrNull { it.videoId == id }
        val selected = when {
            source != null -> queue.startProgram(source, source.first { it.videoId == id }.entryId)
            queued != null -> queue.select(queued.entryId)
            else -> {
                val item = QueueItem(id, VideoId.watchUrl(id), state.title.ifBlank { id },
                    author = state.author, thumbnailUrl = state.artwork)
                queue.startProgram(listOf(item), item.entryId)
            }
        } ?: return
        activeQueueEntryId = selected.entryId
        activeQueueOwner = queue.currentOwner()
        _uiState.update { it.copy(queueEntryId = selected.entryId, musicShuffle = false, musicRepeatAll = false) }
        refreshNavAvailability()
    }

    override fun onQueueAdd(item: QueueItem) {
        bindWatchQueueForEdit()
        playlistActive = false
        playlistItems = emptyList()
        if (!queue.state.value.enabled) queue.setEnabled(true)
        val generated = queue.state.value.items.firstOrNull {
            it.origin != QueueOrigin.MANUAL && it.videoId == item.videoId && it.music?.kind == item.music?.kind
        }
        queue.add(generated?.copy(origin = QueueOrigin.MANUAL) ?: item)
    }

    override fun onQueueAddNext(item: QueueItem) {
        bindWatchQueueForEdit()
        playlistActive = false
        playlistItems = emptyList()
        if (!queue.state.value.enabled) queue.setEnabled(true)
        val queued = queue.state.value.items.firstOrNull {
            it.videoId == item.videoId && it.music?.kind == item.music?.kind
        }
        queue.addNext(queued?.copy(origin = QueueOrigin.MANUAL) ?: item)
    }

    fun onQueueAddAll(items: List<QueueItem>): Int {
        if (items.isEmpty()) return 0
        bindWatchQueueForEdit()
        playlistActive = false
        playlistItems = emptyList()
        if (!queue.state.value.enabled) queue.setEnabled(true)
        val existing = queue.state.value.items
        val resolved = buildList {
            val seen = HashSet<Pair<String, MusicKind?>>()
            for (item in items) {
                val key = item.videoId to item.music?.kind
                if (!seen.add(key)) continue
                val alreadyManual = existing.any {
                    it.origin == QueueOrigin.MANUAL && it.videoId == item.videoId && it.music?.kind == item.music?.kind
                }
                if (alreadyManual) continue
                val generated = existing.firstOrNull {
                    it.origin != QueueOrigin.MANUAL && it.videoId == item.videoId && it.music?.kind == item.music?.kind
                }
                add(generated?.copy(origin = QueueOrigin.MANUAL) ?: item.copy(origin = QueueOrigin.MANUAL))
            }
        }
        if (resolved.isNotEmpty()) queue.addAll(resolved)
        return resolved.size
    }

    fun queueContains(videoId: String): Boolean =
        queue.state.value.items.any { it.videoId == videoId && it.origin == QueueOrigin.MANUAL }

    override fun onCastStop() {
        castReloadJob?.cancel()
        castReloadJob = null
        if (dlnaActive() || dlnaTransfer?.isActive == true) {
            userCastStop = true
            dlnaTransfer?.cancel()
            dlnaTransfer = null
            detachCastAndResumeLocal(dlna?.stopCasting() ?: 0L, resume = true)
            dlna?.endSession()
            cast.stopLink()
            return
        }
        // Guard against a stop tap after the session already ended: the detached castPlayer keeps its last position, and seeking the local player there would jump the video backward unprompted. chromecastSession==false means teardown already ran.
        if (!cast.state.value.chromecastSession) return
        userCastStop = true
        detachCastAndResumeLocal(cast.stopCasting(), resume = true)
        cast.endSession()
    }

    override fun onCastDevice(id: String) {
        onCastFailureDismiss()
        if (id.startsWith(DlnaController.ID_PREFIX)) {
            startDlnaCast(id)
            return
        }
        if (dlnaActive() || dlnaTransfer?.isActive == true) onCastStop()
        // Only select the route; onSessionStarted performs the single load once the CastSession exists (startCasting before it is a silent no-op and races the session-started path).
        cast.selectDevice(id)
    }

    override fun onCastFailureDismiss() {
        dlna?.clearFailure()
        cast.clearFailure()
        _uiState.update { it.copy(castFailure = null) }
    }

    override fun onCastDiscovery(enabled: Boolean) {
        if (enabled) initializeCast()
        cast.setDiscoveryEnabled(enabled)
        dlna?.setDiscoveryEnabled(enabled)
    }

    override fun onShareCastLink(onReady: () -> Unit) {
        // A DLNA session owns the proxy for its own stream; reconfiguring it for the link page would retarget the renderer's byte requests.
        if (dlnaActive()) return
        val token = playbackRequestSeq
        viewModelScope.launch {
            var stage = "media"
            try {
                val source = engine.prepareCastSource()
                if (token != playbackRequestSeq || dlnaActive() || dlnaTransfer?.isActive == true) return@launch
                checkNotNull(source) { "No compatible media is available for local sharing" }
                stage = "proxy"
                checkNotNull(cast.ensureProxy(source)) { "Could not publish media on the local network" }
                onReady()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (token != playbackRequestSeq) return@launch
                val report = CastFailureReport.create(
                    "LOCAL_LINK", null, _uiState.value.videoId, stage, error)
                _uiState.update { it.copy(castFailure = report) }
            }
        }
    }

    override fun onCloseCastLink() {
        if (isCasting()) return
        cast.stopLink()
    }

    override fun onSponsorSkipCancel() {
        engine.cancelSponsorSkip()
    }

    override fun onSponsorSkipNow() {
        engine.skipSponsorNow()
    }

    override fun onSponsorChipSkip() {
        engine.skipSponsorChipSegment()
    }

    fun onEdgeSlider(volume: Boolean, percent: Int) {
        _gestureState.value = GestureUi.EdgeSlider(volume, percent)
    }

    override fun onGestureEnd() {
        scrubAnchorMs = null
        _gestureState.value = null
    }

    override fun onMiniClose() {
        val casting = _uiState.value.casting
        if (casting) engine.pauseLocal()
        stopAndHide(pausePlayback = !casting)
        if (!casting) queue.endProgram()
    }

    override fun onMiniRestore() {
        val state = _uiState.value
        val id = state.videoId ?: return
        appContext?.let { context ->
            val identity = MediaSession.changes.value.generation
            val request = playbackRequestSeq
            val music = state.music
            if (state.isMusicPlayer && !state.musicVideoView) {
                val artwork = musicPlayback?.state?.value?.item?.takeIf { it.videoId == id }
                    ?.thumbnailUrl?.takeIf { it.isNotBlank() } ?: state.artwork.orEmpty()
                WatchTransition.restoreMusic(context, id, WatchTransition.musicCover(id, artwork)) {
                    playbackRequestSeq == request && MediaSession.changes.value.generation == identity &&
                        _uiState.value.let { it.visible && it.videoId == id && it.isMusicPlayer && !it.musicVideoView }
                }
                return
            }
            fun isCurrentRestore(): Boolean {
                val cur = _uiState.value
                return cur.visible && cur.mini && cur.videoId == id && playbackRequestSeq == request &&
                    MediaSession.changes.value.generation == identity
            }
            val restoreCurrent = {
                if (isCurrentRestore()) {
                    val cur = _uiState.value
                    if (cur.isMusicPlayer) WatchTransition.restoreMusic(context, id)
                    else WatchTransition.restore(context, id)
                }
            }
            // The browse surface can replace the outgoing surface while a quick tap is being captured; that cancels this copy but must not swallow the tap.
            prepareWindowHandoff(onCancelled = {
                if (isCurrentRestore()) prepareWindowHandoff(onCancelled = restoreCurrent, onReady = restoreCurrent)
            }, onReady = restoreCurrent)
        }
    }

    // Outgoing hosts capture their own last picture even when the destination has claimed output.
    fun prepareWindowHandoff(source: SurfaceView? = attachedSurface?.get(),
        onCancelled: (() -> Unit)? = null, onReady: () -> Unit) {
        val id = _uiState.value.videoId
        val claim = source?.let(::surfaceClaim)
        val identity = MediaSession.changes.value.generation
        val request = playbackRequestSeq
        fun frameCurrent(): Boolean = playbackRequestSeq == request &&
            MediaSession.changes.value.generation == identity && _uiState.value.videoId == id
        WatchTransition.captureVideo(id, source,
            isCurrent = { frameCurrent() && source?.let(::surfaceClaim) == claim },
            frameCurrent = ::frameCurrent) { result ->
            if (result == VideoCaptureResult.Cancelled || result == VideoCaptureResult.ScopeChanged)
                (onCancelled ?: onReady)()
            else onReady()
        }
    }

    internal fun beginWindowHandoff(source: SurfaceView?): VideoHandoffTicket<WatchTransition.VideoFrame> {
        val id = _uiState.value.videoId
        val identity = MediaSession.changes.value.generation
        val request = playbackRequestSeq
        fun frameCurrent(): Boolean = playbackRequestSeq == request &&
            MediaSession.changes.value.generation == identity && _uiState.value.videoId == id
        return WatchTransition.beginVideoHandoff(id, source,
            isCurrent = { frameCurrent() && _uiState.value.visible && !_uiState.value.mini &&
                attachedSurface?.get() === source },
            frameCurrent = ::frameCurrent,
            currentClaim = { source?.let(::surfaceClaim) })
    }

    fun hasRenderedFrame(surface: SurfaceView): Boolean =
        attachedSurface?.get() === surface && surface.holder.surface.isValid &&
            engine.snapshot.value.let { it.firstFrameRendered && it.videoId == _uiState.value.videoId }

    internal fun surfaceClaim(surface: SurfaceView): Long? =
        engine.videoOutputGeneration.takeIf { attachedSurface?.get() === surface }

    internal fun renderedSurfaceClaim(surface: SurfaceView): Long? =
        surfaceClaim(surface).takeIf { hasRenderedFrame(surface) }

    fun currentCastLink(): String? = cast.state.value.linkUrl

    private fun teardownCast() {
        cast.stopCasting()
        cast.endSession()
        onHint(hintCastFailed)
    }

    private fun dlnaActive(): Boolean = dlna?.state?.value?.session == true

    private fun isCasting(): Boolean = cast.state.value.chromecastSession || dlnaActive()

    /** Ends whichever route is active after a receiver error; the engine has already detached (and resumed local unless a recast was in flight). */
    private fun teardownCasting() {
        castReloadJob?.cancel()
        castReloadJob = null
        if (dlnaActive()) {
            dlna?.stopCasting()
            dlna?.endSession()
            cast.stopLink()
            onHint(hintCastFailed)
        } else {
            teardownCast()
        }
    }

    /** Loads the current video on whichever route is active; DLNA needs the muxed pick and a range-served proxy URL, chromecast keeps adaptive DASH. Null = load failed, caller tears down. */
    private data class DlnaMedia(val source: CastSource, val url: String?, val mimeType: String)

    private suspend fun prepareDlnaMedia(controller: DlnaController): DlnaMedia? {
        val request = playbackRequestSeq
        val selected = controller.selectedRendererId
        fun current(id: String) = request == playbackRequestSeq && selected == controller.selectedRendererId && id == _uiState.value.videoId
        val capabilities = controller.mediaCapabilities()
        val dash = capabilities.dash
        if (dash) engine.currentCastSource()?.takeIf { it.video?.hasDashRanges == true && it.audio?.hasDashRanges == true }?.let { source ->
            if (!current(source.videoId)) return null
            cast.dlnaDashUrl(source, controller.selectedHost())?.let { return DlnaMedia(source, it, "application/dash+xml") }
        }
        if (capabilities.hls) engine.currentHlsCastSource()?.let { source ->
            val published = cast.dlnaHlsUrl(source, controller.selectedHost()) { current(source.source.videoId) }
            if (published != null && current(published.first.videoId)) return DlnaMedia(published.first, published.second,
                "application/vnd.apple.mpegurl")
        }
        if (dash) engine.prepareCastSource()?.takeIf { it.video?.hasDashRanges == true && it.audio?.hasDashRanges == true }?.let { source ->
            if (!current(source.videoId)) return null
            cast.dlnaDashUrl(source, controller.selectedHost())?.let { return DlnaMedia(source, it, "application/dash+xml") }
        }
        val source = engine.prepareMuxedCastSource() ?: return null
        if (!current(source.videoId)) return null
        return DlnaMedia(source, cast.dlnaStreamUrl(source, controller.selectedHost()),
            source.video?.mimeType?.takeIf(String::isNotBlank) ?: "video/mp4")
    }

    private suspend fun recastToActiveRoute(positionMs: Long, playWhenReady: Boolean): CastSource? {
        val token = playbackRequestSeq
        if (dlnaActive()) {
            val dlna = dlna ?: return null
            val media = prepareDlnaMedia(dlna) ?: return null
            if (token != playbackRequestSeq || !dlnaActive()) return null
            val streamUrl = media.url ?: return null
            return media.source.takeIf {
                dlna.startCasting(it, positionMs, streamUrl, playWhenReady, media.mimeType) && token == playbackRequestSeq
            }
        }
        if (!cast.state.value.chromecastSession) return null
        val source = engine.prepareCastSource() ?: return null
        return source.takeIf { cast.startCasting(source, positionMs, playWhenReady) }
    }

    /** DLNA route selection: no session handshake, so the load happens immediately. One active route — chromecast and any live link proxy yield before the muxed URL is published. */
    private fun startDlnaCast(deviceId: String) {
        val dlna = dlna ?: return
        if (dlna.state.value.session || dlnaTransfer?.isActive == true) onCastStop()
        dlna.selectDevice(deviceId)
        val token = playbackRequestSeq
        val resumeOnFailure = engine.snapshot.value.userWantsPlay
        dlnaTransfer = viewModelScope.launch {
            var stage = "media"
            try {
                if (cast.state.value.chromecastSession) {
                    userCastStop = true
                    detachCastAndResumeLocal(cast.stopCasting(), resume = false)
                    cast.endSession()
                }
                cast.stopLink()
                val media = prepareDlnaMedia(dlna)
                if (token != playbackRequestSeq) return@launch
                if (media == null) {
                    showCastFailure(deviceId, "media", IllegalStateException("No compatible combined audio and video stream is available"))
                    dlna.endSession()
                    onHint(hintCastFailed)
                    return@launch
                }
                val source = media.source
                stage = "proxy"
                val streamUrl = media.url
                if (streamUrl == null) {
                    showCastFailure(deviceId, "proxy", IllegalStateException("Could not publish media on the local network"))
                    dlna.endSession()
                    onHint(hintCastFailed)
                    return@launch
                }
                engine.pause()
                stage = "start"
                if (dlna.startCasting(source, _positionState.longValue, streamUrl, true, media.mimeType)) {
                    if (token != playbackRequestSeq) {
                        dlna.stopCasting()
                        dlna.endSession()
                        cast.stopLink()
                        return@launch
                    }
                    // Re-arm the remote-stop echo for the new DLNA session: a stale userCastStop would suppress TV-side teardown.
                    userCastStop = false
                    engine.attachCastPlayer(dlna.remotePlayer())
                    engine.markReceiverSource(source)
                } else {
                    val report = dlna.state.value.failure
                    if (report != null) _uiState.update { it.copy(castFailure = report) }
                    else showCastFailure(deviceId, "start", IllegalStateException("The selected renderer is no longer available"))
                    dlna.stopCasting()
                    dlna.endSession()
                    cast.stopLink()
                    onHint(hintCastFailed)
                    if (resumeOnFailure) engine.play()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (token != playbackRequestSeq) return@launch
                showCastFailure(deviceId, stage, error)
                dlna.stopCasting()
                dlna.endSession()
                cast.stopLink()
                if (resumeOnFailure) engine.play()
            }
        }
    }

    private fun showCastFailure(deviceId: String, stage: String, error: Throwable) {
        val device = _uiState.value.castDevices.firstOrNull { it.id == deviceId }
        val report = CastFailureReport.create("DLNA", device, _uiState.value.videoId, stage, error)
        _uiState.update { it.copy(castFailure = report) }
    }

    private fun detachCastAndResumeLocal(positionMs: Long, resume: Boolean) {
        val keepLocal = engine.attachCastPlayer(null)
        if (!keepLocal && resume) {
            if (positionMs > 0L) engine.seekTo(positionMs)
            engine.play()
        }
    }

    fun refreshPipAvailability() {
        _uiState.update { it.copy(pipAvailable = pipEnabled()) }
    }

    private fun pipEnabled(): Boolean = appContext?.let(PipSupport::isSupported) == true &&
        prefs.isEnabled(PreferenceKeys.ENABLE_PIP)

    fun refreshCastState() {
        cast.publishRoutes()
        cast.refreshLinkBanner()
    }

    /** Session established: push the current video onto the receiver. Control delegation attaches only on a successful load — a failed load resumes local instead of delegating to a dead receiver. */
    private fun onCastSessionStarted() {
        // A fresh session re-arms the session-end echo so a later TV-side disconnect hands playback back.
        userCastStop = false
        val token = playbackRequestSeq
        viewModelScope.launch {
            // One active route: a DLNA session yields the proxy to the receiver.
            if (dlnaActive()) {
                dlna?.stopCasting()
                dlna?.endSession()
            }
            val source = engine.prepareCastSource()
            if (token != playbackRequestSeq || !cast.state.value.chromecastSession) return@launch
            if (source == null) { teardownCast(); return@launch }
            engine.pause()
            if (cast.startCasting(source, _positionState.longValue)) {
                engine.attachCastPlayer(cast.remotePlayer())
                engine.markReceiverSource(source)
            } else {
                teardownCast()
                engine.play()
            }
        }
    }

    /** Quality/audio change while casting: publish a new proxy generation and reload the active receiver at the current position — adaptive for chromecast, best muxed for DLNA. */
    private fun recastPublishedSource() {
        castReloadJob?.cancel()
        castReloadJob = null
        if (dlnaActive()) {
            val dlna = dlna ?: return
            val token = playbackRequestSeq
            val remote = dlna.remotePlayer() ?: return
            val position = remote.currentPosition
            val autoplay = remote.playWhenReady
            castReloadJob = viewModelScope.launch {
                val media = prepareDlnaMedia(dlna) ?: return@launch
                if (token != playbackRequestSeq) return@launch
                val source = media.source
                val streamUrl = media.url ?: return@launch
                if (dlna.startCasting(source, position, streamUrl, autoplay, media.mimeType)) {
                    if (token == playbackRequestSeq) engine.markReceiverSource(source)
                } else if (token == playbackRequestSeq) {
                    teardownCasting()
                }
            }
            return
        }
        if (!cast.state.value.chromecastSession) return
        val remote = cast.remotePlayer() ?: return
        val source = engine.currentCastSource() ?: return
        if (cast.startCasting(source, remote.currentPosition, remote.playWhenReady)) {
            engine.markReceiverSource(source)
        } else {
            teardownCast()
        }
    }

    private fun onPlaybackEnded() {
        // The Shorts host advances its own feed and pager, never the watch queue.
        if (mediaKind == MediaKind.SHORTS) return
        if (!engine.snapshot.value.userWantsPlay) return
        if (!engine.snapshot.value.ended || handledEndSeq == playbackRequestSeq) return
        handledEndSeq = playbackRequestSeq
        if (sleepTimerEndOfTrackActive) {
            sleepTimerEndOfTrackActive = false
            _uiState.update { it.copy(sleepTimerRemainingMs = null, sleepTimerEndOfTrack = false) }
            engine.pause()
            onHint(hintSleepTimerStopped)
            return
        }
        // Queue and playlist playback take priority over page autoplay; both navigate strictly inside their own context.
        val current = playbackQueueId()
        if (_uiState.value.isMusicPlayer || queue.hasProgram()) {
            if (_uiState.value.loopMode !in setOf(LoopMode.QUEUE_NEXT, LoopMode.QUEUE_RANDOM)) return
            nextTarget(current)?.let { playNextQueueEntry(it); return }
            if (current != null && _uiState.value.isMusicPlayer) extendMusicQueue(current, automatic = true)
            return
        }
        val queueContext = queueActive() && currentInQueue()
        val target = when (_uiState.value.loopMode) {
            LoopMode.QUEUE_NEXT ->
                if (queueContext) nextTarget(current) else null
            LoopMode.QUEUE_RANDOM ->
                if (queueContext) queue.random(current) else null
            LoopMode.LOOP_ONE, LoopMode.PAUSE_AT_END -> null
        }
        if (target != null) {
            // Auto-advance keeps the current surface (stays mini while suspended).
            playQueueEntry(target)
            return
        }
        if (!queueContext && playlistItems.any { it.videoId == current } && _uiState.value.loopMode == LoopMode.QUEUE_NEXT) {
            playlistNeighbor(1)?.let { playQueueEntry(it) }
            return
        }
        if (!queueContext && !playlistActive && mediaKind == MediaKind.WATCH && _uiState.value.loopMode == LoopMode.QUEUE_NEXT) {
            current?.let { startRelatedNext(it, requireEnded = true, honorAutoplay = true) }
        }
    }

    // Weak on purpose: this process-scoped VM must not pin a dead activity's view; only the normal dispose path releases it.
    private var attachedSurface: WeakReference<SurfaceView>? = null

    fun attachSurface(surface: SurfaceView) {
        attachedSurface = WeakReference(surface)
        engine.setVideoSurface(surface)
    }

    /** A same-frame surface swap attaches the replacement before the old view is disposed; only the surface still attached may clear the player output, otherwise the fresh one goes black. */
    fun detachSurface(surface: SurfaceView) {
        if (attachedSurface?.get() !== surface) return
        attachedSurface = null
        engine.setVideoSurface(null)
    }

    fun setFullscreen(fullscreen: Boolean, keepOrientation: Boolean = false, restoreEntryOrientation: Boolean = false) =
        _uiState.update { it.copy(fullscreen = fullscreen,
            fullscreenKeepsOrientation = keepOrientation,
            fullscreenRestoresEntryOrientation = restoreEntryOrientation, controlsVisible = true) }

    fun setLocked(locked: Boolean) =
        _uiState.update { it.copy(locked = locked, controlsVisible = true) }

    fun pauseForBackground() = engine.pauseLocal()

    fun onPipDismissed() {
        val remote = isCasting() || cast.state.value.linkConnected
        stopAndHide(pausePlayback = !remote)
        if (remote) engine.pauseLocal() else engine.stop()
    }

    var audioOnlyBackground: Boolean = false
        private set

    private fun maybePrewarmNextMusicTrack(s: PlaybackSnapshot, positionMs: Long = s.positionMs) {
        val prewarmer = musicNextPrewarmer ?: return
        val currentState = _uiState.value
        if (!currentState.isMusicPlayer && currentState.music == null) return
        if (!s.isPlaying || s.isLive || s.durationMs <= 0L) return
        val remaining = s.durationMs - positionMs
        if (remaining !in 1_000L..MusicNextTrackPrewarmer.LEAD_WINDOW_MS) return
        val q = queue.state.value
        val activeEntryId = activeQueueEntryId(s.videoId)
        val index = if (activeEntryId != null) q.items.indexOfFirst { it.entryId == activeEntryId }
        else q.items.indexOfFirst { it.videoId == s.videoId }
        if (index < 0 || index + 1 >= q.items.size) return
        val next = q.items[index + 1]
        if (next.videoId.isBlank() || next.videoId == s.videoId || next.isBlocked()) return
        val demand = engine.prefetchDemand(next.videoId) ?: return
        prewarmer.prewarm(next.videoId, demand, engine.prefetchAudioBitrate(next.videoId))
    }

    private fun maybePrewarmNextWatchVideo(s: PlaybackSnapshot, positionMs: Long = s.positionMs) {
        val prewarmer = watchNextPrewarmer ?: return
        val currentState = _uiState.value
        if (mediaKind != MediaKind.WATCH || currentState.isMusicPlayer || currentState.music != null) return
        if (!s.isPlaying || !s.prepared || s.isLive ||
            s.durationMs < WatchNextVideoPrewarmer.MIN_DURATION_MS
        ) return
        val remaining = s.durationMs - positionMs
        if (remaining !in 1_000L..WatchNextVideoPrewarmer.LEAD_WINDOW_MS) return
        val currentId = s.videoId ?: return
        val loop = currentState.loopMode
        if (loop == LoopMode.LOOP_ONE || loop == LoopMode.PAUSE_AT_END || loop == LoopMode.QUEUE_RANDOM) return
        val nextId = when {
            queueActive() && currentInQueue() -> queue.nextStrict(currentId)?.takeUnless { it.isBlocked() }?.videoId
            playlistActive && playlistItems.any { it.videoId == currentId } ->
                playlistNeighbor(1)?.takeUnless { it.isBlocked() }?.videoId
            prefs.isEnabled(PreferenceKeys.ENABLE_AUTOPLAY) && loop == LoopMode.QUEUE_NEXT ->
                relatedNext?.takeIf { it.first == currentId }?.second
            else -> null
        }
        if (nextId.isNullOrBlank() || nextId == currentId) return
        val demand = engine.prefetchDemand(nextId) ?: return
        prewarmer.prewarm(
            videoId = nextId,
            demand = demand,
            preferredQuality = currentState.qualityLabel,
            preferredAudioBitrate = engine.prefetchAudioBitrate(nextId),
        )
    }

    private fun isMusicAudio(
        music: MusicMetadata?,
        videoView: Boolean = _uiState.value.musicVideoView,
        musicPresentation: Boolean = music != null,
    ): Boolean = musicPresentation && !videoView

    private fun configureAudioOutput(
        music: MusicMetadata?,
        visible: Boolean = true,
        videoView: Boolean = false,
        musicPresentation: Boolean = music != null,
    ) {
        val musicAudio = isMusicAudio(music, videoView, musicPresentation)
        engine.setAudioOnly(audioOnlyBackground || musicAudio && prefs.isEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY))
        engine.setVideoVisible(visible && !audioOnlyBackground && !musicAudio)
    }

    fun playAudioOnlyInBackground() {
        audioOnlyBackground = true
        fullscreenState.clearAutoEntry()
        _uiState.update { it.copy(fullscreen = false, locked = false) }
        engine.setAudioOnly(true)
        engine.setVideoVisible(false)
    }

    fun returnFromAudioOnlyBackground() {
        if (!audioOnlyBackground) return
        audioOnlyBackground = false
        _uiState.update { it.copy(mini = false, controlsVisible = true) }
        configureAudioOutput(_uiState.value.music, visible = _uiState.value.visible, videoView = _uiState.value.musicVideoView, musicPresentation = _uiState.value.isMusicPlayer)
    }

    /** Double-back exit: with background play on, only the surface hides and the media notification owns control (receiver disconnect still resumes local because [userCastStop] stays false); with it off, stop everything. */
    fun stopOnExit() {
        if (prefs.isEnabled(PreferenceKeys.ENABLE_BACKGROUND_PLAY)) {
            setBackgroundVideoSuppressed(true)
            stopAndHide(pausePlayback = false)
            return
        }
        stopPlayback()
    }

    /** Explicit Stop ends local and remote playback regardless of background-play preferences. */
    fun stopPlayback() {
        userCastStop = true
        dlnaTransfer?.cancel()
        dlnaTransfer = null
        castReloadJob?.cancel()
        castReloadJob = null
        dlna?.stopCasting()
        dlna?.endSession()
        // A selected receiver owns a pending session before chromecastSession becomes true.
        cast.stopCasting()
        cast.endSession()
        stopAndHide()
        onSleepTimerCancel()
        currentMusicItem = null
        musicQueueOwner = null
        queue.endProgram()
        engine.stop()
    }

    override fun onSleepTimerMinutes(minutes: Int) {
        if (minutes <= 0) {
            onSleepTimerCancel()
            return
        }
        sleepTimerJob?.cancel()
        sleepTimerEndOfTrackActive = false
        engine.setVolumeScale(1f)
        val durationMs = minutes * 60_000L
        sleepTimerDeadlineMs = sleepClockMs() + durationMs
        _uiState.update { it.copy(sleepTimerRemainingMs = durationMs, sleepTimerEndOfTrack = false) }
        sleepTimerJob = viewModelScope.launch {
            var lastPublishedSec = -1L
            while (true) {
                val deadline = sleepTimerDeadlineMs ?: break
                val remaining = (deadline - sleepClockMs()).coerceAtLeast(0L)
                if (remaining <= 0L) {
                    engine.pause()
                    engine.setVolumeScale(1f)
                    sleepTimerDeadlineMs = null
                    _uiState.update { it.copy(sleepTimerRemainingMs = null, sleepTimerEndOfTrack = false) }
                    onHint(hintSleepTimerStopped)
                    break
                }
                val remainingSec = (remaining + 999L) / 1000L
                if (remainingSec != lastPublishedSec) {
                    lastPublishedSec = remainingSec
                    _uiState.update { it.copy(sleepTimerRemainingMs = remaining, sleepTimerEndOfTrack = false) }
                }
                if (remaining <= SLEEP_FADE_MS && !isCasting()) {
                    engine.setVolumeScale((remaining.toFloat() / SLEEP_FADE_MS).coerceIn(0f, 1f))
                    delay(minOf(SLEEP_FADE_STEP_MS, remaining))
                } else {
                    if (remaining > SLEEP_FADE_MS) engine.setVolumeScale(1f)
                    val nextDelay = if (remaining > SLEEP_FADE_MS) minOf(1_000L, remaining - SLEEP_FADE_MS) else minOf(1_000L, remaining)
                    delay(nextDelay.coerceAtLeast(50L))
                }
            }
        }
    }

    override fun onSleepTimerExtend(extraMinutes: Int) {
        if (extraMinutes <= 0) return
        val activeDeadline = sleepTimerDeadlineMs
        if (activeDeadline != null && sleepTimerJob?.isActive == true) {
            val updatedDeadline = activeDeadline + extraMinutes * 60_000L
            sleepTimerDeadlineMs = updatedDeadline
            engine.setVolumeScale(1f)
            val remaining = (updatedDeadline - sleepClockMs()).coerceAtLeast(0L)
            _uiState.update { it.copy(sleepTimerRemainingMs = remaining, sleepTimerEndOfTrack = false) }
        } else {
            onSleepTimerMinutes(extraMinutes)
        }
    }

    override fun onSleepTimerEndOfTrack() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepTimerDeadlineMs = null
        engine.setVolumeScale(1f)
        sleepTimerEndOfTrackActive = true
        _uiState.update { it.copy(sleepTimerRemainingMs = null, sleepTimerEndOfTrack = true) }
    }

    override fun onSleepTimerCancel() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepTimerDeadlineMs = null
        sleepTimerEndOfTrackActive = false
        engine.setVolumeScale(1f)
        _uiState.update { it.copy(sleepTimerRemainingMs = null, sleepTimerEndOfTrack = false) }
    }

    fun initializeCast() {
        cast.initialize()
    }

    companion object {
        private fun secondsToMs(seconds: Long): Long = seconds.coerceIn(0, Long.MAX_VALUE / 1000) * 1000
        private const val SEEK_ACCUM_WINDOW_MS = 600L
        private const val KEY_RESIZE = "player:resize_mode"
        private const val KEY_SUBTITLE_STYLE = "player:subtitle_style"

        /** Cast handoff: never wait on a stuck load forever. */
        private const val PREPARED_WAIT_TIMEOUT_MS = 30_000L

        /** Previous tap past this position restarts the current video. */
        private const val PREVIOUS_RESTART_MS = 3_000L

        private const val MAX_SESSION_TRAIL = 50

        private const val SLEEP_FADE_MS = 3_000L
        private const val SLEEP_FADE_STEP_MS = 100L

        internal fun loadSettledFor(snapshot: PlaybackSnapshot, videoId: String?): Boolean =
            videoId != null && snapshot.videoId == videoId &&
                (snapshot.prepared || snapshot.error != null || snapshot.notice != null)

        internal fun gesturePrefKey(zone: GestureZone, fullscreen: Boolean): String = when (zone) {
            GestureZone.TAP ->
                if (fullscreen) PreferenceKeys.GESTURE_TAP_FULLSCREEN
                else PreferenceKeys.GESTURE_TAP_WINDOWED
            GestureZone.DOUBLE_TAP ->
                if (fullscreen) PreferenceKeys.GESTURE_DOUBLE_TAP_FULLSCREEN
                else PreferenceKeys.GESTURE_DOUBLE_TAP_WINDOWED
            GestureZone.LONG_PRESS ->
                if (fullscreen) PreferenceKeys.GESTURE_LONG_PRESS_FULLSCREEN
                else PreferenceKeys.GESTURE_LONG_PRESS_WINDOWED
            GestureZone.BRIGHTNESS ->
                if (fullscreen) PreferenceKeys.GESTURE_BRIGHTNESS_FULLSCREEN
                else PreferenceKeys.GESTURE_BRIGHTNESS_WINDOWED
            GestureZone.VOLUME ->
                if (fullscreen) PreferenceKeys.GESTURE_VOLUME_FULLSCREEN
                else PreferenceKeys.GESTURE_VOLUME_WINDOWED
            GestureZone.SEEK ->
                if (fullscreen) PreferenceKeys.GESTURE_SEEK_FULLSCREEN
                else PreferenceKeys.GESTURE_SEEK_WINDOWED
            GestureZone.FULLSCREEN_SWIPE ->
                if (fullscreen) PreferenceKeys.GESTURE_FULLSCREEN_FULLSCREEN
                else PreferenceKeys.GESTURE_FULLSCREEN_WINDOWED
        }
    }
}
