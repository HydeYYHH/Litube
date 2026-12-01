package com.hhst.youtubelite.watch

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.SurfaceView
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import com.hhst.youtubelite.App
import com.hhst.youtubelite.BuildConfig
import com.hhst.youtubelite.R
import com.hhst.youtubelite.account.SignInActivity
import com.hhst.youtubelite.channel.ChannelActivity
import com.hhst.youtubelite.comments.data.CommentsScenario
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.comments.domain.CommentAction
import com.hhst.youtubelite.comments.domain.CommentNavigationRequest
import com.hhst.youtubelite.comments.domain.CommentsContent
import com.hhst.youtubelite.comments.domain.CommentsOverlay
import com.hhst.youtubelite.comments.openCommentLink
import com.hhst.youtubelite.comments.presentation.CommentsPanel
import com.hhst.youtubelite.comments.presentation.CommentsViewModel
import com.hhst.youtubelite.comments.presentation.bindCommentNotices
import com.hhst.youtubelite.core.AppNotice
import com.hhst.youtubelite.core.Constants
import com.hhst.youtubelite.core.TrafficVerificationActivity
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.PlaybackWatchReporting
import com.hhst.youtubelite.data.media.toReportingVideo
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.downloader.ui.DownloadEntries
import com.hhst.youtubelite.downloader.ui.DownloadSingleSpec
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.music.MusicPlayerActivity
import com.hhst.youtubelite.navigation.ContentLink
import com.hhst.youtubelite.extractor.AndroidActionAttestationProvider
import com.hhst.youtubelite.navigation.WatchTransition
import com.hhst.youtubelite.navigation.VideoHandoffTicket
import com.hhst.youtubelite.navigation.openContentLink
import com.hhst.youtubelite.navigation.awaitWindowFrame
import com.hhst.youtubelite.player.MediaKind
import com.hhst.youtubelite.player.PlaybackActivity
import com.hhst.youtubelite.player.PlayerUiState
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.player.QueueItem
import com.hhst.youtubelite.player.surface.FullscreenSwipeHandle
import com.hhst.youtubelite.player.surface.MiniPlayerLayout
import com.hhst.youtubelite.player.surface.MiniPlayerStore
import com.hhst.youtubelite.player.surface.MiniPlayerWindow
import com.hhst.youtubelite.player.surface.PlayerUi
import com.hhst.youtubelite.search.SearchResultsActivity
import com.hhst.youtubelite.share.ShareGateway
import com.hhst.youtubelite.share.VideoShare
import com.hhst.youtubelite.ui.ContentActivity
import com.hhst.youtubelite.ui.components.WatchSheetHost
import com.hhst.youtubelite.ui.NavigationTransitions
import com.hhst.youtubelite.ui.components.rememberSearchRows
import com.hhst.youtubelite.ui.design.rememberHideRelatedVideos
import com.hhst.youtubelite.ui.design.rememberContentPreference
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.SearchPanel
import com.hhst.youtubelite.ui.design.WriteProgressOverlay
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.setAppContent
import com.hhst.youtubelite.ui.observeAccountChanges
import com.hhst.youtubelite.ui.renderNotice
import com.hhst.youtubelite.ui.showMessage
import com.hhst.youtubelite.ui.theme.AppAppearance
import com.hhst.youtubelite.watch.chat.LiveChatPanel
import com.hhst.youtubelite.watch.chat.LiveChatViewModel
import com.hhst.youtubelite.watch.chat.MediaLiveChatGateway
import com.hhst.youtubelite.watch.chat.liveChatTarget
import com.hhst.youtubelite.watch.data.WatchScenario
import com.hhst.youtubelite.watch.domain.WatchAction
import com.hhst.youtubelite.watch.domain.WatchComment
import com.hhst.youtubelite.watch.domain.WatchCommentsStatus
import com.hhst.youtubelite.watch.domain.WatchContent
import com.hhst.youtubelite.watch.domain.WatchLayout
import com.hhst.youtubelite.watch.domain.WatchNavigationRequest
import com.hhst.youtubelite.watch.domain.WatchOverlay
import com.hhst.youtubelite.watch.domain.WatchProvisionalStore
import com.hhst.youtubelite.watch.presentation.WatchPlayer
import com.hhst.youtubelite.watch.presentation.WatchScreen
import com.hhst.youtubelite.watch.presentation.WatchVideoMenu
import com.hhst.youtubelite.watch.presentation.WatchViewModel
import com.hhst.youtubelite.watch.presentation.watchFullscreenPull
import com.hhst.youtubelite.watch.presentation.watchPageReveal
import com.hhst.youtubelite.watch.presentation.watchPageContent
import com.hhst.youtubelite.watch.presentation.watchPageProgress
import com.hhst.youtubelite.watch.presentation.withWatchPresentation
import kotlin.math.abs
import com.liskovsoft.youtubeapi.videoinfo.V2.ActionAttestationProvider
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.compose.koinInject
import org.koin.java.KoinJavaComponent
import kotlinx.coroutines.delay

class WatchActivity : PlaybackActivity(), WatchSheetHost {
    override var sheetPlayerBottomPx by mutableIntStateOf(0)
        private set
    override val sheetWindowHeightPx: Int get() = window.decorView.height
    private var transitionVersion by mutableIntStateOf(0)
    private var watchWindowFocused by mutableStateOf(false)
    private var miniHandoffPending by mutableStateOf(false)
    private var miniHandoffVersion = 0L
    private var localMiniCollapse by mutableStateOf(false)
    private var afterMiniCollapse: ((Rect) -> Unit)? = null
    private var miniHandoffState by mutableStateOf<PlayerUiState?>(null)
    private var miniHandoffCapture: VideoHandoffTicket<WatchTransition.VideoFrame>? = null
    private var playerWindowBounds: Rect? = null
    private var playerSurface: SurfaceView? = null
    private var entryBackdrop: Bitmap? = null
    private var waitForEntryDraw = true
    private var appliedWindowColor: Int? = null
    lateinit var watchViewModel: WatchViewModel
        private set
    lateinit var commentsViewModel: CommentsViewModel
        private set
    lateinit var chatViewModel: LiveChatViewModel
        private set
    val shareGateway: ShareGateway by lazy { ShareGateway(this) }
    var lastNavigationRequest: WatchNavigationRequest? = null
        private set
    var lastCommentRequest: CommentNavigationRequest? = null
        private set

