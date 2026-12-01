package com.hhst.youtubelite.playlist

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import com.hhst.youtubelite.ui.showMessage
import java.util.UUID
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.core.view.WindowCompat
import androidx.lifecycle.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import com.hhst.youtubelite.BuildConfig
import com.hhst.youtubelite.R
import com.hhst.youtubelite.channel.ChannelActivity
import com.hhst.youtubelite.core.TrafficVerificationActivity
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.downloader.core.BatchSnapshot
import com.hhst.youtubelite.downloader.core.BatchSource
import com.hhst.youtubelite.downloader.core.DownloadRequest

import com.hhst.youtubelite.downloader.ui.DownloadUi
import com.hhst.youtubelite.downloader.ui.DownloadUiStart
import com.hhst.youtubelite.extractor.VideoId
import com.hhst.youtubelite.music.MusicPlayerActivity
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.player.QueueItem
import com.hhst.youtubelite.playlist.data.*
import com.hhst.youtubelite.playlist.domain.*
import com.hhst.youtubelite.playlist.presentation.*
import com.hhst.youtubelite.saves.domain.NewPlaylistDraft
import com.hhst.youtubelite.saves.presentation.NewPlaylistSheet
import com.hhst.youtubelite.saves.presentation.SaveSheetLive
import com.hhst.youtubelite.saves.presentation.SaveToPlaylistSheet
import com.hhst.youtubelite.search.SearchResultsActivity
import com.hhst.youtubelite.share.ShareGateway
import com.hhst.youtubelite.ui.ContentActivity
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.components.MainTabs
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.WriteProgressOverlay
import com.hhst.youtubelite.ui.design.setAppContent
import com.hhst.youtubelite.ui.design.titleLabel
import com.hhst.youtubelite.ui.observeAccountChanges
import com.hhst.youtubelite.ui.renderNotice
import com.hhst.youtubelite.watch.WatchActivity
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent

class PlaylistActivity : ContentActivity() {
    lateinit var playlistViewModel: PlaylistViewModel
        private set
    var lastNavigationRequest: PlaylistNavigationRequest? = null
        private set

