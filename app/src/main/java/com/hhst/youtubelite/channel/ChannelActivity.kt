package com.hhst.youtubelite.channel

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
import com.hhst.youtubelite.channel.data.ChannelScenario
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.channel.domain.ChannelAction
import com.hhst.youtubelite.channel.domain.ChannelContent
import com.hhst.youtubelite.channel.domain.ChannelNavigationRequest
import com.hhst.youtubelite.channel.domain.ChannelOverlay
import com.hhst.youtubelite.channel.presentation.ChannelScreen
import com.hhst.youtubelite.channel.presentation.ChannelViewModel
import com.hhst.youtubelite.core.TrafficVerificationActivity
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.music.MusicActivity
import com.hhst.youtubelite.music.MusicPlayerActivity
import com.hhst.youtubelite.navigation.openContentLink
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.playlist.PlaylistActivity
import com.hhst.youtubelite.post.PostCardActionHost
import com.hhst.youtubelite.post.PostDetailActivity
import com.hhst.youtubelite.share.ShareGateway
import com.hhst.youtubelite.shorts.ShortsActivity
import com.hhst.youtubelite.ui.ActivityMediaActionExecutor
import com.hhst.youtubelite.ui.ContentActivity
import com.hhst.youtubelite.ui.MediaActionItem
import com.hhst.youtubelite.ui.MediaActionKind
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.components.MainTabs
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.MenuBottomSheet
import com.hhst.youtubelite.ui.design.MenuSheetItem
import com.hhst.youtubelite.ui.design.labelResource
import com.hhst.youtubelite.ui.design.setAppContent
import com.hhst.youtubelite.ui.observeAccountChanges
import com.hhst.youtubelite.ui.observeAccountRestoration
import com.hhst.youtubelite.ui.observeLibraryChanges
import com.hhst.youtubelite.ui.renderNotice
import com.hhst.youtubelite.watch.WatchActivity
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent

class ChannelActivity : ContentActivity() {
    private val postCards = PostCardActionHost(this)
    lateinit var channelViewModel: ChannelViewModel
        private set
    var lastNavigationRequest: ChannelNavigationRequest? = null
        private set

