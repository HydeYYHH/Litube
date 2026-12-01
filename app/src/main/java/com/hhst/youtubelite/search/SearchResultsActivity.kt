package com.hhst.youtubelite.search

import android.content.Context

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.*
import com.hhst.youtubelite.music.openMusic
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.MusicActivity
import com.hhst.youtubelite.music.MusicPlayerActivity
import com.hhst.youtubelite.music.presentation.MusicEntryMenu
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import com.hhst.youtubelite.BuildConfig
import com.hhst.youtubelite.channel.ChannelActivity
import com.hhst.youtubelite.core.TrafficVerificationActivity
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.playlist.PlaylistActivity
import com.hhst.youtubelite.saves.domain.NewPlaylistDraft
import com.hhst.youtubelite.saves.presentation.NewPlaylistSheet
import com.hhst.youtubelite.saves.presentation.SaveSheetLive
import com.hhst.youtubelite.saves.presentation.SaveToPlaylistSheet
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.search.data.SearchScenario
import com.hhst.youtubelite.search.domain.SearchAction
import com.hhst.youtubelite.search.domain.SearchContent
import com.hhst.youtubelite.search.domain.SearchNavigationRequest
import com.hhst.youtubelite.search.domain.SearchOverlay
import com.hhst.youtubelite.search.domain.SearchVideoMenuAction
import com.hhst.youtubelite.search.presentation.SearchResultsScreen
import com.hhst.youtubelite.search.presentation.SearchResultsViewModel
import com.hhst.youtubelite.share.ShareGateway
import com.hhst.youtubelite.shorts.ShortsActivity
import com.hhst.youtubelite.ui.ActivityMediaActionExecutor
import com.hhst.youtubelite.ui.ContentActivity
import com.hhst.youtubelite.ui.MediaActionItem
import com.hhst.youtubelite.ui.MediaActionKind
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.components.MainTabs
import com.hhst.youtubelite.ui.components.rememberSearchRows
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.WriteProgressOverlay
import com.hhst.youtubelite.ui.design.setAppContent
import com.hhst.youtubelite.ui.observeAccountChanges
import com.hhst.youtubelite.ui.observeAccountRestoration
import com.hhst.youtubelite.ui.renderNotice
import com.hhst.youtubelite.ui.showMessage
import com.hhst.youtubelite.watch.WatchActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent
import com.hhst.youtubelite.R
import com.hhst.youtubelite.player.PlayerViewModel

class SearchResultsActivity : ContentActivity() {
    private var musicMenu by mutableStateOf<MusicEntry?>(null)
    private var musicWrite: Job? = null
    private var musicSession: Long? = null
    lateinit var searchViewModel: SearchResultsViewModel
        private set
    val shareGateway: ShareGateway by lazy { ShareGateway(this) }
    var lastNavigationRequest: SearchNavigationRequest? = null
        private set