    private val verificationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        // Cancelled verification keeps the banner; a completed one grants one retry.
        if (result.resultCode == RESULT_OK) playlistViewModel.verificationCompleted(
            result.data?.getStringExtra(TrafficVerificationActivity.EXTRA_CHALLENGE))
    }
    val shareGateway: ShareGateway by lazy { ShareGateway(this) }
    private var downloadPending = false

    private fun downloadPlaylist() {
        val page = (playlistViewModel.uiState.value.content as? PlaylistContent.Ready)?.page ?: return
        val items = page.entries.mapNotNull { entry ->
            VideoId.parse(entry.videoId)?.let { id ->
                DownloadRequest(id, entry.title, entry.channel, entry.artwork)
            }
        }.distinctBy { it.videoId }
        if (items.isEmpty()) return
        val result = DownloadUi.showBatchConfirm(this,
            BatchSnapshot(
                BatchSource.PLAYLIST, page.summary.titleLabel(resources), items))
        if (result is DownloadUiStart.Rejected)
            showMessage(getString(R.string.playlist_too_large_to_download))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sources = KoinJavaComponent.getKoin().get<ContentRepositories>()
        val fixtures = ContentRepositories.fixtures(intent)
        enableEdgeToEdge(SystemBarStyle.dark(0xFF2D4F72.toInt()), SystemBarStyle.light(Color.WHITE, Color.WHITE))
        val playlistId = intent.getStringExtra(EXTRA_PLAYLIST_ID)
        if (playlistId.isNullOrBlank() && !fixtures) {
            // No identity and no fixture seam: rendering a default playlist would fabricate content.
            finish()
            return
        }
        val id = playlistId ?: ContentSource.fixtureCatalog?.defaultPlaylistId.orEmpty()
        val scenario = if (BuildConfig.DEBUG) PlaylistScenario.parse(intent.getStringExtra(EXTRA_SCENARIO)) else PlaylistScenario.Content
        playlistViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                require(modelClass == PlaylistViewModel::class.java)
                val repository = ContentSource.fixtureCatalog?.takeIf { fixtures }?.playlist(scenario) ?: sources.playlist()
                return PlaylistViewModel(repository, extras.createSavedStateHandle(), id, scenario, if (fixtures) null else sources.saves) as T
            }
        })[PlaylistViewModel::class.java]
        if (!fixtures) {
            fun syncSession() {
                MediaSession.snapshot().let {
                    playlistViewModel.updateSession(it.signedIn, it.generation)
                }
            }
            syncSession()
            observeAccountChanges(::syncSession)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                playlistViewModel.actionNotices.collect { notice ->
                    renderNotice(notice)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                playlistViewModel.navigationRequests.collect { request ->
                    lastNavigationRequest = request
                    when (request) {
                        is PlaylistNavigationRequest.Watch -> {
                            var openMusicPlayer = false
                            if (!fixtures) {
                                val entries = (playlistViewModel.uiState.value.content as? PlaylistContent.Ready)?.page?.entries.orEmpty()
                                val player = KoinJavaComponent.getKoin().get<PlayerViewModel>()
                                val queue = entries.map { QueueItem(it.videoId, title = it.title, author = it.channel, thumbnailUrl = it.artwork,
                                    entryId = it.id + ":" + UUID.randomUUID(), music = it.music) }
                                val selected = entries.indexOfFirst { it.id == request.entryId }
                                openMusicPlayer = entries.getOrNull(selected)?.music != null
                                player.startPlaylist(queue, startId = request.videoId, startEntryId = queue.getOrNull(selected)?.entryId)
                            }
                            launchNavigation(if (openMusicPlayer) MusicPlayerActivity.intent(this@PlaylistActivity)
                                else WatchActivity.intent(this@PlaylistActivity, request.videoId))
                        }
                        is PlaylistNavigationRequest.Queue -> {
                            val entries = (playlistViewModel.uiState.value.content as? PlaylistContent.Ready)?.page?.entries.orEmpty()
                            val selected = if (request.shuffle) entries.shuffled() else entries
                            selected.firstOrNull()?.let { first ->
                                val openMusicPlayer = !fixtures && first.music != null
                                if (!fixtures) KoinJavaComponent.getKoin().get<PlayerViewModel>()
                                    .startPlaylist(selected.map { QueueItem(it.videoId, title = it.title, author = it.channel, thumbnailUrl = it.artwork,
                                    entryId = it.id + ":" + UUID.randomUUID(), music = it.music) })
                                launchNavigation(if (openMusicPlayer) MusicPlayerActivity.intent(this@PlaylistActivity)
                                    else WatchActivity.intent(this@PlaylistActivity, first.videoId))
                            }
                        }
                        is PlaylistNavigationRequest.Channel -> launchNavigation(ChannelActivity.intent(this@PlaylistActivity, request.channelId))
                        is PlaylistNavigationRequest.Search -> launchNavigation(SearchResultsActivity.intent(this@PlaylistActivity, request.query))
                        is PlaylistNavigationRequest.OpenVerification -> verificationLauncher.launch(
                            Intent(this@PlaylistActivity, TrafficVerificationActivity::class.java)
                                .putExtra(TrafficVerificationActivity.EXTRA_CHALLENGE, request.challengeUrl))
                        PlaylistNavigationRequest.VoiceSearch -> if (!fixtures) openVoiceSearch()
                        is PlaylistNavigationRequest.Download -> downloadPlaylist()
                        is PlaylistNavigationRequest.Share -> shareGateway.sharePlaylist(request.playlistId)
                        is PlaylistNavigationRequest.Destination -> MainTabs.intent(
                            this@PlaylistActivity, MainTab.valueOf(request.destination.name), playlistViewModel.uiState.value.signedIn)?.let {
                            launchNavigation(it)
                            finishForNavigation()
                        }
                        // Fixture-only typed exits: production runs saves and per-video actions through the in-VM save sheet. No `else`: a new request type must fail to compile here.
                        is PlaylistNavigationRequest.Save, is PlaylistNavigationRequest.VideoAction -> Unit
                    }
                }
            }
        }
        downloadPending = savedInstanceState?.getBoolean(EXTRA_DOWNLOAD) ?: intent.getBooleanExtra(EXTRA_DOWNLOAD, false)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                playlistViewModel.uiState.collect { state ->
                    if (downloadPending && state.content is PlaylistContent.Ready && !state.refreshing) {
                        downloadPending = false
                        playlistViewModel.onAction(PlaylistAction.Download)
                    }
                }
            }
        }
        setAppContent {
            val state by playlistViewModel.uiState.collectAsStateWithLifecycle()
            val saveSheetState = playlistViewModel.saveSheet?.state?.collectAsStateWithLifecycle()?.value
            playlistViewModel.saveSheet?.let { WriteProgressOverlay(it.writes) }
            val pageColor = (state.content as? PlaylistContent.Ready)?.page?.summary?.accent
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = pageColor == null
                WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = true
            }
            val back: () -> Unit = {
                if (playlistViewModel.saveSheet?.state?.value != null) playlistViewModel.saveSheet?.dismiss()
                else if (state.overlay != PlaylistOverlay.None) playlistViewModel.onAction(PlaylistAction.CloseOverlay)
                else finish()
            }
            BackHandler(enabled = saveSheetState != null || state.overlay != PlaylistOverlay.None, onBack = back)
            Box(Modifier.fillMaxSize().background(DesignTokens.Background)) {
                Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.safeDrawing)
                    .background(pageColor?.let { ComposeColor(it) } ?: DesignTokens.Background))
                PlaylistScreen(state, playlistViewModel::onAction, back,
                    Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding())
                playlistViewModel.saveSheet?.let { sheet ->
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
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(EXTRA_DOWNLOAD, downloadPending)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (!ContentRepositories.fixtures(intent)) {
            MediaSession.snapshot().let {
                playlistViewModel.updateSession(it.signedIn, it.generation)
            }
        }
    }

    companion object {
        const val EXTRA_DOWNLOAD = "playlist_download"
        const val EXTRA_PLAYLIST_ID = "playlist_id"
        const val EXTRA_SCENARIO = "playlist_scenario"
        fun intent(context: Context, playlistId: String, scenario: PlaylistScenario? = null) = Intent(context, PlaylistActivity::class.java)
            .putExtra(EXTRA_PLAYLIST_ID, playlistId).apply { if (scenario != null) putExtra(EXTRA_SCENARIO, scenario.argument) }
    }
}
