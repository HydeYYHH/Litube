package com.hhst.youtubelite.subscriptions

import android.content.Context
import android.content.Intent
import com.hhst.youtubelite.core.PageSnapshotIdentity
import com.hhst.youtubelite.music.openMusic
import android.graphics.Color
import android.os.Bundle

import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import com.hhst.youtubelite.BuildConfig
import com.hhst.youtubelite.R
import com.hhst.youtubelite.account.SignInFlow
import com.hhst.youtubelite.channel.ChannelActivity
import com.hhst.youtubelite.core.TrafficVerificationActivity
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.home.domain.FeedMenuAction
import com.hhst.youtubelite.home.domain.FeedMenuKind
import com.hhst.youtubelite.home.presentation.LoadingSpinner
import com.hhst.youtubelite.saves.domain.NewPlaylistDraft
import com.hhst.youtubelite.saves.presentation.NewPlaylistSheet
import com.hhst.youtubelite.saves.presentation.SaveSheetLive
import com.hhst.youtubelite.saves.presentation.SaveToPlaylistSheet
import com.hhst.youtubelite.search.SearchResultsActivity
import com.hhst.youtubelite.share.ShareGateway
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.subscriptions.data.SubscriptionsScenario
import com.hhst.youtubelite.subscriptions.domain.SubscriptionsAction
import com.hhst.youtubelite.subscriptions.domain.SubscriptionsContent
import com.hhst.youtubelite.subscriptions.domain.SubscriptionsNavigationRequest

import com.hhst.youtubelite.subscriptions.domain.SubscriptionsOverlay
import com.hhst.youtubelite.subscriptions.presentation.SubscriptionsScreen
import com.hhst.youtubelite.subscriptions.presentation.SubscriptionsViewModel
import com.hhst.youtubelite.ui.ActivityMediaActionExecutor
import com.hhst.youtubelite.ui.ContentActivity
import com.hhst.youtubelite.ui.MediaActionItem
import com.hhst.youtubelite.ui.MediaActionKind
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.RootExitBackHandler
import com.hhst.youtubelite.ui.components.MainTabs
import com.hhst.youtubelite.ui.components.rememberSearchRows
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.MenuBottomSheet
import com.hhst.youtubelite.ui.design.MenuSheetItem
import com.hhst.youtubelite.ui.design.SearchPanel
import com.hhst.youtubelite.ui.design.WriteProgressOverlay
import com.hhst.youtubelite.ui.design.labelResource
import com.hhst.youtubelite.ui.design.setAppContent
import com.hhst.youtubelite.ui.observeAccountChanges
import com.hhst.youtubelite.ui.observeAccountRestoration
import com.hhst.youtubelite.ui.observeLibraryChanges
import com.hhst.youtubelite.ui.renderNotice
import com.hhst.youtubelite.watch.WatchActivity
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent

class SubscriptionsActivity : ContentActivity() {
    lateinit var subscriptionsViewModel: SubscriptionsViewModel
        private set
    var lastNavigationRequest: SubscriptionsNavigationRequest? = null
        private set

    val shareGateway: ShareGateway by lazy { ShareGateway(this) }

