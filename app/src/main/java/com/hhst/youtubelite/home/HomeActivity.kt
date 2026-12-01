package com.hhst.youtubelite.home

import android.annotation.SuppressLint

import android.content.Intent
import android.graphics.Color
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import com.hhst.youtubelite.channel.ChannelActivity
import com.hhst.youtubelite.core.TrafficVerificationActivity
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.PlaybackWatchReporting
import com.hhst.youtubelite.downloader.core.DownloadShareParser
import com.hhst.youtubelite.explore.ExploreActivity
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.extractor.Extractor
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.home.data.HomeScenario
import com.hhst.youtubelite.home.domain.*
import com.hhst.youtubelite.home.domain.HomeOverlay
import com.hhst.youtubelite.home.presentation.HomeScreen
import com.hhst.youtubelite.home.presentation.HomeViewModel
import com.liskovsoft.youtubeapi.videoinfo.V2.ledgerScope
import com.hhst.youtubelite.navigation.openContentLink
import com.hhst.youtubelite.navigation.FirstScreenRouting
import com.hhst.youtubelite.navigation.WatchTransition
import com.hhst.youtubelite.playlist.PlaylistActivity
import com.hhst.youtubelite.post.PostCardActionHost
import com.hhst.youtubelite.post.PostDetailActivity
import com.hhst.youtubelite.post.domain.PostIdentity
import com.hhst.youtubelite.search.SearchResultsActivity
import com.hhst.youtubelite.share.ShareGateway
import com.hhst.youtubelite.shorts.ShortsActivity
import com.hhst.youtubelite.ui.ActivityMediaActionExecutor
import com.hhst.youtubelite.ui.ContentActivity
import com.hhst.youtubelite.ui.MediaActionItem
import com.hhst.youtubelite.ui.MediaActionKind
import com.hhst.youtubelite.ui.NativeActivity
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.components.MainTabs
import com.hhst.youtubelite.ui.components.rememberSearchRows
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.WriteProgressOverlay
import com.hhst.youtubelite.ui.design.setAppContent
import com.hhst.youtubelite.ui.observeAccountChanges
import com.hhst.youtubelite.ui.observeAccountRestoration
import com.hhst.youtubelite.ui.renderNotice
import com.hhst.youtubelite.watch.WatchActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent
import com.hhst.youtubelite.home.presentation.HomeSnapshotIdentity
import com.hhst.youtubelite.ui.RootExitBackHandler

class HomeActivity : ContentActivity() {
    private val postCards = PostCardActionHost(this)
    private var deferUntilReturn = false
    private val homeReady = CompletableDeferred<HomeViewModel>()
    private var warmedCandidate: Pair<Long, String>? = null
    private var prewarmJob: Job? = null

    private fun isMeteredNetwork(): Boolean {
        val cm = applicationContext.getSystemService(ConnectivityManager::class.java)
        return runCatching { cm?.isActiveNetworkMetered == true }.getOrDefault(false)
    }

    private fun prewarmVideo(id: String) {
        if (KoinJavaComponent.getKoin().get<ExtensionManager>().isEnabled(PreferenceKeys.DATA_SAVER)) return
        if (isMeteredNetwork()) return
        val candidate = MediaSession.snapshot().generation to id
        if (warmedCandidate == candidate) return
        prewarmJob?.cancel()
        prewarmJob = lifecycleScope.launch {
            delay(PREWARM_DEBOUNCE_MS)
            if (isMeteredNetwork()) return@launch
            if (KoinJavaComponent.getKoin().get<ExtensionManager>().isEnabled(PreferenceKeys.DATA_SAVER)) return@launch
            val current = MediaSession.snapshot().generation to id
            if (warmedCandidate == current) return@launch
            warmedCandidate = current
            KoinJavaComponent.getKoin().get<Extractor>().warm(id)
        }
    }

    lateinit var homeViewModel: HomeViewModel
        private set
    val shareGateway: ShareGateway by lazy { ShareGateway(this) }
    var lastNavigationRequest: HomeNavigationRequest? = null
        private set

