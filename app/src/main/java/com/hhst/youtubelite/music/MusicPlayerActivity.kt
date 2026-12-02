package com.hhst.youtubelite.music

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.SurfaceView
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import com.hhst.youtubelite.R
import com.hhst.youtubelite.channel.ChannelActivity
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.comments.domain.CommentNavigationRequest
import com.hhst.youtubelite.comments.openCommentLink
import com.hhst.youtubelite.comments.presentation.CommentsPanel
import com.hhst.youtubelite.comments.presentation.CommentsViewModel
import com.hhst.youtubelite.comments.presentation.bindCommentNotices
import com.hhst.youtubelite.core.AppLocale
import com.hhst.youtubelite.core.AppNotice
import com.hhst.youtubelite.core.WriteFeedback
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.requireValue
import com.hhst.youtubelite.downloader.ui.DownloadEntries
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.music.presentation.*
import com.hhst.youtubelite.navigation.VideoHandoffTicket
import com.hhst.youtubelite.navigation.WatchTransition
import com.hhst.youtubelite.navigation.awaitWindowFrame
import com.hhst.youtubelite.player.PlaybackActivity
import com.hhst.youtubelite.player.surface.CastDialog
import com.hhst.youtubelite.player.surface.MiniPlayerStore
import com.hhst.youtubelite.saves.presentation.SaveSheetController
import com.hhst.youtubelite.share.ShareGateway
import com.hhst.youtubelite.ui.*
import com.hhst.youtubelite.ui.design.WriteProgressOverlay
import com.hhst.youtubelite.ui.design.rememberContentPreference
import com.hhst.youtubelite.ui.design.setAppContent
import com.hhst.youtubelite.ui.design.readMotionScale
import com.hhst.youtubelite.ui.theme.AppAppearance
import com.hhst.youtubelite.ui.theme.ThemeMode
import com.hhst.youtubelite.watch.WatchActivity
import com.hhst.youtubelite.watch.domain.SignInRequiredException
import com.hhst.youtubelite.watch.domain.VideoRating
import com.hhst.youtubelite.watch.domain.VoteCounts
import com.hhst.youtubelite.watch.presentation.WatchPlayer
import com.liskovsoft.youtubeapi.videoinfo.V2.translateComment
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.java.KoinJavaComponent.getKoin
import androidx.activity.compose.PredictiveBackHandler
import com.hhst.youtubelite.ui.NavigationTransitions
import kotlin.math.round

class MusicPlayerActivity : PlaybackActivity() {
    private val sources by lazy { getKoin().get<ContentRepositories>() }
    private val saves by lazy { SaveSheetController(sources.saves, lifecycleScope, ::renderNotice) }
    private val prefs by lazy { getKoin().get<ExtensionManager>() }
    private val shareGateway by lazy { ShareGateway(this) }
    private val miniStore by lazy { getKoin().get<MiniPlayerStore>() }
    private var accountGeneration by mutableIntStateOf(0)
    private var mediaBounds: Rect? = null
    private var videoSurface: SurfaceView? = null
    private var restoreOrigin by mutableStateOf<Rect?>(null)
    private var restoreArtwork by mutableStateOf<Bitmap?>(null)
    private var restoreVersion by mutableIntStateOf(0)
    private var restorePictureReady = true
    private var restorePreDraw: ViewTreeObserver.OnPreDrawListener? = null
    private var minimizeRequestVersion by mutableIntStateOf(0)
    private var windowFocused by mutableStateOf(false)
    private var predictiveProgress by mutableFloatStateOf(0f)
    private var collapseHandoffCapture: VideoHandoffTicket<WatchTransition.VideoFrame>? = null
    private var afterCollapseCapture: (() -> Unit)? = null
    private var capturingCollapse by mutableStateOf(false)
    private var publishingMini = false
    private var instantFinish = false
    private val musicWrites = WriteFeedback()