    private val verificationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        // Cancelled verification keeps the banner; a completed one grants one retry.
        if (result.resultCode == RESULT_OK) searchViewModel.verificationCompleted(
            result.data?.getStringExtra(TrafficVerificationActivity.EXTRA_CHALLENGE))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sources = KoinJavaComponent.getKoin().get<ContentRepositories>()
        val fixtures = ContentRepositories.fixtures(intent)
        enableThemedEdgeToEdge()
        val query = intent.getStringExtra(EXTRA_QUERY).orEmpty()
        val scenario = if (BuildConfig.DEBUG) SearchScenario.parse(intent.getStringExtra(EXTRA_SCENARIO)) else SearchScenario.Results
        searchViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                require(modelClass == SearchResultsViewModel::class.java)
                val repository = ContentSource.fixtureCatalog?.takeIf { fixtures }?.search(scenario) ?: sources.search()
                return SearchResultsViewModel(repository, extras.createSavedStateHandle(), query, scenario, if (fixtures) null else MediaSession.optimisticSignedIn(),
                    if (fixtures) null else sources.videoActions, if (fixtures) null else sources.saves, if (fixtures) null else sources.avatars) as T
            }
        })[SearchResultsViewModel::class.java]
        if (!fixtures) {
            observeAccountChanges(::syncSession)
            observeAccountRestoration(::syncSession)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                searchViewModel.navigationRequests.collect { request ->
                    lastNavigationRequest = request
                    if (request is SearchNavigationRequest.Destination) {
                        MainTabs.intent(this@SearchResultsActivity,
                            MainTab.valueOf(request.destination.name),
                            searchViewModel.uiState.value.signedInPreview)?.let {
                            launchNavigation(it)
                            finishForNavigation()
                        }
                    }
                    if (request is SearchNavigationRequest.Music) {
                        if (request.menu) musicMenu = request.entry else openMusic(request.entry)
                    }
                    if (request is SearchNavigationRequest.Watch) {
                        launchNavigation(WatchActivity.intent(this@SearchResultsActivity, request.videoId))
                    }
                    if (request is SearchNavigationRequest.Shorts) {
                        launchNavigation(ShortsActivity.intent(this@SearchResultsActivity, request.itemId))
                    }
                    if (request is SearchNavigationRequest.Channel) {
                        launchNavigation(ChannelActivity.intent(this@SearchResultsActivity, request.channelId))
                    }
                    if (request is SearchNavigationRequest.OpenVerification) verificationLauncher.launch(
                        Intent(this@SearchResultsActivity, TrafficVerificationActivity::class.java)
                            .putExtra(TrafficVerificationActivity.EXTRA_CHALLENGE, request.challengeUrl))
                    if (request is SearchNavigationRequest.VoiceSearch && !fixtures) openVoiceSearch()
                    if (request is SearchNavigationRequest.Share) shareGateway.share(request.videoId)
                    if (request is SearchNavigationRequest.MenuAction && !fixtures) {
                        val kind = when (request.action) {
                            SearchVideoMenuAction.Queue -> MediaActionKind.Queue
                            SearchVideoMenuAction.Download -> MediaActionKind.Download
                            else -> null
                        }
                        val video = (searchViewModel.uiState.value.content as? SearchContent.Results)?.page?.results
                            ?.firstOrNull { it.id == request.videoId }
                        if (kind != null) ActivityMediaActionExecutor(this@SearchResultsActivity).execute(
                            MediaActionItem(request.videoId, video?.title.orEmpty(), video?.channel.orEmpty(), video?.artwork.orEmpty()), kind)
                    }
                    if (request is SearchNavigationRequest.Playlist) launchNavigation(PlaylistActivity.intent(this@SearchResultsActivity, request.playlistId))
                    if (request is SearchNavigationRequest.SharePlaylist) shareGateway.sharePlaylist(request.playlistId)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                searchViewModel.actionNotices.collect { notice ->
                    renderNotice(notice)
                }
            }
        }
        setAppContent {
            val state by searchViewModel.uiState.collectAsStateWithLifecycle()
            val saveSheetState = searchViewModel.saveSheet?.state?.collectAsStateWithLifecycle()?.value
            val back: () -> Unit = {
                if (searchViewModel.saveSheet?.state?.value != null) searchViewModel.saveSheet?.dismiss()
                else if (musicMenu != null) musicMenu = null
                else if (state.overlay is SearchOverlay.ItemMenu || state.overlay is SearchOverlay.PlaylistMenu) searchViewModel.onAction(SearchAction.CloseItemMenu)
                else if (state.searchOpen) searchViewModel.onAction(SearchAction.CloseSearch)
                else if (state.filtersOpen) searchViewModel.onAction(SearchAction.CloseFilters)
                else finish()
            }
            BackHandler(enabled = saveSheetState != null || musicMenu != null || state.searchOpen || state.filtersOpen ||
                state.overlay is SearchOverlay.ItemMenu || state.overlay is SearchOverlay.PlaylistMenu, onBack = back)
            Box(Modifier.fillMaxSize()) {
                SearchResultsScreen(
                    state, searchViewModel::onAction, onBack = back,
                    modifier = Modifier.fillMaxSize().background(DesignTokens.Background)
                        .windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
                    searchRows = rememberSearchRows(if (fixtures || !state.searchOpen) null else sources.suggestions, state.draftQuery.trim()),
                )
                searchViewModel.saveSheet?.let { sheet ->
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
                var musicArtistAvatars by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
                val pendingMusicArtistIds = remember(musicMenu) {
                    buildList {
                        musicMenu?.artists.orEmpty().mapNotNull { it.id }.forEach(::add)
                        musicMenu?.album?.id?.let(::add)
                    }.distinct()
                }
                LaunchedEffect(pendingMusicArtistIds) {
                    if (fixtures) return@LaunchedEffect
                    val missing = pendingMusicArtistIds.filterNot { it in musicArtistAvatars }
                    if (missing.isEmpty()) return@LaunchedEffect
                    sources.avatars.resolveAll(missing) { id, avatar ->
                        if (avatar.isNotBlank()) musicArtistAvatars = musicArtistAvatars + (id to avatar)
                    }
                }
                musicMenu?.let { entry -> MusicEntryMenu(entry, { musicMenu = null },
                    onPlay = { openMusic(entry) }, onRadio = { entry.queueItem()?.let {
                        KoinJavaComponent.getKoin().get<PlayerViewModel>().startMusicRadio(it)
                        launchNavigation(MusicPlayerActivity.intent(this@SearchResultsActivity))
                    } },
                    onSave = {
                        sources.localLibrary.rememberMusic(entry)
                        entry.videoId?.let { searchViewModel.saveSheet?.open(it) }
                            ?: entry.playlistId?.let { searchViewModel.saveSheet?.savePlaylistToLibrary(it) }
                    },
                    onMedia = { action -> entry.videoId?.let { id -> ActivityMediaActionExecutor(this@SearchResultsActivity).execute(
                        MediaActionItem(id, entry.title, entry.artists.joinToString { it.title }, entry.artwork, entry.queueItem()?.music), action) } },
                    onBrowse = { launchNavigation(MusicActivity.intent(this@SearchResultsActivity, it.browseId, it.params)) },
                    onCommand = { command ->
                        if (musicWrite?.isActive != true) {
                            val owner = MediaSession.snapshot().generation
                            musicWrite = lifecycleScope.launch {
                                try {
                                    sources.music.perform(command.key)
                                    if (owner == MediaSession.snapshot().generation) searchViewModel.onAction(SearchAction.Retry)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    if (owner == MediaSession.snapshot().generation) {
                                        showMessage(getString(R.string.music_action_failed))
                                    }
                                }
                            }
                        }
                    },
                    artistAvatars = musicArtistAvatars) }
                WriteProgressOverlay(searchViewModel.writes)
                searchViewModel.saveSheet?.let { WriteProgressOverlay(it.writes) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        musicMenu = null
        intent.getStringExtra(EXTRA_QUERY)?.let(searchViewModel::updateQuery)
    }

    override fun onResume() {
        super.onResume()
        syncSession()
    }

    private fun syncSession() {
        if (!ContentRepositories.fixtures(intent)) {
            val session = MediaSession.snapshot()
            if (musicSession != session.generation) {
                musicMenu = null
                musicWrite?.cancel()
                musicSession = session.generation
            }
            searchViewModel.updateSession(session.signedIn || MediaSession.hasPendingSignIn(), session.generation)
        }
    }

    companion object {
        const val EXTRA_QUERY = "search_query"
        const val EXTRA_SCENARIO = "search_scenario"

        fun intent(context: Context, query: String, scenario: SearchScenario? = null) =
            Intent(context, SearchResultsActivity::class.java)
                .putExtra(EXTRA_QUERY, query)
                .apply { if (scenario != null) putExtra(EXTRA_SCENARIO, scenario.argument) }
    }
}