    private val verificationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        // Cancelled verification keeps the banner; a completed one grants one retry.
        if (result.resultCode == RESULT_OK) subscriptionsViewModel.verificationCompleted(
            result.data?.getStringExtra(TrafficVerificationActivity.EXTRA_CHALLENGE))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sources = KoinJavaComponent.getKoin().get<ContentRepositories>()
        val fixtures = ContentRepositories.fixtures(intent)
        enableThemedEdgeToEdge()
        val signedIn = if (fixtures) intent.getBooleanExtra(EXTRA_SIGNED_IN, false) else MediaSession.optimisticSignedIn()
        val scenario = if (BuildConfig.DEBUG) SubscriptionsScenario.parse(intent.getStringExtra(EXTRA_SCENARIO)) else SubscriptionsScenario.Content
        subscriptionsViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                require(modelClass == SubscriptionsViewModel::class.java)
                val repository = ContentSource.fixtureCatalog?.takeIf { fixtures }?.subscriptions(scenario) ?: sources.subscriptions()
                return SubscriptionsViewModel(repository, extras.createSavedStateHandle(), scenario, signedIn,
                    if (fixtures) null else sources.saves,
                    snapshots = if (fixtures) null else sources.snapshots,
                    snapshotIdentity = if (fixtures) { { null } } else PageSnapshotIdentity::current) as T
            }
        })[SubscriptionsViewModel::class.java]
        if (!fixtures) {
            observeAccountChanges(::syncSession)
            observeAccountRestoration(::syncSession)
        }
        if (!fixtures) observeLibraryChanges { subscriptionsViewModel.onAction(SubscriptionsAction.Retry) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                subscriptionsViewModel.navigationRequests.collect { request ->
                    lastNavigationRequest = request
                    when (request) {
                        is SubscriptionsNavigationRequest.Music -> openMusic(request.entry)
                        is SubscriptionsNavigationRequest.MenuAction -> if (request.action == FeedMenuAction.Share) {
                            shareGateway.share(request.videoId)
                        } else if (!fixtures && request.action in setOf(FeedMenuAction.Queue, FeedMenuAction.Download)) {
                            val video = (subscriptionsViewModel.uiState.value.content as? SubscriptionsContent.Feed)?.page?.items?.firstOrNull { it.id == request.videoId }
                            ActivityMediaActionExecutor(this@SubscriptionsActivity).execute(
                                MediaActionItem(request.videoId, video?.title.orEmpty(), video?.author.orEmpty(), video?.artwork.orEmpty()),
                                if (request.action == FeedMenuAction.Queue) MediaActionKind.Queue else MediaActionKind.Download)
                        }

                        is SubscriptionsNavigationRequest.Watch -> launchNavigation(WatchActivity.intent(this@SubscriptionsActivity, request.videoId))
                        is SubscriptionsNavigationRequest.Channel -> launchNavigation(ChannelActivity.intent(this@SubscriptionsActivity, request.channelId))
                        is SubscriptionsNavigationRequest.Search -> launchNavigation(SearchResultsActivity.intent(this@SubscriptionsActivity, request.query))
                        SubscriptionsNavigationRequest.VoiceSearch -> if (!fixtures) openVoiceSearch()
                        is SubscriptionsNavigationRequest.Destination -> openTab(request.tab)
                        SubscriptionsNavigationRequest.SignIn -> SignInFlow.open(this@SubscriptionsActivity)
                        SubscriptionsNavigationRequest.Manage -> subscriptionsViewModel.onAction(SubscriptionsAction.ShowChannels)
                        is SubscriptionsNavigationRequest.OpenVerification -> verificationLauncher.launch(
                            Intent(this@SubscriptionsActivity, TrafficVerificationActivity::class.java)
                                .putExtra(TrafficVerificationActivity.EXTRA_CHALLENGE, request.challengeUrl))
                        // No `else`: a new request type must fail to compile here.
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                subscriptionsViewModel.actionNotices.collect { notice ->
                    renderNotice(notice)
                }
            }
        }
        setAppContent {
            val state by subscriptionsViewModel.uiState.collectAsStateWithLifecycle()
            val saveSheetState = subscriptionsViewModel.saveSheet?.state?.collectAsStateWithLifecycle()?.value
            val back: () -> Unit = {
                when {
                    subscriptionsViewModel.saveSheet?.state?.value != null -> {
                        subscriptionsViewModel.saveSheet?.dismiss()
                        Unit
                    }
                    state.overlay == SubscriptionsOverlay.Channels -> subscriptionsViewModel.onAction(SubscriptionsAction.CloseChannels)
                    state.overlay != SubscriptionsOverlay.None -> subscriptionsViewModel.onAction(SubscriptionsAction.CloseOverlay)
                    state.selectedChannel != null -> subscriptionsViewModel.onAction(SubscriptionsAction.SelectChannel(null))
                    else -> finish()
                }
            }
            val subOverlay = saveSheetState != null || state.overlay != SubscriptionsOverlay.None ||
                state.selectedChannel != null
            BackHandler(enabled = subOverlay, onBack = back)
            RootExitBackHandler(enabled = !subOverlay)
            SubscriptionsScreen(state, subscriptionsViewModel::onAction,
                modifier = Modifier.fillMaxSize().background(DesignTokens.Background)
                    .windowInsetsPadding(WindowInsets.safeDrawing).imePadding())
            subscriptionsViewModel.saveSheet?.let { sheet ->
                saveSheetState?.let { current ->
                    if (current.newPlaylist) NewPlaylistSheet(
                        draft = NewPlaylistDraft(current.title, current.description),
                        onDismiss = sheet::dismiss,
                        onDraftChange = { sheet.draftChanged(it.title, it.description) },
                        onSubmit = sheet::submitNewPlaylist,
                        pending = current.pending,
                    ) else SaveToPlaylistSheet(
                        playlists = emptyList(),
                        onDismiss = sheet::dismiss,
                        onSelect = {},
                        onNewPlaylist = sheet::openNewPlaylist,
                        live = SaveSheetLive(
                            choices = current.choices,
                            failed = current.choicesFailed,
                            pending = current.pending,
                            onToggle = sheet::toggle,
                            onRetry = sheet::retry,
                        ),
                    )
                }
            }
            if (state.overlay == SubscriptionsOverlay.Search) {
                val query = state.query.trim()
                val rows = rememberSearchRows(if (fixtures) null else sources.suggestions, query)
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                    SearchPanel(
                        query = state.query,
                        suggestions = rows?.suggestions ?: if (query.isBlank()) emptyList() else listOf(query, "$query documentary", "$query music", "$query live").distinct(),
                        history = rows?.history.orEmpty(),
                        onRemoveHistory = rows?.onRemove,
                        onQueryChanged = { subscriptionsViewModel.onAction(SubscriptionsAction.QueryChanged(it)) },
                        onSubmit = { subscriptionsViewModel.onAction(SubscriptionsAction.SubmitSearch(it)); rows?.onSubmit?.invoke(it) },
                        onClose = back,
                        onVoiceSearch = { subscriptionsViewModel.onAction(SubscriptionsAction.VoiceSearch) },
                    )
                }
            }
            (state.overlay as? SubscriptionsOverlay.Menu)?.let { menu ->
                // Production rows mirror the card's real capabilities: feedback rows appear only once its own (inline or get_panel) tokens were resolved; fixture menus keep the full typed row set.
                val target = (state.content as? SubscriptionsContent.Feed)
                    ?.page?.items?.firstOrNull { it.id == menu.videoId }
                val menuActions = if (state.live) buildList {
                    addAll(listOf(FeedMenuAction.Queue, FeedMenuAction.Download, FeedMenuAction.WatchLater,
                        FeedMenuAction.SaveToPlaylist, FeedMenuAction.Share))
                    if (!target?.notInterestedToken.isNullOrBlank()) add(FeedMenuAction.NotInterested)
                    if (!target?.dontRecommendToken.isNullOrBlank()) add(FeedMenuAction.DontRecommend)
                } else FeedMenuKind.Video.actions
                MenuBottomSheet(
                    items = menuActions.map { action ->
                        MenuSheetItem(action.icon(), stringResource(action.labelResource))
                    },
                    onDismiss = { subscriptionsViewModel.onAction(SubscriptionsAction.CloseOverlay) },
                    onSelect = { index ->
                        subscriptionsViewModel.onAction(SubscriptionsAction.MenuSelected(menuActions[index]))
                    },
                    paneTitle = stringResource(R.string.ui_video_actions),
                    header = if (state.menuLoading || state.menuFailed) ({
                        Box(Modifier.fillMaxSize().height(48.dp), contentAlignment = Alignment.Center) {
                            if (state.menuLoading) Box(Modifier.testTag("subscriptions-menu-loading")) {
                                LoadingSpinner()
                            } else AppText(
                                stringResource(R.string.retry),
                                size = 14, line = 20,
                                modifier = Modifier.testTag("subscriptions-menu-retry")
                                    .clickable(role = Role.Button) {
                                        subscriptionsViewModel.onAction(SubscriptionsAction.OpenMenu(menu.videoId))
                                    }.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }) else null,
                )
            }
            WriteProgressOverlay(subscriptionsViewModel.writes)
            subscriptionsViewModel.saveSheet?.let { WriteProgressOverlay(it.writes) }
        }
    }

    private fun FeedMenuAction.icon() = when (this) {
        FeedMenuAction.Queue -> AppIcon.QueueAdd
        FeedMenuAction.Download -> AppIcon.Download
        FeedMenuAction.WatchLater -> AppIcon.Clock
        FeedMenuAction.SaveToPlaylist -> AppIcon.Bookmark
        FeedMenuAction.Share -> AppIcon.Share
        FeedMenuAction.NotInterested -> AppIcon.Block
        FeedMenuAction.DontRecommend -> AppIcon.Close
        else -> AppIcon.Info
    }

    private fun openTab(tab: MainTab) {
        val intent = MainTabs.intent(this, tab, intent.getBooleanExtra(EXTRA_SIGNED_IN, false))
        if (intent != null) launchNavigation(intent)
    }

    override fun onResume() {
        super.onResume()
        syncSession()
        if (!ContentRepositories.fixtures(intent)) {
            subscriptionsViewModel.onForeground()
        }
    }

    private fun syncSession() {
        if (!ContentRepositories.fixtures(intent)) {
            MediaSession.snapshot().let {
                subscriptionsViewModel.updateSession(it.signedIn || MediaSession.hasPendingSignIn(), it.generation)
            }
        }
    }

    companion object {
        const val EXTRA_SIGNED_IN = "subscriptions_signed_in"
        const val EXTRA_SCENARIO = "subscriptions_scenario"

        fun intent(context: Context, signedIn: Boolean, scenario: SubscriptionsScenario? = null) =
            Intent(context, SubscriptionsActivity::class.java)
                .putExtra(EXTRA_SIGNED_IN, signedIn)
                .apply { if (scenario != null) putExtra(EXTRA_SCENARIO, scenario.argument) }
    }
}