    @Suppress("DEPRECATION")
    override fun applySystemBarStyle() {
        if (AppAppearance.mode != ThemeMode.Dynamic) {
            super.applySystemBarStyle()
            return
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instantFinish = false
        NavigationTransitions.clearCloseOverride(this)
        val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) {
            AppAppearance.mode == ThemeMode.Dynamic || (AppAppearance.dark
                ?: (it.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES))
        }
        enableEdgeToEdge(
            bars,
            bars,
        )
        applySystemBarStyle()
        if (savedInstanceState == null) readRestoreOrigin(intent)
        val fixtures = ContentRepositories.fixtures(intent)
        playerViewModel.resumeMusicPlayer()

        val commentsViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                require(modelClass == CommentsViewModel::class.java)
                return CommentsViewModel(
                    ContentSource.fixtureCatalog?.takeIf { fixtures }?.comments() ?: sources.comments(),
                    extras.createSavedStateHandle(),
                    playerViewModel.uiState.value.videoId.orEmpty(),
                    loadOnStart = false,
                ) as T
            }
        })[CommentsViewModel::class.java]
        bindCommentNotices(commentsViewModel)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                commentsViewModel.navigationRequests.collect { request ->
                    when (request) {
                        is CommentNavigationRequest.OpenAuthor ->
                            launchNavigation(ChannelActivity.intent(this@MusicPlayerActivity, request.channelId))
                        is CommentNavigationRequest.OpenLink ->
                            openCommentLink(request.link, playerViewModel)
                        is CommentNavigationRequest.SubmitComment, is CommentNavigationRequest.SubmitReply,
                        is CommentNavigationRequest.EditComment, is CommentNavigationRequest.DeleteComment,
                        is CommentNavigationRequest.LikeComment, is CommentNavigationRequest.DislikeComment,
                        is CommentNavigationRequest.ReportComment, is CommentNavigationRequest.OpenCommentMenu,
                        is CommentNavigationRequest.OpenReplyMenu -> Unit
                    }
                }
            }
        }

        observeAccountChanges {
            saves.resetSession()
            commentsViewModel.refreshSession()
            accountGeneration++
        }

        setAppContent(drawBackground = false) {
            val state by playerViewModel.uiState.collectAsStateWithLifecycle()
            val pip by inPip.collectAsStateWithLifecycle()
            val music = playerViewModel.musicPlayback?.state?.collectAsStateWithLifecycle()?.value
            val currentItem = music?.item
            val showLikes = rememberContentPreference(PreferenceKeys.ENABLE_SHOW_LIKES, default = true)
            val showDislikes = rememberContentPreference(PreferenceKeys.ENABLE_DISPLAY_DISLIKES, default = true)
            val miniEnabled = rememberContentPreference(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER, default = true)

            var menu by remember(accountGeneration) { mutableStateOf<MusicEntry?>(null) }
            var cast by remember { mutableStateOf(false) }
            var commentsOpen by rememberSaveable { mutableStateOf(false) }

            var rating by remember(state.videoId, accountGeneration) { mutableStateOf(VideoRating.None) }
            var baseRating by remember(state.videoId, accountGeneration) { mutableStateOf(VideoRating.None) }
            var baseLikes by remember(state.videoId, accountGeneration) { mutableStateOf<Long?>(null) }
            var baseDislikes by remember(state.videoId, accountGeneration) { mutableStateOf<Long?>(null) }
            var fallbackLikeText by remember(state.videoId, accountGeneration) { mutableStateOf<String?>(null) }
            var commentCount by remember(state.videoId, accountGeneration) { mutableStateOf("") }
            var channelId by remember(state.videoId, accountGeneration) { mutableStateOf("") }
            var channelName by remember(state.videoId, accountGeneration) { mutableStateOf<String?>(null) }
            var channelAvatar by remember(state.videoId, accountGeneration) { mutableStateOf<String?>(null) }
            var artistAvatars by remember(accountGeneration) { mutableStateOf<Map<String, String>>(emptyMap()) }
            var votePending by remember(state.videoId, accountGeneration) { mutableStateOf(false) }
            var pendingRating by remember(state.videoId, accountGeneration) { mutableStateOf<VideoRating?>(null) }
            var voteRevision by remember(state.videoId, accountGeneration) { mutableIntStateOf(0) }

            val close: (Rect?) -> Unit = { morphedBounds ->
                if (state.videoId != null && miniEnabled) {
                    finishToMini(morphedBounds)
                } else {
                    cancelCollapseCapture()
                    playerViewModel.onLeaveWatch()
                    finish()
                }
            }

            val musicFullscreenVideo = state.isMusicPlayer && state.musicVideoView && state.fullscreen
            BackHandler(enabled = musicFullscreenVideo) {
                playerViewModel.onFullscreenToggle()
            }
            PredictiveBackHandler(
                enabled = !commentsOpen && !cast && menu == null && !musicFullscreenVideo,
            ) { progress ->
                try {
                    progress.collect { event ->
                        if (miniEnabled && state.videoId != null) {
                            if (predictiveProgress == 0f) prepareCollapseCapture()
                            predictiveProgress = event.progress
                        }
                    }
                    val canAnimateMini = state.videoId != null && miniEnabled && readMotionScale(contentResolver) > 0f
                    if (canAnimateMini) {
                        minimizeRequestVersion++
                    } else {
                        close(null)
                    }
                } catch (_: CancellationException) {
                    predictiveProgress = 0f
                    cancelCollapseCapture()
                }
            }

            var hadActivePlayback by remember { mutableStateOf(false) }
            LaunchedEffect(state.visible, state.videoId) {
                if (state.visible && state.videoId != null) {
                    hadActivePlayback = true
                } else if (hadActivePlayback && !state.visible && state.videoId == null && !isFinishing) {
                    instantFinish = false
                    finish()
                }
            }

            LaunchedEffect(state.isMusicPlayer, state.videoId) {
                if (!state.isMusicPlayer) {
                    state.videoId?.let { id ->
                        startActivity(WatchActivity.intent(this@MusicPlayerActivity, id))
                        instantFinish = true
                        finish()
                    }
                }
            }

            LaunchedEffect(pip, state.musicVideoView) {
                if (pip && state.isMusicPlayer && !state.musicVideoView) {
                    playerViewModel.playAudioOnlyInBackground()
                    instantFinish = true
                    finish()
                }
            }

            LaunchedEffect(state.videoId) {
                commentsOpen = false
                state.videoId?.let(commentsViewModel::selectVideo)
            }
            LaunchedEffect(currentItem?.videoId, currentItem?.music) {
                val itemToRemember = currentItem ?: return@LaunchedEffect
                val meta = itemToRemember.music ?: return@LaunchedEffect
                if (!fixtures) withContext(Dispatchers.IO) {
                    sources.localLibrary.rememberMusic(
                        MusicEntry(
                            kind = meta.kind,
                            title = itemToRemember.title,
                            videoId = itemToRemember.videoId,
                            playlistId = meta.playlistId,
                            artists = meta.artists,
                            album = meta.album,
                            artwork = itemToRemember.thumbnailUrl.orEmpty(),
                            subtitle = meta.subtitle,
                        ),
                    )
                }
            }

            LaunchedEffect(state.videoId, accountGeneration, fixtures, showLikes, showDislikes) {
                val trackId = state.videoId ?: return@LaunchedEffect
                if (fixtures) return@LaunchedEffect
                val readRevision = voteRevision
                supervisorScope {
                    val watchDeferred = async { runCatching { sources.watch.watch(trackId) }.getOrNull() }
                    val votesDeferred = if (showLikes || showDislikes) {
                        async { runCatching { sources.votes.counts(trackId) }.getOrNull() }
                    } else null
                    val watchPage = watchDeferred.await()
                    val voteCounts: VoteCounts? = votesDeferred?.await()
                    if (playerViewModel.uiState.value.videoId == trackId) {
                        watchPage?.video?.let { v ->
                            if (readRevision == voteRevision && !votePending) {
                                baseRating = v.rating
                                rating = v.rating
                                fallbackLikeText = v.likeCount?.takeIf { it.isNotBlank() }
                                    ?: v.likes.removeSuffix(" likes").takeIf { it.isNotBlank() }
                            }
                            commentCount = v.commentCount
                            channelId = v.channelId
                            channelName = v.channel.takeIf { it.isNotBlank() }
                            channelAvatar = v.avatar?.takeIf { it.isNotBlank() }
                            v.avatar?.takeIf { it.isNotBlank() }?.let { avatar ->
                                if (v.channelId.isNotBlank()) artistAvatars = artistAvatars + (v.channelId to avatar)
                            }
                        }
                        if (voteCounts != null && readRevision == voteRevision && !votePending) {
                            baseLikes = voteCounts.likes
                            baseDislikes = voteCounts.dislikes
                        }
                    }
                }
            }

            val rateTrack: (VideoRating) -> Unit = { selected ->
                val trackId = state.videoId
                if (trackId != null && !votePending && !fixtures) {
                    val owner = MediaSession.snapshot().generation
                    fun current() = playerViewModel.uiState.value.videoId == trackId &&
                        MediaSession.snapshot().generation == owner
                    val previous = rating
                    val desired = if (previous == selected) VideoRating.None else selected
                    rating = desired
                    votePending = true
                    pendingRating = selected
                    voteRevision++
                    lifecycleScope.launch {
                        try {
                            sources.videoActions.rate(trackId, desired, previous)
                            if (current()) {
                                baseLikes = baseLikes?.let { (it + delta(previous, desired, VideoRating.Like)).coerceAtLeast(0L) }
                                baseDislikes = baseDislikes?.let { (it + delta(previous, desired, VideoRating.Dislike)).coerceAtLeast(0L) }
                                baseRating = desired
                                rating = desired
                                votePending = false
                                pendingRating = null
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: SignInRequiredException) {
                            if (current()) {
                                rating = previous
                                votePending = false
                                pendingRating = null
                                renderNotice(AppNotice.SignIn)
                            }
                        } catch (_: Exception) {
                            if (current()) {
                                rating = previous
                                votePending = false
                                pendingRating = null
                                showMessage(getString(R.string.music_action_failed))
                            }
                        }
                    }
                }
            }

            val targetArtistIds = remember(currentItem?.entryId, state.music, music?.related, menu, channelId) {
                buildList {
                    channelId.takeIf { it.isNotBlank() }?.let(::add)
                    currentItem?.music?.artists.orEmpty().mapNotNull { it.id }.forEach(::add)
                    currentItem?.music?.album?.id?.let(::add)
                    state.music?.artists.orEmpty().mapNotNull { it.id }.forEach(::add)
                    state.music?.album?.id?.let(::add)
                    menu?.artists.orEmpty().mapNotNull { it.id }.forEach(::add)
                    music?.related?.sections.orEmpty().forEach { section ->
                        section.entries.forEach { entry ->
                            entry.artists.mapNotNull { it.id }.forEach(::add)
                        }
                    }
                }.distinct()
            }
            LaunchedEffect(targetArtistIds, accountGeneration, fixtures) {
                if (fixtures) return@LaunchedEffect
                val missing = targetArtistIds.filterNot { it in artistAvatars }
                if (missing.isEmpty()) return@LaunchedEffect
                sources.avatars.resolveAll(missing) { id, avatar ->
                    if (avatar.isNotBlank()) artistAvatars = artistAvatars + (id to avatar)
                }
            }

            val likeDelta = delta(baseRating, rating, VideoRating.Like)
            val dislikeDelta = delta(baseRating, rating, VideoRating.Dislike)
            val extras = MusicPlayerExtras(
                rating = rating,
                likeLabel = if (!showLikes) null else baseLikes?.let { compactCount((it + likeDelta).coerceAtLeast(0L)) } ?: fallbackLikeText,
                dislikeLabel = if (!showDislikes) null else baseDislikes?.let { compactCount((it + dislikeDelta).coerceAtLeast(0L)) },
                commentCount = commentCount,
                channelId = channelId,
                channelName = channelName,
                channelAvatar = channelAvatar,
                artistAvatars = artistAvatars,
                votePending = votePending,
                pendingRating = pendingRating,
            )

            val displayTitle = currentItem?.title?.takeIf { it.isNotBlank() } ?: state.title
            val displayAuthor = currentItem?.author?.takeIf { it.isNotBlank() }
                ?: state.author?.takeIf { it.isNotBlank() }
                ?: channelName.orEmpty()
            val displayThumb = currentItem?.thumbnailUrl?.takeIf { it.isNotBlank() } ?: state.artwork

            val executeCommand: (MusicCommand) -> Unit = { command ->
                musicWrites.launch(lifecycleScope) {
                    try {
                        sources.music.perform(command.key)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        showMessage(getString(R.string.music_action_failed))
                    }
                }
            }

            val onTranslateLyrics: (suspend (List<String>) -> List<String>?)? = if (fixtures) null else { lines ->
                if (lines.isEmpty()) null
                else withContext(Dispatchers.IO) {
                    try {
                        val lang = AppLocale.tag(this@MusicPlayerActivity)
                            .ifBlank { Locale.getDefault().language }
                            .ifBlank { "en" }
                        LyricsTranslator.translateLines(lines) { chunk ->
                            sources.client.readIdempotent { context, http ->
                                translateComment(chunk, lang, context, http).requireValue().text
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        withContext(Dispatchers.Main) {
                            showMessage(getString(R.string.music_action_failed))
                        }
                        null
                    }
                }
            }

            val entryMenu: @Composable (MusicEntry, () -> Unit, () -> Unit) -> Unit = { entry, dismiss, closePanel ->
                MusicEntryMenu(
                    entry = entry,
                    onDismiss = dismiss,
                    onPlay = { closePanel(); openMusic(entry) },
                    onRadio = {
                        closePanel()
                        entry.queueItem()?.let(playerViewModel::startMusicRadio)
                    },
                    onSave = {
                        closePanel()
                        sources.localLibrary.rememberMusic(entry)
                        entry.videoId?.let(saves::open)
                            ?: entry.playlistId?.let(saves::savePlaylistToLibrary)
                    },
                    onMedia = { action ->
                        entry.videoId?.let { id ->
                            if (action != MediaActionKind.Queue && action != MediaActionKind.PlayNext) closePanel()
                            ActivityMediaActionExecutor(this@MusicPlayerActivity).execute(
                                MediaActionItem(id, entry.title, entry.artists.joinToString { it.title }, entry.artwork, entry.queueItem()?.music),
                                action,
                            )
                        }
                    },
                    onBrowse = {
                        closePanel()
                        launchNavigation(MusicActivity.intent(this@MusicPlayerActivity, it.browseId, it.params))
                    },
                    onCommand = { closePanel(); executeCommand(it) },
                    artistAvatars = artistAvatars,
                )
            }

            MusicAmbientTheme(artworkUrl = displayThumb.orEmpty()) {
            val fullscreenVideo = state.isMusicPlayer && state.musicVideoView && (state.fullscreen || pip)
            if (pip && fullscreenVideo) {
                Box(Modifier.fillMaxSize().background(ComposeColor.Black)) {
                    WatchPlayer(
                        modifier = Modifier.fillMaxSize(),
                        pip = pip,
                        inheritTheme = true,
                        onBack = {
                            if (state.fullscreen) playerViewModel.onFullscreenToggle()
                            else close(null)
                        },
                    )
                }
            } else if (!pip) {
                MusicPlayerScreen(
                    player = playerViewModel,
                    onBack = { close(null) },
                    onMenu = { menu = it },
                    onOpen = ::openMusic,
                    onAlternative = playerViewModel::switchMusic,
                    onCast = {
                        playerViewModel.initializeCast()
                        cast = true
                    },
                    extras = extras,
                    onLike = { rateTrack(VideoRating.Like) },
                    onDislike = { rateTrack(VideoRating.Dislike) },
                    onOpenComments = {
                        commentsViewModel.startLoading()
                        commentsOpen = true
                    },
                    onSave = { entry ->
                        entry?.let(sources.localLibrary::rememberMusic)
                        (entry?.videoId ?: state.videoId)?.let(saves::open)
                            ?: entry?.playlistId?.let(saves::savePlaylistToLibrary)
                    },
                    onShare = {
                        state.videoId?.let { shareGateway.share(it, state.music) }
                    },
                    onDownload = {
                        state.videoId?.let { id ->
                            DownloadEntries.single(id, displayTitle, displayAuthor, displayThumb, preferAudio = true)?.let { spec ->
                                DownloadEntries.show(this@MusicPlayerActivity, spec)
                            }
                        }
                    },
                    onRadio = { entry ->
                        entry.queueItem()?.let(playerViewModel::startMusicRadio)
                    },
                    onQueueNext = { entry ->
                        entry.videoId?.let { id ->
                            ActivityMediaActionExecutor(this@MusicPlayerActivity).execute(
                                MediaActionItem(id, entry.title, entry.artists.joinToString { it.title }, entry.artwork, entry.queueItem()?.music),
                                MediaActionKind.PlayNext,
                            )
                        }
                    },
                    onAddToQueue = { entry ->
                        entry.videoId?.let { id ->
                            ActivityMediaActionExecutor(this@MusicPlayerActivity).execute(
                                MediaActionItem(id, entry.title, entry.artists.joinToString { it.title }, entry.artwork, entry.queueItem()?.music),
                                MediaActionKind.Queue,
                            )
                        }
                    },
                    onBrowseArtistOrAlbum = { req ->
                        launchNavigation(MusicActivity.intent(this@MusicPlayerActivity, req.browseId, req.params))
                    },
                    onCommand = executeCommand,
                    onTranslateLyrics = onTranslateLyrics,
                    onMediaBoundsChanged = { mediaBounds = it },
                    onRestoreFramePositioned = { version ->
                        if (version == restoreVersion && !restorePictureReady) {
                            restorePictureReady = true
                            window.decorView.invalidate()
                            lifecycleScope.launch {
                                if (awaitWindowFrame(window.decorView)) WatchTransition.completeMiniRestore(intent)
                            }
                        }
                    },
                    initialMediaBounds = restoreOrigin,
                    initialMediaFrame = restoreArtwork,
                    predictiveProgress = predictiveProgress,
                    relatedEntryMenu = entryMenu,
                    onMinimizeComplete = { close(it) },
                    onPrepareCollapse = { prepareCollapseCapture() },
                    onCancelCollapse = { cancelCollapseCapture() },
                    onVideoSurfaceChanged = { videoSurface = it },
                    restoreKey = restoreVersion,
                    minimizeRequestVersion = minimizeRequestVersion,
                    entryAnimationReady = windowFocused,
                    miniStore = miniStore,
                    minimizeEnabled = miniEnabled && state.videoId != null,
                )
            }

            if (commentsOpen && !fullscreenVideo) {
                val commentsState by commentsViewModel.uiState.collectAsStateWithLifecycle()
                BoxWithConstraints(
                    Modifier
                        .fillMaxSize()
                        .background(ComposeColor.Black.copy(alpha = 0.45f))
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .imePadding(),
                ) {
                    CommentsPanel(
                        state = commentsState,
                        commentCount = commentCount,
                        onAction = commentsViewModel::onAction,
                        onClose = { commentsOpen = false },
                        modifier = Modifier.fillMaxSize(),
                        sheetTopOverride = (maxHeight.value * 0.14f).coerceAtLeast(48f),
                    )
                }
            }

            menu?.let { entryMenu(it, { menu = null }, {}) }
            SharedSaveSheets(saves)
            if (cast) {
                CastDialog(
                    state = state,
                    onDevice = playerViewModel::onCastDevice,
                    onStop = playerViewModel::onCastStop,
                    onShareLink = { playerViewModel.onShareCastLink() },
                    onCloseLink = playerViewModel::onCloseCastLink,
                    onRefresh = playerViewModel::refreshCastState,
                    onDiscovery = playerViewModel::onCastDiscovery,
                    onDismiss = { cast = false },
                )
            }
            WriteProgressOverlay(musicWrites)
            }
        }
    }

    private fun prepareCollapseCapture() {
        val state = playerViewModel.uiState.value
        if (!state.musicVideoView || videoSurface == null || capturingCollapse) return
        val ticket = playerViewModel.beginWindowHandoff(videoSurface)
        collapseHandoffCapture = ticket
        capturingCollapse = true
        fun completeCapture() {
            if (collapseHandoffCapture !== ticket) return
            collapseHandoffCapture = null
            afterCollapseCapture?.also { afterCollapseCapture = null }?.invoke()
        }
        ticket.complete(::completeCapture, ::completeCapture)
    }

    private fun cancelCollapseCapture() {
        val capture = collapseHandoffCapture
        collapseHandoffCapture = null
        afterCollapseCapture = null
        capturingCollapse = false
        capture?.cancel()
    }

    private fun finishToMini(bounds: Rect?, navigate: (() -> Unit)? = null) {
        if (publishingMini || isFinishing) return
        val id = playerViewModel.uiState.value.videoId ?: return
        publishingMini = true
        prepareCollapseCapture()
        val publish = {
            lifecycleScope.launch {
                if (bounds != null) withTimeoutOrNull(350L) { awaitWindowFrame(window.decorView) }
                val current = playerViewModel.uiState.value
                if (!isFinishing && current.visible && current.videoId == id) {
                    if (bounds != null) WatchTransition.settleMiniAt(bounds)
                    else if (readMotionScale(contentResolver) > 0f) mediaBounds?.let(WatchTransition::beginMiniEntry)
                    instantFinish = true
                    val miniDisplay = WatchTransition.prepareMiniDisplay()
                    playerViewModel.enterMiniPlayer()
                    withTimeoutOrNull(1_500L) { WatchTransition.awaitMiniDisplay(miniDisplay) }
                    if (!isFinishing && playerViewModel.uiState.value.let { it.videoId == id && it.mini }) {
                        navigate?.invoke()
                        finish()
                    }
                } else {
                    publishingMini = false
                    cancelCollapseCapture()
                }
            }
            Unit
        }
        if (collapseHandoffCapture == null) publish() else afterCollapseCapture = publish
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        instantFinish = false
        publishingMini = false
        NavigationTransitions.clearCloseOverride(this)
        cancelCollapseCapture()
        musicWrites.reset()
        predictiveProgress = 0f
        minimizeRequestVersion = 0
        windowFocused = hasWindowFocus()
        readRestoreOrigin(intent)
        playerViewModel.resumeMusicPlayer()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        windowFocused = hasFocus
    }

    override fun onResume() {
        super.onResume()
        instantFinish = false
        NavigationTransitions.clearCloseOverride(this)
        playerViewModel.resumeMusicPlayer()
    }

    override fun startActivity(intent: Intent, options: Bundle?) {
        val target = intent.component?.takeIf { it.packageName == packageName }?.className
        val isContentActivity = target != null && runCatching {
            ContentActivity::class.java.isAssignableFrom(
                Class.forName(target, false, classLoader),
            )
        }.getOrDefault(false)
        val current = playerViewModel.uiState.value
        if (isContentActivity && current.videoId != null && !current.mini && !inPip.value &&
            prefs.isEnabled(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER)
        ) {
            finishToMini(null) {
                super.startActivity(intent, NavigationTransitions.openOptions(this, intent, options))
            }
        } else {
            super.startActivity(intent, options)
        }
    }

    override fun finish() {
        NavigationTransitions.finishPlayer(
            this,
            instantOrMini = instantFinish,
        ) {
            super.finish()
        }
    }

    private fun readRestoreOrigin(intent: Intent) {
        restoreOrigin = WatchTransition.origin(intent)
        val state = playerViewModel.uiState.value
        val item = playerViewModel.musicPlayback?.state?.value?.item?.takeIf { it.videoId == state.videoId }
        restoreArtwork = if (state.isMusicPlayer && !state.musicVideoView) {
            WatchTransition.musicCover(state.videoId, item?.thumbnailUrl?.takeIf { it.isNotBlank() } ?: state.artwork.orEmpty())
        } else WatchTransition.miniRestoreFrame(intent)?.frame?.image
        restoreVersion++
        awaitRestorePicture()
    }

    private fun clearRestoreDrawGate() {
        val observer = window.decorView.viewTreeObserver
        if (observer.isAlive) restorePreDraw?.let(observer::removeOnPreDrawListener)
        restorePreDraw = null
    }

    private fun awaitRestorePicture() {
        clearRestoreDrawGate()
        restorePictureReady = restoreOrigin == null || restoreArtwork == null || readMotionScale(contentResolver) <= 0f
        if (restorePictureReady) return
        var deadline = 0L
        // A backdrop-only first frame can cover the outgoing mini before the floating picture
        // is placed; admit the window with that picture laid out.
        val gate = ViewTreeObserver.OnPreDrawListener {
            val now = SystemClock.uptimeMillis()
            if (deadline == 0L) deadline = now + 600L
            (restorePictureReady || now >= deadline).also { ready ->
                if (ready) {
                    clearRestoreDrawGate()
                } else {
                    val content = window.decorView.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0)
                    ((content as? ViewGroup)?.getChildAt(0) ?: content)?.requestLayout()
                    window.decorView.postInvalidateOnAnimation()
                }
            }
        }
        restorePreDraw = gate
        window.decorView.viewTreeObserver.addOnPreDrawListener(gate)
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing && !isChangingConfigurations && !inPip.value && !playerViewModel.uiState.value.mini) {
            cancelCollapseCapture()
            playerViewModel.onLeaveWatch()
        }
    }

    override fun onDestroy() {
        clearRestoreDrawGate()
        cancelCollapseCapture()
        super.onDestroy()
    }

    companion object {
        fun intent(context: Context) = Intent(context, MusicPlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}

private fun delta(previous: VideoRating, desired: VideoRating, rating: VideoRating): Long =
    (if (desired == rating) 1L else 0L) - (if (previous == rating) 1L else 0L)

private fun compactCount(count: Long): String {
    if (count < 1_000L) return count.toString()
    val (divisor, suffix) = when {
        count >= 1_000_000_000L -> 1_000_000_000.0 to "B"
        count >= 1_000_000L -> 1_000_000.0 to "M"
        else -> 1_000.0 to "K"
    }
    val value = count / divisor
    val rounded = round(value * 10.0) / 10.0
    return if (rounded >= 100.0 || rounded % 1.0 == 0.0) "${rounded.toInt()}$suffix" else String.format(Locale.US, "%.1f%s", rounded, suffix)
}