    private val verificationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        // Cancelled verification keeps the card; a completed one grants one retry.
        if (result.resultCode == RESULT_OK) watchViewModel.verificationCompleted(
            result.data?.getStringExtra(TrafficVerificationActivity.EXTRA_CHALLENGE))
    }

    private val chatAuthorizationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { /* Returning keeps the draft. Only an explicit Send can post it. */ }

    /** Test seams: recorded payloads plus launch suppression for instrumentation runs. */
    var lastDownloadSpec: DownloadSingleSpec? = null
        private set
    var lastQueuedItem: QueueItem? = null
        private set
    var launchDownload: Boolean = true
    private var fixtures = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val createAt = SystemClock.elapsedRealtime()
        super.onCreate(savedInstanceState)
        AppLog.detail(AppLog.Category.PLAYER, "startup.watch_base",
            mapOf("duration_ms" to SystemClock.elapsedRealtime() - createAt))
        val dark = AppAppearance.dark ?:
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES)
        applyWatchWindowBackground(if (dark) Color.BLACK else Color.WHITE)
        val barStyle = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
            else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(barStyle, barStyle)
        val hasOrigin = WatchTransition.origin(intent) != null
        entryBackdrop = WatchTransition.backdrop(intent)
        waitForEntryDraw = savedInstanceState == null && hasOrigin
        NavigationTransitions.clearCloseOverride(this)
        val sources = KoinJavaComponent.getKoin().get<ContentRepositories>()
        fixtures = ContentRepositories.fixtures(intent)
        val videoId = intent.getStringExtra(EXTRA_VIDEO_ID) ?: playerViewModel.uiState.value.videoId.orEmpty()
        val scenario = if (BuildConfig.DEBUG) WatchScenario.parse(intent.getStringExtra(EXTRA_SCENARIO)) else WatchScenario.Content
        // Debug seam: fixture chat continuation drives live-chat routing without a real stream.
        val fixtureChatKey = if (BuildConfig.DEBUG && fixtures) intent.getStringExtra(EXTRA_CHAT_KEY) else null
        // A tapped card's summary paints the header until the page read lands.
        val provisional = WatchProvisionalStore.consume(videoId)
        watchViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                require(modelClass == WatchViewModel::class.java)
                val repository = ContentSource.fixtureCatalog?.takeIf { fixtures }?.watch(scenario, fixtureChatKey) ?: sources.watch
                return WatchViewModel(repository, extras.createSavedStateHandle(), videoId, scenario, if (fixtures) null else sources.votes, if (fixtures) null else sources.videoActions, if (fixtures) null else sources.saves, provisional, loadOnStart = fixtures, avatars = if (fixtures) null else sources.avatars, deferOptionalReads = !fixtures) as T
            }
        })[WatchViewModel::class.java]
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                watchViewModel.actionNotices.collect { notice ->
                    renderNotice(notice)
                }
            }
        }
        val commentsScenario = if (BuildConfig.DEBUG) CommentsScenario.parse(intent.getStringExtra(EXTRA_COMMENTS_SCENARIO)) else CommentsScenario.Content
        commentsViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                require(modelClass == CommentsViewModel::class.java)
                val repository = ContentSource.fixtureCatalog?.takeIf { fixtures }?.comments(commentsScenario) ?: sources.comments()
                return CommentsViewModel(repository, extras.createSavedStateHandle(), videoId, loadOnStart = fixtures) as T
            }
        })[CommentsViewModel::class.java]
        bindCommentNotices(commentsViewModel)
        if (!fixtures) observeAccountChanges {
            watchViewModel.refreshSession()
            commentsViewModel.refreshSession()
        }
        chatViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                require(modelClass == LiveChatViewModel::class.java)
                return LiveChatViewModel(
                    if (fixtures) null else MediaLiveChatGateway(sources.client, MediaSession::coreSession),
                    signedIn = fixtures || MediaSession.signedIn()) as T
            }
        })[LiveChatViewModel::class.java]
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                chatViewModel.actionNotices.collect { notice -> renderNotice(notice) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                chatViewModel.authorizationRequests.collect { request ->
                    if (chatViewModel.authorizationIsCurrent(request)) chatAuthorizationLauncher.launch(
                        Intent(this@WatchActivity, SignInActivity::class.java))
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    inPip.collect { pip -> playerViewModel.setPipActive(pip) }
                } finally {
                    playerViewModel.setPipActive(false)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    combine(watchViewModel.uiState, playerViewModel.uiState,
                        MediaSession.changes, inPip) { watch, player, _, pip ->
                        val session = MediaSession.snapshot()
                        chatViewModel.updateSession(fixtures || session.signedIn, session.generation)
                        liveChatTarget(
                            (watch.content as? WatchContent.Ready)?.page?.video, player.isLive,
                            watch.commentsOpen, watch.searchOpen, player.fullscreen, pip,
                        )
                    }.distinctUntilChanged().collect { target ->
                        when {
                            target == null -> chatViewModel.close()
                            target.replay -> chatViewModel.openReplay(target.key) {
                                playerViewModel.positionState.value
                            }
                            else -> chatViewModel.open(target.key, target.messageParams)
                        }
                    }
                } finally { chatViewModel.close() }
            }
        }
        if (savedInstanceState == null && BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_OPEN_COMMENTS, false)) {
            watchViewModel.onAction(WatchAction.OpenComments(videoId))
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                commentsViewModel.navigationRequests.collect { request ->
                    lastCommentRequest = request
                    when (request) {
                        is CommentNavigationRequest.OpenAuthor -> launchNavigation(ChannelActivity.intent(this@WatchActivity, request.channelId))
                        is CommentNavigationRequest.OpenLink -> openCommentLink(request.link, playerViewModel)
                        // Writes are handled in CommentsViewModel; no `else` so new request types fail to compile.
                        is CommentNavigationRequest.SubmitComment, is CommentNavigationRequest.SubmitReply,
                        is CommentNavigationRequest.EditComment, is CommentNavigationRequest.DeleteComment,
                        is CommentNavigationRequest.LikeComment, is CommentNavigationRequest.DislikeComment,
                        is CommentNavigationRequest.ReportComment, is CommentNavigationRequest.OpenCommentMenu,
                        is CommentNavigationRequest.OpenReplyMenu -> Unit
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                watchViewModel.navigationRequests.collect { request ->
                    lastNavigationRequest = request
                    when (request) {
                        is WatchNavigationRequest.Channel -> launchNavigation(ChannelActivity.intent(this@WatchActivity, request.channelId))
                        is WatchNavigationRequest.Search -> launchNavigation(SearchResultsActivity.intent(this@WatchActivity, request.query))
                        is WatchNavigationRequest.Watch -> launchNavigation(intent(this@WatchActivity, request.videoId)
                            .apply { request.startSeconds?.let { putExtra(EXTRA_START_SECONDS, it) } })
                        is WatchNavigationRequest.SeekTo -> playerViewModel.onSeek(request.seconds * 1000)
                        is WatchNavigationRequest.OpenLink -> openDescriptionLink(request.url)
                        is WatchNavigationRequest.OpenVerification -> verificationLauncher.launch(
                            Intent(this@WatchActivity, TrafficVerificationActivity::class.java)
                                .putExtra(TrafficVerificationActivity.EXTRA_CHALLENGE, request.challengeUrl))
                        WatchNavigationRequest.VoiceSearch -> if (!fixtures) openVoiceSearch()
                        is WatchNavigationRequest.Share -> shareGateway.share(request.videoId)
                        is WatchNavigationRequest.Download -> {
                            val page = (watchViewModel.uiState.value.content as? WatchContent.Ready)?.page
                            val video = page?.video?.takeIf { it.id == request.videoId }
                            val related = page?.related?.firstOrNull { it.id == request.videoId }
                            val source = VideoShare.urlFor(request.videoId) ?: return@collect
                            val spec = DownloadEntries.single(
                                source,
                                video?.title ?: related?.title.orEmpty(),
                                video?.channel ?: related?.channel,
                                null,
                            )
                            lastDownloadSpec = spec
                            if (spec != null && launchDownload) DownloadEntries.show(this@WatchActivity, spec)
                        }
                        is WatchNavigationRequest.Queue -> {
                            val page = (watchViewModel.uiState.value.content as? WatchContent.Ready)?.page
                            val video = page?.video?.takeIf { it.id == request.videoId }
                            val related = page?.related?.firstOrNull { it.id == request.videoId }
                            val canonicalId = VideoShare.urlFor(request.videoId)?.substringAfterLast('/') ?: return@collect
                            val item = QueueItem(
                                videoId = canonicalId,
                                title = (video?.title ?: related?.title).orEmpty().ifBlank { request.videoId },
                                author = video?.channel ?: related?.channel,
                            )
                            lastQueuedItem = item
                            playerViewModel.onQueueAdd(item)
                            showMessage(getString(R.string.queue_item_added))
                        }
                        is WatchNavigationRequest.OpenWith -> shareGateway.openWith(request.videoId)
                        // VM runs production writes itself; no `else` so new request types fail to compile.
                        is WatchNavigationRequest.Comments -> commentsViewModel.startLoading()
                        WatchNavigationRequest.PageMenu,
                        is WatchNavigationRequest.Like, is WatchNavigationRequest.Dislike,
                        is WatchNavigationRequest.Subscribe, is WatchNavigationRequest.SaveToWatchLater,
                        is WatchNavigationRequest.SaveToPlaylist, is WatchNavigationRequest.CreatePlaylist,
                        is WatchNavigationRequest.Feedback -> Unit
                    }
                }
            }
        }
        if (!fixtures) {
            AppLog.detail(AppLog.Category.PLAYER, "startup.watch_setup",
                mapOf("duration_ms" to SystemClock.elapsedRealtime() - createAt))
            val runtimeAt = SystemClock.elapsedRealtime()
            (application as App).startMediaRuntime()
            AppLog.detail(AppLog.Category.PLAYER, "startup.media_runtime",
                mapOf("duration_ms" to SystemClock.elapsedRealtime() - runtimeAt))
            if (!watchViewModel.uiState.value.filtered) playerViewModel.openVideo(watchViewModel.uiState.value.videoId,
                if (savedInstanceState == null) intent.startSecondsExtra() else null)
            // Recommendations are foreground content. Their request starts alongside playback.
            watchViewModel.startLoading()
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    watchViewModel.uiState.map { it.videoId to it.filtered }.distinctUntilChanged()
                        .collect { (id, filtered) ->
                            if (filtered && playerViewModel.uiState.value.videoId == id) playerViewModel.stopPlayback()
                            if (filtered) {
                                commentsViewModel.cancelTransient()
                                chatViewModel.close()
                            }
                        }
                }
            }
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    watchViewModel.uiState.map { it.videoId }.distinctUntilChanged().collectLatest { currentVideoId ->
                        // Only optional aggregate counts, avatar repair and runtime warm-up yield
                        // to first media IO; page loading above never waits for this gate.
                        withTimeoutOrNull(3_000) {
                            playerViewModel.uiState.first {
                                it.videoId == currentVideoId && (it.firstFrameRendered || it.error != null && !it.loading)
                            }
                        }
                        watchViewModel.allowOptionalReads(currentVideoId)
                        val prefs = KoinJavaComponent.getKoin().get<ExtensionManager>()
                        if (!prefs.isEnabled(PreferenceKeys.DATA_SAVER)) {
                            commentsViewModel.startLoading()
                            if (MediaSession.signedIn()) {
                                launch { runCatching { sources.library().playlists() } }
                            }
                        }
                        if (MediaSession.signedIn()) {
                            delay(2_000)
                            val provider = KoinJavaComponent.getKoin().getOrNull<ActionAttestationProvider>()
                            (provider as? AndroidActionAttestationProvider)
                                ?.prewarm(Constants.userAgent(), MediaSession.snapshot().generation)
                        }
                    }
                }
            }
            // Progress reporting is session-owned (PlaybackWatchReporting): this activity only
            // publishes the loaded page's metadata, so reporting keeps running after the
            // activity stops while playback continues in PiP or the mini player.
            val reporting = KoinJavaComponent.getKoin()
                .get<PlaybackWatchReporting>()
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    // Only real pages publish: a Loading transition (reload, video switch)
                    // must not stop the reporting of the still-playing session.
                    watchViewModel.uiState.map { (it.content as? WatchContent.Ready)?.page?.video }
                        .distinctUntilChanged()
                        .collect { video -> if (video != null) reporting.publish(video.toReportingVideo()) }
                }
            }
            var lastObservedPlayerId: String? = if (watchViewModel.uiState.value.filtered) {
                playerViewModel.uiState.value.videoId
            } else null
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    playerViewModel.uiState.collect { playback ->
                        val id = playback.videoId
                        if (id != null && id != lastObservedPlayerId && id != watchViewModel.uiState.value.videoId) {
                            watchViewModel.selectVideo(id)
                            commentsViewModel.selectVideo(id)
                        }
                        lastObservedPlayerId = id
                    }
                }
            }
        }
        if (!fixtures) lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    commentsViewModel.uiState,
                    watchViewModel.uiState.map { it.videoId to (it.content is WatchContent.Ready) }.distinctUntilChanged(),
                ) { comments, _ -> comments }.collect { commentsState ->
                    val content = commentsState.content
                    val first = (content as? CommentsContent.Ready)?.threads?.firstOrNull()
                    watchViewModel.updateCommentsPreview(commentsState.videoId, when (content) {
                        CommentsContent.Loading -> WatchCommentsStatus.Loading
                        CommentsContent.Empty -> WatchCommentsStatus.Empty
                        CommentsContent.Disabled -> WatchCommentsStatus.Disabled
                        CommentsContent.Failed -> WatchCommentsStatus.Failed
                        is CommentsContent.Ready -> WatchCommentsStatus.Ready
                    }, commentsState.total, WatchComment(
                        first?.author?.displayName.orEmpty(), first?.body.orEmpty(), first?.author?.artwork.orEmpty()))
                }
            }
        }
        setAppContent {
            val pip by inPip.collectAsStateWithLifecycle()
            val playerViewModel: PlayerViewModel = koinInject()
            val livePlayerState by playerViewModel.uiState.collectAsStateWithLifecycle()
            val playerState = livePlayerState.withWatchPresentation(miniHandoffState)
            LaunchedEffect(livePlayerState.videoId, livePlayerState.visible, miniHandoffPending) {
                if (miniHandoffPending && (miniHandoffState?.videoId != livePlayerState.videoId ||
                        !livePlayerState.visible)) cancelMiniHandoff()
            }
            val state by watchViewModel.uiState.collectAsStateWithLifecycle()
            LaunchedEffect(playerState.music, playerState.videoId, playerState.visible) {
                if (playerState.visible && playerState.isMusicPlayer && !playerState.mini && !pip) {
                    startActivity(MusicPlayerActivity.intent(this@WatchActivity))
                    finish()
                }
            }
            val fullscreen = playerState.fullscreen || pip
            val windowBackground = if (fullscreen) ComposeColor.Black
                else DesignTokens.Background
            // Android can expose the window while a fullscreen/PiP resize is
            // between content draws. Keep that backing color in the same mode.
            LaunchedEffect(fullscreen, windowBackground) {
                applyWatchWindowBackground(windowBackground.toArgb())
                applySystemBarStyle()
            }
            val commentsState by commentsViewModel.uiState.collectAsStateWithLifecycle()
            val commentsListState = rememberSaveable(commentsState.videoId, commentsState.sort, saver = LazyListState.Saver) { LazyListState() }
            val commentsPosition = remember(commentsListState) {
                commentsListState.firstVisibleItemIndex to commentsListState.firstVisibleItemScrollOffset
            }
            LaunchedEffect(commentsListState) {
                if (commentsPosition.first > 0 || commentsPosition.second > 0) {
                    snapshotFlow { commentsListState.layoutInfo.totalItemsCount }.first { it > 0 }
                    repeat(2) { withFrameNanos {} }
                    val itemCount = commentsListState.layoutInfo.totalItemsCount
                    if (itemCount > 0) commentsListState.scrollToItem(
                        commentsPosition.first.coerceAtMost(itemCount - 1), commentsPosition.second,
                    )
                }
            }
            LaunchedEffect(fullscreen, state.commentsOpen) {
                if (fullscreen && state.commentsOpen) {
                    commentsViewModel.onAction(CommentAction.CloseMenu)
                    watchViewModel.onAction(WatchAction.CloseComments)
                }
            }
            LaunchedEffect(fullscreen, state.overlay) {
                if (fullscreen && (state.overlay is WatchOverlay.ItemMenu || state.overlay is WatchOverlay.Save ||
                        state.overlay is WatchOverlay.Feedback)) {
                    watchViewModel.onAction(WatchAction.CloseOverlay)
                }
            }
            val closeComments = {
                commentsViewModel.onAction(CommentAction.CloseMenu)
                watchViewModel.onAction(WatchAction.CloseComments)
            }
            val back: () -> Unit = {
                when {
                    state.overlay is WatchOverlay.ItemMenu || state.overlay is WatchOverlay.Save ||
                        state.overlay is WatchOverlay.Feedback ->
                        watchViewModel.onAction(WatchAction.CloseOverlay)
                    state.searchOpen -> watchViewModel.onAction(WatchAction.CloseSearch)
                    state.commentsOpen && !fullscreen && commentsState.overlay != CommentsOverlay.None ->
                        commentsViewModel.onAction(CommentAction.CloseMenu)
                    state.commentsOpen && !fullscreen -> closeComments()
                    else -> when (PlayerUi.nextBackStep(playerState.locked, fullscreen)) {
                        PlayerUi.BackStep.Unlock -> playerViewModel.setLocked(false)
                        PlayerUi.BackStep.ExitFullscreen -> playerViewModel.setFullscreen(false)
                        PlayerUi.BackStep.BrowserBack -> finish()
                    }
                }
            }
            var revealingSource by remember { mutableStateOf(false) }
            var miniDragProgress by remember { mutableFloatStateOf(0f) }
            val contentFullscreenSwipe = remember { FullscreenSwipeHandle() }
            var committingBack by remember { mutableStateOf(false) }
            LaunchedEffect(miniHandoffPending) {
                if (!miniHandoffPending) committingBack = false
            }
            val localBack = state.overlay != WatchOverlay.None || state.searchOpen ||
                state.commentsOpen || playerState.locked || pip
            val miniEnabled = rememberContentPreference(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER, true)
            val previewBack = !localBack && !miniHandoffPending && !committingBack && playerState.visible &&
                !playerState.mini && (fullscreen || miniEnabled)
            val motionScale = LocalMotionScale.current
            val currentBack by rememberUpdatedState(back)
            BackHandler(enabled = localBack || miniHandoffPending || committingBack) {
                if (!committingBack) back()
            }
            PredictiveBackHandler(enabled = previewBack) { events ->
                // Android can deliver another Back before enabled updates on the next frame.
                if (committingBack || miniHandoffPending) {
                    events.collect {}
                    return@PredictiveBackHandler
                }
                var previewing = false
                try {
                    events.collect { event ->
                        if (motionScale > 0f) previewing = contentFullscreenSwipe.previewBack(event.progress) || previewing
                    }
                    if (previewing) {
                        contentFullscreenSwipe.end(true)
                        val current = playerViewModel.uiState.value
                        val committed = if (fullscreen) !current.fullscreen else current.mini || miniHandoffPending
                        committingBack = committed && !fullscreen
                        // A resize or preference change can invalidate the preview
                        // while the system still owns its final event.
                        if (!committed) currentBack()
                    } else currentBack()
                } catch (cancelled: CancellationException) {
                    if (previewing) contentFullscreenSwipe.end(false)
                    throw cancelled
                }
            }
            val contentPull = watchFullscreenPull(
                contentFullscreenSwipe, enabled = rememberContentPreference(PreferenceKeys.GESTURE_FULLSCREEN_WINDOWED, true) &&
                    !fullscreen && !pip && !playerState.mini && !playerState.locked &&
                    !state.searchOpen && !state.commentsOpen && state.overlay == WatchOverlay.None,
                playerBottomPx = { sheetPlayerBottomPx },
            )
            var fullscreenProgress by remember { mutableFloatStateOf(if (fullscreen) 1f else 0f) }
            val fullscreenCoversPage by remember { derivedStateOf { fullscreenProgress >= 1f } }
            val entryBounds = remember(transitionVersion) {
                WatchTransition.origin(intent)
                    .takeIf { savedInstanceState == null || transitionVersion > 0 }
            }
            val entryProgress = remember(transitionVersion) { mutableFloatStateOf(if (entryBounds == null) 1f else 0f) }
            val playerDrawn = remember(transitionVersion) { mutableStateOf(!waitForEntryDraw) }
            val miniRestoreFrame = remember(transitionVersion) {
                WatchTransition.miniRestoreFrame(intent)
            }
            val miniPicturePaint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
            val miniBridgeHost = LocalView.current
            val entering by remember(entryProgress, playerDrawn) {
                derivedStateOf { !playerDrawn.value || entryProgress.floatValue < 1f }
            }
            val pageProgress = {
                watchPageProgress(if (playerDrawn.value) entryProgress.floatValue else 0f,
                    if (revealingSource) miniDragProgress else 0f)
            }
            val sourceImage = remember(transitionVersion) { entryBackdrop?.asImageBitmap() }
            Box(Modifier.fillMaxSize().background(DesignTokens.Background)) {
                if ((revealingSource || entering) && sourceImage != null) Image(
                    sourceImage, contentDescription = null, modifier = Modifier.fillMaxSize().testTag("watch-mini-backdrop"),
                    contentScale = ContentScale.FillBounds)
                // First root draw can precede the player slot: bridge the backdrop gap at source
                // geometry, local to the entrance so a reverse reveal can't restore an old mini.
                if (!playerDrawn.value && miniRestoreFrame != null &&
                    miniRestoreFrame.frame.videoId == playerState.videoId && !miniRestoreFrame.frame.image.isRecycled) Canvas(
                    Modifier.fillMaxSize().testTag("watch-mini-entry-bridge"),
                ) {
                    val bounds = miniRestoreFrame.bounds.run { RectF(left, top, right, bottom) }
                    val video = miniRestoreFrame.videoBounds.run { RectF(left, top, right, bottom) }
                    val radius = MiniPlayerLayout.CORNER_DP * density
                    val clip = Path().apply {
                        addRoundRect(bounds, radius, radius, Path.Direction.CW)
                    }
                    val canvas = drawContext.canvas.nativeCanvas
                    val saved = canvas.save()
                    val position = IntArray(2).also(miniBridgeHost::getLocationInWindow)
                    canvas.translate(-position[0].toFloat(), -position[1].toFloat())
                    canvas.clipPath(clip)
                    canvas.drawColor(Color.BLACK)
                    canvas.drawBitmap(miniRestoreFrame.frame.image, null, video, miniPicturePaint)
                    canvas.restoreToCount(saved)
                }
                // Only the picture morphs. During pull-down/back collapse, fade the page
                // backdrop smoothly alongside the shrinking player so both happen together.
                Box(Modifier.fillMaxSize().graphicsLayer {
                    alpha = if (revealingSource && !entering) {
                        val rem = (1f - miniDragProgress).coerceIn(0f, 1f)
                        rem * rem * (1f - miniDragProgress * 0.2f).coerceAtLeast(0f)
                    } else {
                        pageProgress()
                    }
                }.background(DesignTokens.Background))
                // One stable overlay host interpolates between the page's slot and fullscreen so a
                // mode switch keeps the composition, SurfaceView and prepared media.
                val playerSlotBounds = remember { mutableStateOf<Rect?>(null) }
                val panelsCover = state.searchOpen || state.commentsOpen ||
                    state.overlay is WatchOverlay.ItemMenu || state.overlay is WatchOverlay.Save ||
                    state.overlay is WatchOverlay.Feedback
                BoxWithConstraints(Modifier.fillMaxSize()
                    .watchPageContent(fullscreenProgress = { fullscreenProgress }) { pageProgress() }
                    .then(if (revealingSource || fullscreenCoversPage) Modifier.clearAndSetSemantics {} else Modifier)
                    .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
                    val hideWatchControls = state.searchOpen || state.overlay is WatchOverlay.ItemMenu ||
                        state.overlay is WatchOverlay.Save || state.overlay is WatchOverlay.Feedback ||
                        (state.commentsOpen && !fullscreen && !WatchLayout.sidebar(maxWidth.value, maxHeight.value))
                    WatchScreen(
                        state = state,
                        onAction = watchViewModel::onAction,
                        onBack = { onBackPressedDispatcher.onBackPressed() },
                        modifier = Modifier.fillMaxSize().then(contentPull).then(
                            if (hideWatchControls) Modifier.clearAndSetSemantics {} else Modifier,
                        ),
                        fullscreen = fullscreen,
                        menuContent = {},
                        playerSlot = { slotModifier ->
                            Box(slotModifier.onGloballyPositioned { playerSlotBounds.value = it.boundsInRoot() })
                        },
                        sidebarCovered = state.commentsOpen && !fullscreen && !state.searchOpen,
                        drawBackground = false,
                        keepPlayerSlotInFullscreen = true,
                        showRelated = !rememberHideRelatedVideos(),
                    )
                }
                val miniStore: MiniPlayerStore = koinInject()
                val hostDensity = LocalDensity.current
                // Settle against the destination's measured chrome before handing
                // over; its toolbar and hidden navigation can differ from Watch.
                val miniHost = LocalView.current.rootView
                val browseDock = WatchTransition.browseMiniBounds()?.takeIf {
                    abs(it.width - miniHost.width) <= 2f && it.bottom <= miniHost.height
                }
                val miniTopInset = with(hostDensity) {
                    (browseDock?.top ?: WindowInsets.safeDrawing.getTop(this).toFloat())
                        .toDp().value.roundToInt()
                }
                val miniBottomInset = with(hostDensity) {
                    browseDock?.let { (miniHost.height - it.bottom).toDp().value.roundToInt() }
                        ?: (56 + WindowInsets.safeDrawing.getBottom(this).toDp().value.toInt())
                }
                val slot = playerSlotBounds.value
                MiniPlayerWindow(
                    screenWidthDp = LocalConfiguration.current.screenWidthDp,
                    bottomInsetDp = miniBottomInset,
                    topInsetDp = miniTopInset,
                    store = miniStore,
                    showStroke = playerState.controlsVisible,
                    onBackgroundTap = playerViewModel::onToggleControls,
                    mini = playerState.mini && !pip && (!miniHandoffPending || localMiniCollapse),
                    fillsWindow = fullscreen,
                    fullscreenSwipeEnabled = !pip,
                    fullscreenSwipeHandle = contentFullscreenSwipe,
                    embeddedLeftDp = slot?.let { with(hostDensity) { it.left.toDp().value.toInt() } } ?: 0,
                    embeddedTopDp = slot?.let { with(hostDensity) { it.top.toDp().value.toInt() } } ?: 0,
                    embeddedWidthDp = slot?.let { with(hostDensity) { it.width.toDp().value.toInt() } } ?: 0,
                    embeddedHeightDp = slot?.let { with(hostDensity) { it.height.toDp().value.toInt() } } ?: 0,
                    onFullscreenSwipe = { target ->
                        if (target) {
                            if (!playerViewModel.uiState.value.fullscreen) playerViewModel.onFullscreenToggle()
                        } else playerViewModel.onFullscreenSwipeExit()
                    },
                    onContentFullscreenPull = playerViewModel::setFullscreenManual,
                    onFullscreenSwipeRestore = playerViewModel::onFullscreenSwipeRestore,
                    onMiniSwipe = {
                        val current = playerViewModel.uiState.value
                        if (miniEnabled && current.visible && !current.mini && !current.fullscreen &&
                            playerViewModel.currentMediaKind == MediaKind.WATCH) finish()
                    },
                    onMiniTransitionStart = ::beginMiniCapture,
                    onMiniTransitionCancel = { if (!miniHandoffPending) cancelMiniHandoff() },
                    onBoundsChanged = {
                        playerWindowBounds = it
                        sheetPlayerBottomPx = if (fullscreen || playerState.mini || pip) 0 else it.bottom.toInt()
                    },
                    onMiniDragChanged = { revealingSource = it },
                    onMiniDragProgress = { miniDragProgress = it },
                    onMiniSettled = { bounds ->
                        afterMiniCollapse?.also { afterMiniCollapse = null }?.invoke(bounds)
                    },
                    initialBounds = entryBounds,
                    entryKey = transitionVersion,
                    entryAnimationReady = watchWindowFocused,
                    onEntryProgress = { entryProgress.floatValue = it },
                    onFullscreenProgress = { fullscreenProgress = it },
                    // Entrances without a thumbnail reveal only after real player bounds draw.
                    onReadyForDisplay = { playerDrawn.value = true },
                    onDismiss = playerViewModel::onMiniClose,
                    modifier = Modifier.then(if (panelsCover) Modifier.clearAndSetSemantics {} else Modifier),
                ) {
                    WatchPlayer(Modifier.fillMaxSize(), { onBackPressedDispatcher.onBackPressed() }, pip, presentationState = miniHandoffState,
                        chromeReveal = { watchPageReveal(pageProgress()) }, observeRotation = true,
                        onSurfaceChanged = {
                            if (playerSurface !== it && miniHandoffCapture != null) cancelMiniHandoff()
                            playerSurface = it
                        })
                }
                if (state.searchOpen) Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                    val query = state.draftQuery.trim()
                    val rows = rememberSearchRows(if (fixtures) null else sources.suggestions, query)
                    SearchPanel(
                        query = state.draftQuery,
                        suggestions = rows?.suggestions ?: if (query.isBlank()) emptyList() else listOf(query, "$query documentary", "$query music", "$query live"),
                        history = rows?.history.orEmpty(),
                        onRemoveHistory = rows?.onRemove,
                        onQueryChanged = { watchViewModel.onAction(WatchAction.QueryChanged(it)) },
                        onSubmit = { watchViewModel.onAction(WatchAction.SubmitSearch(it)); rows?.onSubmit?.invoke(it) },
                        onClose = { watchViewModel.onAction(WatchAction.CloseSearch) },
                        onVoiceSearch = { watchViewModel.onAction(WatchAction.VoiceSearch) },
                    )
                }
                if (state.commentsOpen && !fullscreen && !state.searchOpen) {
                    val chatTarget = liveChatTarget(
                        (state.content as? WatchContent.Ready)?.page?.video, playerState.isLive,
                        commentsOpen = true, searchOpen = false, fullscreen = false, pip = false,
                    )
                    if (chatTarget != null) {
                        val chatState by chatViewModel.uiState.collectAsStateWithLifecycle()
                        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
                            .imePadding()
                            .testTag("live-chat-panel-host")) {
                            LiveChatPanel(
                                state = chatState,
                                onAction = chatViewModel::onAction,
                                onClose = closeComments,
                            )
                        }
                    } else {
                        val commentCount = when (commentsState.content) {
                            CommentsContent.Empty -> "0"
                            CommentsContent.Disabled -> ""
                            else -> commentsState.total.ifBlank { (state.content as? WatchContent.Ready)?.page?.video?.commentCount.orEmpty() }
                        }
                        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                            .then(if (state.overlay is WatchOverlay.ItemMenu) Modifier.clearAndSetSemantics {} else Modifier)
                            .testTag("comments-panel-host")) {
                            CommentsPanel(
                                state = commentsState,
                                commentCount = commentCount,
                                onAction = commentsViewModel::onAction,
                                onClose = closeComments,
                                listState = commentsListState,
                            )
                        }
                    }
                }
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    WatchVideoMenu(state, watchViewModel::onAction)
                }
            }
            WriteProgressOverlay(watchViewModel.writes)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        NavigationTransitions.clearCloseOverride(this)
        val hasOrigin = WatchTransition.origin(intent) != null
        val prepared = WatchTransition.hasPreparedBackdrop(intent)
        if (prepared) entryBackdrop = WatchTransition.backdrop(intent)
        // A recommendation reuses this host: keep its browse destination without replaying the entrance.
        waitForEntryDraw = hasOrigin && prepared
        transitionVersion++
        val id = intent.getStringExtra(EXTRA_VIDEO_ID) ?: playerViewModel.uiState.value.videoId ?: return
        val provisional = WatchProvisionalStore.consume(id)
        watchViewModel.selectVideo(id, provisional)
        commentsViewModel.selectVideo(id)
        if (!fixtures) playerViewModel.openVideo(id, intent.startSecondsExtra())
    }

    override fun onResume() {
        super.onResume()
        NavigationTransitions.clearCloseOverride(this)
        cancelMiniHandoff()
        val playback = playerViewModel.uiState.value
        if (!fixtures || playback.visible && playback.mini && playback.videoId == watchViewModel.uiState.value.videoId)
            playerViewModel.openVideo(watchViewModel.uiState.value.videoId)
        playerViewModel.refreshPipAvailability()
        val prefs = KoinJavaComponent.getKoin().get<ExtensionManager>()
        watchViewModel.refreshVoteCounts(prefs.isEnabled(PreferenceKeys.ENABLE_SHOW_LIKES),
            prefs.isEnabled(PreferenceKeys.ENABLE_DISPLAY_DISLIKES))
    }

    override fun onDestroy() {
        cancelMiniHandoff()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        watchWindowFocused = hasFocus
    }

    private fun applyWatchWindowBackground(color: Int) {
        if (appliedWindowColor == color) return
        appliedWindowColor = color
        window.setBackgroundDrawable(ColorDrawable(color))
    }

    @Suppress("DEPRECATION")
    override fun applySystemBarStyle() {
        val fullscreen = playerViewModel.uiState.value.withWatchPresentation(miniHandoffState).fullscreen || inPip.value
        if (!fullscreen) {
            super.applySystemBarStyle()
            return
        }
        // Native resume/appearance callbacks and presentation changes share
        // this entry, so a temporarily visible fullscreen/PiP bar stays black.
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.BLACK
    }

    override fun finish() {
        handoffToMini(collapseBeforeNavigation = true) { prepared ->
            NavigationTransitions.finishPlayer(
                this,
                instantOrMini = prepared,
            ) {
                super.finish()
            }
        }
    }

    override fun startActivity(intent: Intent, options: Bundle?) {
        val target = intent.component?.takeIf { it.packageName == packageName }?.className
        val browse = target != null && runCatching {
            ContentActivity::class.java.isAssignableFrom(
                Class.forName(target, false, classLoader))
        }.getOrDefault(false)
        if (browse) handoffToMini { prepared ->
            super.startActivity(intent, if (prepared) ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle() else options)
        } else super.startActivity(intent, options)
    }

    /** Back keeps the live output through its collapse; new pages own their entry. */
    private fun handoffToMini(collapseBeforeNavigation: Boolean = false, navigate: (Boolean) -> Unit) {
        if (miniHandoffPending) return
        val state = playerViewModel.uiState.value
        val preferences = KoinJavaComponent.getKoin().get<ExtensionManager>()
        val bounds = playerWindowBounds
        if (!state.visible || state.mini || playerViewModel.currentMediaKind != MediaKind.WATCH ||
            inPip.value || bounds == null ||
            !preferences.isEnabled(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER)) {
            navigate(false)
            return
        }
        if (collapseBeforeNavigation && miniHandoffCapture == null) beginMiniCapture()
        miniHandoffPending = true
        val handoffVersion = ++miniHandoffVersion

        fun publishMini(settledBounds: Rect?) {
            if (handoffVersion != miniHandoffVersion) return
            val source = playerSurface
            val claim = source?.let(playerViewModel::surfaceClaim)
            val ticket = miniHandoffCapture.takeIf { collapseBeforeNavigation }
            val cancelled = {
                if (handoffVersion == miniHandoffVersion) cancelMiniHandoff()
            }
            val ready: () -> Unit = ready@{
                if (isDestroyed || isFinishing || handoffVersion != miniHandoffVersion) return@ready
                val current = playerViewModel.uiState.value
                if (current.videoId != state.videoId || !current.visible || current.mini ||
                    playerSurface !== source || ticket == null && source?.let(playerViewModel::surfaceClaim) != claim) {
                    cancelMiniHandoff()
                    return@ready
                }
                if (!preferences.isEnabled(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER)) {
                    cancelMiniHandoff()
                    navigate(false)
                    return@ready
                }
                if (settledBounds != null) WatchTransition.settleMiniAt(settledBounds)
                else WatchTransition.beginMiniEntry(playerWindowBounds ?: bounds)
                // Publication lets STARTED browse hosts attach. Keep this in the
                // same main-thread callback as navigation, after capturing the live source.
                playerViewModel.enterMiniPlayer()
                lifecycleScope.launch {
                    // Submit the retained picture before finishing exposes the replacement window.
                    withTimeoutOrNull(350L) {
                        awaitWindowFrame(window.decorView)
                    }
                    if (!isDestroyed && !isFinishing && handoffVersion == miniHandoffVersion)
                        navigate(true)
                }
            }
            if (ticket != null) ticket.complete(ready, cancelled)
            else playerViewModel.prepareWindowHandoff(source, onCancelled = cancelled, onReady = ready)
        }
        if (collapseBeforeNavigation) {
            // This window can collapse without publishing mini to the process.
            // Its live Surface keeps the decoder until the final picture is captured.
            localMiniCollapse = true
            miniHandoffState = state.copy(mini = true, fullscreen = false)
            afterMiniCollapse = ::publishMini
        } else {
            miniHandoffState = state
            publishMini(null)
        }
    }

    private fun beginMiniCapture() {
        if (miniHandoffPending) return
        val state = playerViewModel.uiState.value
        if (!state.visible || state.mini || state.fullscreen || inPip.value ||
            playerViewModel.currentMediaKind != MediaKind.WATCH ||
            !KoinJavaComponent.getKoin().get<ExtensionManager>()
                .isEnabled(PreferenceKeys.ENABLE_IN_APP_MINI_PLAYER)) return
        val previous = miniHandoffCapture
        miniHandoffCapture = null
        previous?.cancel()
        miniHandoffCapture = playerViewModel.beginWindowHandoff(playerSurface)
    }

    private fun cancelMiniHandoff() {
        miniHandoffVersion++
        miniHandoffPending = false
        localMiniCollapse = false
        miniHandoffState = null
        afterMiniCollapse = null
        val capture = miniHandoffCapture
        miniHandoffCapture = null
        capture?.cancel()
    }

    /**
     * Routes a description link: same-video seeks the player, YouTube goes through the
     * content-link boundary (parse already rejected lookalike hosts/credentials/non-https),
     * anything else opens an external browser.
     */
    private fun openDescriptionLink(url: String) {
        val link = ContentLink.parse(url)
        val currentId = playerViewModel.uiState.value.videoId
        if (link is ContentLink.Video && link.id == currentId) {
            if (playerViewModel.uiState.value.isLive != true) playerViewModel.onSeek((link.seconds ?: 0L) * 1000)
            return
        }
        if (link != null && openContentLink(url)) return
        if (link == null && Uri.parse(url).scheme?.lowercase() in setOf("http", "https")) {
            runCatching {
                val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                val browser = packageManager.queryIntentActivities(probe, 0).firstOrNull {
                    it.activityInfo.packageName != packageName
                }?.activityInfo?.packageName ?: error("No browser available")
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(browser))
            }.onFailure { renderNotice(AppNotice.Message("Couldn't open this link.")) }
        }
    }

    companion object {
        const val EXTRA_START_SECONDS = "watch_start_seconds"
        const val EXTRA_VIDEO_ID = "watch_video_id"
        const val EXTRA_SCENARIO = "watch_scenario"
        const val EXTRA_COMMENTS_SCENARIO = "watch_comments_scenario"
        const val EXTRA_OPEN_COMMENTS = "watch_open_comments"
        const val EXTRA_CHAT_KEY = "watch_chat_key"

        fun intent(context: Context, videoId: String, scenario: WatchScenario? = null) =
            Intent(context, WatchActivity::class.java)
                .putExtra(EXTRA_VIDEO_ID, videoId)
                .apply { if (scenario != null) putExtra(EXTRA_SCENARIO, scenario.argument) }

        /** Explicit start seconds from the launch intent: `hasExtra` separates "begin
            at 0" from "unspecified" (progress resume). Negative values are ignored. */
        fun Intent.startSecondsExtra(): Long? =
            if (hasExtra(EXTRA_START_SECONDS)) getLongExtra(EXTRA_START_SECONDS, 0).takeIf { it >= 0 } else null

        /** Debug-only entry used by instrumentation tests to pin panel states. */
        fun commentsIntent(context: Context, videoId: String, comments: CommentsScenario, open: Boolean = true) =
            intent(context, videoId)
                .putExtra(EXTRA_COMMENTS_SCENARIO, comments.argument)
                .putExtra(EXTRA_OPEN_COMMENTS, open)
    }
}