    private val verificationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        // Cancelled verification keeps the banner; a completed one grants one retry.
        if (result.resultCode == RESULT_OK) homeViewModel.verificationCompleted(
            result.data?.getStringExtra(TrafficVerificationActivity.EXTRA_CHALLENGE))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (FirstScreenRouting.isFreshLauncher(intent, savedInstanceState != null, isTaskRoot)) {
            val screen = KoinJavaComponent.getKoin().get<ExtensionManager>().firstScreen()
            if (screen != MainTab.Home) {
                val fixtures = ContentRepositories.fixtures(intent)
                val signedIn = if (fixtures) intent.getBooleanExtra(EXTRA_SIGNED_IN, false)
                    else MediaSession.optimisticSignedIn()
                MainTabs.intent(this, screen, signedIn)?.let { destination ->
                    destination.removeExtra(NativeActivity.EXTRA_TAB_NAVIGATION)
                    destination.removeExtra(NativeActivity.EXTRA_TAB_BACKWARD)
                    destination.putExtra(WatchTransition.INSTANT, true)
                    if (fixtures) destination.putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)
                    launchNavigation(destination)
                }
                finishForNavigation()
                return
            }
        }
        if (!ContentRepositories.fixtures(intent)) {
            postCards.bind()
            observeAccountChanges {
                if (::homeViewModel.isInitialized) refreshHomeSession()
            }
            observeAccountRestoration {
                if (::homeViewModel.isInitialized) {
                    refreshHomeSession()
                    if (!MediaSession.hasPendingSignIn()) homeViewModel.ensureInitialLoad()
                }
            }
        }
        deferUntilReturn = savedInstanceState == null && intent.getBooleanExtra(EXTRA_DEFER_HOME, false)
        if (!deferUntilReturn) initializeHome(savedInstanceState)
        // Register once per Activity, including a synthetic parent whose Home ViewModel is created only after its playback child exits.
        lifecycleScope.launch {
            val model = homeReady.await()
            val fixtures = ContentRepositories.fixtures(intent)
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { model.actionNotices.collect { renderNotice(it) } }
                launch { model.navigationRequests.collect { handleNavigation(it, fixtures) } }
            }
        }
    }

    // A synthetic parent installs this composition once on return; LaunchedEffect owns/cancels its collectors, so subsequent resumes cannot register another.
    @SuppressLint("RepeatOnLifecycleWrongUsage")
    private fun initializeHome(savedInstanceState: Bundle?) {
        if (::homeViewModel.isInitialized) return
        val sources = KoinJavaComponent.getKoin().get<ContentRepositories>()
        val fixtures = ContentRepositories.fixtures(intent)
        enableThemedEdgeToEdge()
        val scenario = if (fixtures) HomeScenario.parse(intent.getStringExtra(EXTRA_SCENARIO)) else HomeScenario.Loading
        homeViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                require(modelClass == HomeViewModel::class.java)
                val repository = ContentSource.fixtureCatalog?.takeIf { fixtures }?.home(scenario) ?: sources.home()
                return HomeViewModel(repository, extras.createSavedStateHandle(), scenario, loadOnStart = !fixtures && !MediaSession.hasPendingSignIn(), if (fixtures) null else sources.saves, if (fixtures) null else sources.avatars,
                    if (fixtures) null else sources.snapshots,
                    { MediaSession.expectedAccountId() ?: "visitor" },
                    reportSignal = if (fixtures) null else {
                        { KoinJavaComponent.getKoin()
                            .get<PlaybackWatchReporting>().anonymousReportSignal.value }
                    },
                    warm = if (fixtures) {
                        {}
                    } else {
                        // Browsing time pays for the tap: warm the head bytes playback reads so the first frame does not wait on the network.
                        { id ->
                            prewarmVideo(id)
                        }
                    }, snapshotIdentity = if (fixtures) { { null } } else {
                        {
                            val context = MediaSession.snapshot()
                            when {
                                MediaSession.privateBrowsing() || MediaSession.hasPendingSignIn() -> null
                                else -> HomeSnapshotIdentity(
                                    context.copy(generation = 0).ledgerScope(),
                                    context.language, context.region)
                            }
                        }
                    }) as T
            }
        })[HomeViewModel::class.java]
        // A deferred parent may have missed identity notifications before its VM existed.
        if (!fixtures) refreshHomeSession()
        if (fixtures && intent.hasExtra(EXTRA_SIGNED_IN)) homeViewModel.setSignedInPreview(intent.getBooleanExtra(EXTRA_SIGNED_IN, false))
        setAppContent {
            val state by homeViewModel.uiState.collectAsStateWithLifecycle()
            BackHandler(enabled = state.overlay != HomeOverlay.None) {
                homeViewModel.onAction(HomeAction.CloseOverlay)
            }
            RootExitBackHandler(enabled = state.overlay == HomeOverlay.None)
            HomeScreen(state, homeViewModel::onAction, Modifier.fillMaxSize().background(DesignTokens.Background)
                .windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
                searchRows = rememberSearchRows(
                    if (fixtures || state.overlay != HomeOverlay.Search) null else sources.suggestions,
                    state.query.trim()),
                onWarmCandidate = if (fixtures) null else ::prewarmVideo,
                postInteractions = if (fixtures) null else postCards.interactions())
            WriteProgressOverlay(homeViewModel.writes)
        }
        if (savedInstanceState == null) receiveLink(intent)
        homeReady.complete(homeViewModel)
    }

    private fun handleNavigation(request: HomeNavigationRequest, fixtures: Boolean) {
        lastNavigationRequest = request
        when (request) {
            is HomeNavigationRequest.OpenLink -> openContentLink(request.url)
            HomeNavigationRequest.VoiceSearch -> if (!fixtures) openVoiceSearch()
            is HomeNavigationRequest.Search -> launchNavigation(SearchResultsActivity.intent(this, request.query))
            is HomeNavigationRequest.Watch -> launchNavigation(WatchActivity.intent(this, request.videoId))
            is HomeNavigationRequest.Shorts -> launchNavigation(
                ShortsActivity.intent(this, request.itemId))
            is HomeNavigationRequest.Channel -> launchNavigation(ChannelActivity.intent(this, request.channelId))
            is HomeNavigationRequest.Playlist -> launchNavigation(
                PlaylistActivity.intent(this, request.playlistId))
            is HomeNavigationRequest.OpenPost -> launchNavigation(PostDetailActivity.intent(this, request.channelId, request.postId))
            is HomeNavigationRequest.MenuAction -> if (request.action == FeedMenuAction.Share) {
                shareGateway.share(request.itemId)
            } else if (!fixtures && request.action in setOf(FeedMenuAction.Queue, FeedMenuAction.Download)) {
                val feed = (homeViewModel.uiState.value.content as? HomeContent.Feed)?.page
                val video = feed?.items?.filterIsInstance<FeedItem.Video>()?.firstOrNull { it.id == request.itemId }
                ActivityMediaActionExecutor(this).execute(
                    MediaActionItem(request.itemId, video?.title.orEmpty(), video?.author.orEmpty(), video?.artwork.orEmpty()),
                    if (request.action == FeedMenuAction.Queue) MediaActionKind.Queue else MediaActionKind.Download)
            }
            is HomeNavigationRequest.PostFeedback -> if (!fixtures) postCards.rate(
                PostIdentity(request.channelId, request.postId), request.like)
            is HomeNavigationRequest.OpenVerification -> verificationLauncher.launch(
                Intent(this, TrafficVerificationActivity::class.java)
                    .putExtra(TrafficVerificationActivity.EXTRA_CHALLENGE, request.challengeUrl))
            is HomeNavigationRequest.Explore -> launchNavigation(ExploreActivity.intent(this))
            is HomeNavigationRequest.Destination -> if (request.destination != HomeDestination.Home) {
                MainTabs.intent(this,
                    MainTab.valueOf(request.destination.name),
                    homeViewModel.uiState.value.signedInPreview)?.let(::launchNavigation)
            }
            // Save writes run in the ViewModel; fixture feedback/comments exits stay recorded requests. New request types must be handled here.
            is HomeNavigationRequest.SaveToWatchLater, is HomeNavigationRequest.SaveToPlaylist,
            is HomeNavigationRequest.CreatePlaylist, is HomeNavigationRequest.Feedback,
            is HomeNavigationRequest.PostComments -> Unit
        }
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        if (!::homeViewModel.isInitialized) {
            if (deferUntilReturn) return
            initializeHome(null)
        }
        refreshHomeSession()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isFinishing && !deferUntilReturn && !::homeViewModel.isInitialized) {
            initializeHome(null)
            refreshHomeSession()
        }
    }

    override fun onStop() {
        super.onStop()
        prewarmJob?.cancel()
        prewarmJob = null
        // A synthetic parent can briefly gain focus during startActivities; only a return from its playback child should initialize the home feed.
        deferUntilReturn = false
    }

    private fun refreshHomeSession() {
        if (!ContentRepositories.fixtures(intent)) {
            val session = MediaSession.snapshot()
            homeViewModel.updateSession(session.signedIn || MediaSession.hasPendingSignIn(), session.generation,
                MediaSession.cachedAvatar())
            homeViewModel.onForeground()
            if (!MediaSession.hasPendingSignIn()) homeViewModel.ensureInitialLoad()
        }
        val preferences = KoinJavaComponent.getKoin().get<ExtensionManager>()
        homeViewModel.setHideShorts(preferences.isEnabled(PreferenceKeys.ENABLE_HIDE_SHORTS))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!::homeViewModel.isInitialized) initializeHome(Bundle())
        if (ContentRepositories.fixtures(intent) && intent.hasExtra(EXTRA_SIGNED_IN)) homeViewModel.setSignedInPreview(intent.getBooleanExtra(EXTRA_SIGNED_IN, false))
        receiveLink(intent)
    }

    private fun receiveLink(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW && intent.action != Intent.ACTION_SEND) return
        val link = DownloadShareParser.extractUrl(intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT)) ?: return
        homeViewModel.onAction(HomeAction.Navigate(HomeNavigationRequest.OpenLink(link)))
    }

    companion object {
        const val EXTRA_SCENARIO = "home_scenario"
        const val EXTRA_SIGNED_IN = "signed_in_preview"
        const val EXTRA_DEFER_HOME = "defer_home_until_visible"
        private const val PREWARM_DEBOUNCE_MS = 1_200L
    }
}