    private val verificationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        // Cancelled verification keeps the banner; a completed one grants one retry.
        if (result.resultCode == RESULT_OK) channelViewModel.verificationCompleted(
            result.data?.getStringExtra(TrafficVerificationActivity.EXTRA_CHALLENGE))
    }
    val shareGateway: ShareGateway by lazy { ShareGateway(this) }

    private val itemMenuState = mutableStateOf<MediaActionItem?>(null)
    private var itemMenu: MediaActionItem?
        get() = itemMenuState.value
        set(value) { itemMenuState.value = value }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sources = KoinJavaComponent.getKoin().get<ContentRepositories>()
        val fixtures = ContentRepositories.fixtures(intent)
        enableThemedEdgeToEdge()
        val channelId = intent.getStringExtra(EXTRA_CHANNEL_ID)
        if (channelId.isNullOrBlank() && !fixtures) {
            // No identity and no fixture seam: rendering a default channel would fabricate content.
            finish()
            return
        }
        val resolvedChannelId = channelId ?: ContentSource.fixtureCatalog?.defaultChannelId.orEmpty()
        val scenario = if (BuildConfig.DEBUG) ChannelScenario.parse(intent.getStringExtra(EXTRA_SCENARIO)) else ChannelScenario.Content
        channelViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                require(modelClass == ChannelViewModel::class.java)
                val repository = ContentSource.fixtureCatalog?.takeIf { fixtures }?.channel(scenario) ?: sources.channel()
                return ChannelViewModel(repository, extras.createSavedStateHandle(), resolvedChannelId, scenario, if (fixtures) null else sources.videoActions) as T
            }
        })[ChannelViewModel::class.java]
        if (!fixtures) {
            postCards.bind()
            channelViewModel.updateSignedIn(MediaSession.optimisticSignedIn())
            observeAccountChanges {
                channelViewModel.updateSignedIn(MediaSession.optimisticSignedIn())
                channelViewModel.refreshSession()
            }
            observeAccountRestoration {
                channelViewModel.updateSignedIn(MediaSession.optimisticSignedIn())
            }
            observeLibraryChanges { channelViewModel.onAction(ChannelAction.Retry) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                channelViewModel.actionNotices.collect { notice ->
                    renderNotice(notice)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                channelViewModel.navigationRequests.collect { request ->
                    lastNavigationRequest = request
                    when (request) {
                        is ChannelNavigationRequest.Short -> launchNavigation(
                            ShortsActivity.intent(this@ChannelActivity, request.shortId, channelId = request.channelId))
                        is ChannelNavigationRequest.PostComments -> launchNavigation(
                            PostDetailActivity.intent(this@ChannelActivity, request.identity.channelId, request.identity.postId)
                                .putExtra(PostDetailActivity.EXTRA_OPEN_COMMENTS, true))
                        is ChannelNavigationRequest.Watch -> launchNavigation(WatchActivity.intent(this@ChannelActivity, request.videoId))
                        is ChannelNavigationRequest.Playlist -> launchNavigation(PlaylistActivity.intent(this@ChannelActivity, request.playlistId))
                        is ChannelNavigationRequest.SharePlaylist -> shareGateway.sharePlaylist(request.playlistId)
                        is ChannelNavigationRequest.Post -> launchNavigation(
                            PostDetailActivity.intent(this@ChannelActivity, request.identity.channelId, request.identity.postId)
                        )
                        is ChannelNavigationRequest.Destination -> MainTabs.intent(
                            this@ChannelActivity, MainTab.valueOf(request.destination.name), channelViewModel.uiState.value.signedIn)?.let {
                            launchNavigation(it)
                            finishForNavigation()
                        }
                        is ChannelNavigationRequest.LiveStream -> launchNavigation(WatchActivity.intent(this@ChannelActivity, request.videoId))
                        is ChannelNavigationRequest.Share -> shareGateway.shareChannel(resolvedChannelId)
                        is ChannelNavigationRequest.OpenLink -> openContentLink(request.url)
                        is ChannelNavigationRequest.OpenVerification -> verificationLauncher.launch(
                            Intent(this@ChannelActivity, TrafficVerificationActivity::class.java)
                                .putExtra(TrafficVerificationActivity.EXTRA_CHALLENGE, request.challengeUrl))
                        is ChannelNavigationRequest.PostFeedback -> if (!fixtures) {
                            postCards.rate(request.identity, request.liked)
                        }
                        is ChannelNavigationRequest.ItemMenu -> if (!fixtures) {
                            val ready = channelViewModel.uiState.value.content as? ChannelContent.Ready
                            val video = ready?.page?.let { page ->
                                (page.videos + page.homeShelves.flatMap { it.videos }).firstOrNull { it.id == request.videoId }
                            }
                            if (video != null) itemMenu = MediaActionItem(
                                video.id, video.title, ready.page.profile.name, video.artwork)
                        }
                        is ChannelNavigationRequest.Music -> {
                            val entry = request.entry
                            if (entry.videoId != null) {
                                entry.queueItem()?.let { item ->
                                    KoinJavaComponent.getKoin().get<PlayerViewModel>().startPlaylist(listOf(item), false)
                                    launchNavigation(MusicPlayerActivity.intent(this@ChannelActivity))
                                }
                            } else {
                                (entry.browseId ?: entry.playlistId?.let { "VL$it" })?.let { browse ->
                                    launchNavigation(MusicActivity.intent(this@ChannelActivity, browse, entry.params))
                                }
                            }
                        }
                        // Typed exits for fixture instrumentation: the VM already applied their local effects, production menu entries are hidden, and subscribe writes run in-VM — the host intentionally does nothing.
                        // No `else` branch: a new request type must fail to compile here.
                        is ChannelNavigationRequest.ChannelSearch,
                        is ChannelNavigationRequest.FullDescription,
                        is ChannelNavigationRequest.SectionMenu,
                        is ChannelNavigationRequest.ShortMenu,
                        is ChannelNavigationRequest.PostMenu,
                        is ChannelNavigationRequest.Subscribe -> Unit
                    }
                }
            }
        }
        setAppContent {
            val state by channelViewModel.uiState.collectAsStateWithLifecycle()
            val back = { if (state.overlay != ChannelOverlay.None) channelViewModel.onAction(ChannelAction.CloseOverlay) else finish() }
            BackHandler(enabled = state.overlay != ChannelOverlay.None, onBack = back)
            ChannelScreen(state, channelViewModel::onAction, onBack = { onBackPressedDispatcher.onBackPressed() },
                postInteractions = if (fixtures) null else postCards.interactions(),
                modifier = Modifier.fillMaxSize().background(DesignTokens.Background)
                    .windowInsetsPadding(WindowInsets.safeDrawing).imePadding())
            itemMenu?.let { item ->
                val executor = remember { ActivityMediaActionExecutor(this@ChannelActivity) }
                val items = MediaActionKind.entries.map { kind ->
                    MenuSheetItem(icon = when (kind) {
                        MediaActionKind.PlayNext -> AppIcon.PlayNext
                        MediaActionKind.Queue -> AppIcon.QueueAdd
                        MediaActionKind.Download -> AppIcon.Download
                        MediaActionKind.OpenWith -> AppIcon.OpenWith
                        MediaActionKind.Share -> AppIcon.Share
                        MediaActionKind.CopyLink -> null
                    }, label = stringResource(kind.labelResource), tag = "media-action-${kind.name}",
                        iconResource = if (kind == MediaActionKind.CopyLink) R.drawable.ic_copy else null,
                        dividerBefore = kind == MediaActionKind.Download)
                }
                MenuBottomSheet(items,
                    onDismiss = { itemMenu = null },
                    onSelect = { index ->
                        executor.execute(item, MediaActionKind.entries[index])
                        itemMenu = null
                    })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!ContentRepositories.fixtures(intent) && ::channelViewModel.isInitialized) {
            intent.getStringExtra(EXTRA_CHANNEL_ID)?.takeIf { it.isNotBlank() }?.let(channelViewModel::openChannel)
        }
    }

    companion object {
        const val EXTRA_CHANNEL_ID = "channel_id"
        const val EXTRA_SCENARIO = "channel_scenario"

        fun intent(context: Context, channelId: String, scenario: ChannelScenario? = null) =
            Intent(context, ChannelActivity::class.java)
                .putExtra(EXTRA_CHANNEL_ID, channelId)
                .apply { if (scenario != null) putExtra(EXTRA_SCENARIO, scenario.argument) }
    }
}
