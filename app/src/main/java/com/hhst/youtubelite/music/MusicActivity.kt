package com.hhst.youtubelite.music

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.AppNotice
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.music.presentation.*
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.player.surface.CastDialog
import com.hhst.youtubelite.saves.presentation.SaveSheetController
import com.hhst.youtubelite.search.SearchResultsActivity
import com.hhst.youtubelite.settings.SettingsActivity
import com.hhst.youtubelite.ui.*
import com.hhst.youtubelite.ui.components.MainTab
import com.hhst.youtubelite.ui.components.MainTabs
import com.hhst.youtubelite.ui.components.rememberSearchRows
import com.hhst.youtubelite.ui.design.*
import org.koin.java.KoinJavaComponent.getKoin
import kotlinx.coroutines.launch
import com.hhst.youtubelite.core.PageSnapshotIdentity
import com.hhst.youtubelite.watch.domain.SignInRequiredException

class MusicActivity : ContentActivity() {
    private val sources by lazy { getKoin().get<ContentRepositories>() }
    private val saves by lazy { SaveSheetController(sources.saves, lifecycleScope, ::renderNotice) }
    private lateinit var model: MusicViewModel
    private lateinit var musicLinks: MusicLinkViewModel
    private var launchedDirect by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableThemedEdgeToEdge()
        val initialBrowse = intent.getStringExtra("music_browse")?.let {
            MusicRequest(it, intent.getStringExtra("music_params"))
        }
        val models = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T = when (modelClass) {
                MusicLinkViewModel::class.java -> MusicLinkViewModel(sources.music, extras.createSavedStateHandle()) {
                    MediaSession.snapshot().generation
                }
                else -> MusicViewModel(
                    sources.music,
                    extras.createSavedStateHandle(),
                    initialRequest = initialBrowse,
                    snapshots = if (ContentRepositories.fixtures(intent)) null else sources.snapshots,
                    snapshotIdentity = if (ContentRepositories.fixtures(intent)) { { null } } else PageSnapshotIdentity::current,
                )
            } as T
        })
        model = models[MusicViewModel::class.java]
        musicLinks = models[MusicLinkViewModel::class.java]
        launchedDirect = initialBrowse != null
        if (savedInstanceState == null) {
            intent.extras?.takeIf { it.containsKey("music_video") }?.let(musicLinks::open)
        }
        observeAccountChanges {
            saves.resetSession()
            musicLinks.cancel()
            model.resetSession()
        }
        if (!ContentRepositories.fixtures(intent)) {
            observeAccountRestoration {
                if (!MediaSession.hasPendingSignIn()) model.resetSession()
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                musicLinks.result.collect { result ->
                    if (result != null && musicLinks.consume(result)) openTrack(result)
                }
            }
        }
        observeLibraryChanges {
            model.invalidateLibrary()
        }
        setAppContent {
            val state by model.state.collectAsStateWithLifecycle()
            val identity by MediaSession.changes.collectAsStateWithLifecycle()
            val restoration by MediaSession.restoration.collectAsStateWithLifecycle()
            val effectiveSignedIn = identity.signedIn || (!ContentRepositories.fixtures(intent) &&
                restoration.let { MediaSession.hasPendingSignIn() })
            var menu by remember(identity.generation) { mutableStateOf<MusicEntry?>(null) }
            var casting by remember { mutableStateOf(false) }
            var searchOpen by rememberSaveable { mutableStateOf(false) }
            var searchQuery by rememberSaveable { mutableStateOf("") }
            val scopedTitle = state.page?.title?.takeIf { !state.isRootTab && it.isNotBlank() }
            var scopeToPage by rememberSaveable(state.request.browseId, state.request.params) { mutableStateOf(true) }
            var scrollToTopSignal by remember { mutableIntStateOf(0) }
            val player = remember { getKoin().get<PlayerViewModel>() }
            val playback by player.uiState.collectAsStateWithLifecycle()
            val searchRows = rememberSearchRows(
                if (!searchOpen || ContentRepositories.fixtures(intent)) null else sources.suggestions,
                searchQuery.trim(),
            )
            val submitSearch: (String) -> Unit = { query ->
                val trimmed = query.trim()
                if (trimmed.isNotEmpty()) {
                    val effective = if (scopedTitle != null && scopeToPage && !trimmed.contains(scopedTitle, ignoreCase = true)) {
                        "$scopedTitle $trimmed"
                    } else trimmed
                    searchRows?.onSubmit?.invoke(trimmed)
                    searchOpen = false
                    launchNavigation(SearchResultsActivity.intent(this@MusicActivity, effective))
                }
            }
            val back: () -> Unit = {
                when {
                    searchOpen -> searchOpen = false
                    menu != null -> menu = null
                    state.depth > 0 -> model.back()
                    !launchedDirect && state.tab != MusicTab.Home -> model.tab(MusicTab.Home)
                    else -> finish()
                }
            }
            val musicSubOverlay = searchOpen || menu != null || state.depth > 0 || (!launchedDirect && state.tab != MusicTab.Home)
            BackHandler(musicSubOverlay, onBack = back)
            RootExitBackHandler(enabled = !musicSubOverlay && !casting && saves.state.collectAsStateWithLifecycle().value == null)
            Box(
                Modifier
                    .fillMaxSize()
                    .background(DesignTokens.Background)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .imePadding(),
            ) {
                MusicScreen(
                    state = state,
                    signedIn = effectiveSignedIn,
                    onTab = model::tab,
                    onNavigate = { tab ->
                        if (tab == MainTab.Music) {
                            var reset = false
                            while (model.back()) reset = true
                            if (model.state.value.tab != MusicTab.Home) {
                                model.tab(MusicTab.Home)
                                reset = true
                            } else if (model.state.value.filterId != null ||
                                model.state.value.page?.filters?.any { it.selected } == true
                            ) {
                                model.clearFilter()
                                reset = true
                            }
                            if (!reset) scrollToTopSignal++
                        } else {
                            MainTabs.intent(this@MusicActivity, tab, effectiveSignedIn)?.let(::launchNavigation)
                        }
                    },
                    onBack = back,
                    onSearch = { searchOpen = true },
                    onSettings = { launchNavigation(SettingsActivity.intent(this@MusicActivity)) },
                    onRefresh = model::refresh,
                    onFilter = model::filter,
                    onMore = model::more,
                    onOpen = ::open,
                    onBrowse = model::open,
                    onMenu = { menu = it },
                    onPlay = { _, shuffle ->
                        musicLinks.cancel()
                        model.playAll({ play(it, shuffle) }, ::failure)
                    },
                    onCommand = { command -> model.command(command, ::failure) },
                    onCast = { casting = true },
                    onClearFilter = model::clearFilter,
                    modifier = if (searchOpen || menu != null) Modifier.clearAndSetSemantics {} else Modifier,
                    scrollToTopSignal = scrollToTopSignal,
                )
                if (searchOpen) {
                    val pageMatches = remember(state.page, searchQuery, scopedTitle, scopeToPage) {
                        val trimmed = searchQuery.trim()
                        if (scopedTitle == null || !scopeToPage || trimmed.isBlank()) emptyList()
                        else state.page?.entries.orEmpty()
                            .filter { !it.isBlocked() && (it.title.contains(trimmed, ignoreCase = true) ||
                                it.subtitle.contains(trimmed, ignoreCase = true) ||
                                it.artists.any { a -> a.title.contains(trimmed, ignoreCase = true) }) }
                            .distinctBy { it.key }
                            .take(12)
                    }
                    SearchPanel(
                        query = searchQuery,
                        suggestions = searchRows?.suggestions.orEmpty(),
                        history = searchRows?.history.orEmpty(),
                        onRemoveHistory = searchRows?.onRemove,
                        onQueryChanged = { searchQuery = it },
                        onSubmit = submitSearch,
                        onClose = { searchOpen = false },
                        onVoiceSearch = ::openVoiceSearch,
                        extraContent = scopedTitle?.let { pageName ->
                            {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (scopeToPage) DesignTokens.Ink else DesignTokens.Surface)
                                            .border(1.dp, DesignTokens.Border.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
                                            .clickable(role = Role.Switch) { scopeToPage = !scopeToPage }
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        AppText(
                                            pageName,
                                            size = 13,
                                            line = 18,
                                            weight = FontWeight.Medium,
                                            color = if (scopeToPage) DesignTokens.Background else DesignTokens.Ink,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                pageMatches.forEach { entry ->
                                    MusicRow(
                                        entry = entry,
                                        onClick = { searchOpen = false; open(entry) },
                                        onMenu = { searchOpen = false; menu = entry },
                                    )
                                }
                            }
                        },
                    )
                }
            }
            var menuArtistAvatars by remember(identity.generation) { mutableStateOf<Map<String, String>>(emptyMap()) }
            val pendingMenuArtistIds = remember(menu) {
                buildList {
                    menu?.artists.orEmpty().mapNotNull { it.id }.forEach(::add)
                    menu?.album?.id?.let(::add)
                }.distinct()
            }
            LaunchedEffect(pendingMenuArtistIds, identity.generation) {
                if (ContentRepositories.fixtures(intent)) return@LaunchedEffect
                val missing = pendingMenuArtistIds.filterNot { it in menuArtistAvatars }
                if (missing.isEmpty()) return@LaunchedEffect
                sources.avatars.resolveAll(missing) { id, avatar ->
                    if (avatar.isNotBlank()) menuArtistAvatars = menuArtistAvatars + (id to avatar)
                }
            }
            menu?.let { entry -> MusicEntryMenu(entry, { menu = null },
                onPlay = { open(entry) },
                onRadio = {
                    musicLinks.cancel()
                    entry.takeUnless { it.isBlocked() }?.queueItem()?.let {
                        getKoin().get<PlayerViewModel>().startMusicRadio(it)
                        launchNavigation(MusicPlayerActivity.intent(this))
                    }
                },
                onSave = { sources.localLibrary.rememberMusic(entry); entry.videoId?.let(saves::open) ?: entry.playlistId?.let(saves::savePlaylistToLibrary) },
                onMedia = { action -> entry.videoId?.let { id ->
                    ActivityMediaActionExecutor(this).execute(MediaActionItem(id, entry.title,
                        entry.artists.joinToString { it.title }, entry.artwork, entry.queueItem()?.music), action)
                } }, onBrowse = model::open, onCommand = { model.command(it, ::failure) }, artistAvatars = menuArtistAvatars) }
            SharedSaveSheets(saves)
            if (casting) CastDialog(playback, player::onCastDevice, player::onCastStop,
                { player.onShareCastLink() }, player::onCloseCastLink, player::refreshCastState,
                player::onCastDiscovery, { casting = false })
        }
    }

    override fun onStart() {
        super.onStart()
        if (!ContentRepositories.fixtures(intent)) model.onForeground()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); openIntent(intent) }
    private fun openIntent(intent: Intent) {
        musicLinks.cancel()
        launchedDirect = intent.hasExtra("music_browse")
        intent.getStringExtra("music_browse")?.let { browse ->
            val tab = MusicTab.entries.firstOrNull { it.browseId == browse && intent.getStringExtra("music_params") == null }
            if (tab != null) model.tab(tab) else model.open(MusicRequest(browse, intent.getStringExtra("music_params")))
        }
        intent.extras?.takeIf { it.containsKey("music_video") }?.let(musicLinks::open)
    }

    private fun openTrack(result: MusicLinkViewModel.Result) {
        result.error?.let { failure(it); return }
        val resolved = result.track?.items.orEmpty()
        val item = resolved.firstOrNull { it.videoId == result.videoId }
        if (item == null) {
            showMessage(getString(R.string.music_unavailable))
            return
        }
        val items = if (result.playlistId != null) resolved else listOf(item)
        getKoin().get<PlayerViewModel>().startPlaylist(items, startId = result.videoId, startSeconds = result.seconds)
        launchNavigation(MusicPlayerActivity.intent(this))
    }
    private fun open(entry: MusicEntry) {
        musicLinks.cancel()
        if (!entry.available || entry.isBlocked()) { showMessage(getString(R.string.music_unavailable)); return }
        if (entry.videoId != null) {
            val browse = model.state.value.request.browseId
            if (browse.startsWith("MPRE") || browse.startsWith("VL") || browse.startsWith("MPSP") || browse.startsWith("local:")) {
                val loaded = model.state.value.page?.entries.orEmpty().filter { it.videoId != null && it.available }
                val fallbackArtists = if (browse.startsWith("MPRE")) {
                    model.state.value.page?.headerArtists?.takeIf { it.isNotEmpty() }
                        ?: loaded.firstNotNullOfOrNull { it.artists.takeIf { list -> list.isNotEmpty() } }
                } else null
                val enrichedLoaded = if (!fallbackArtists.isNullOrEmpty()) {
                    loaded.map { if (it.artists.isEmpty()) it.copy(artists = fallbackArtists) else it }
                } else loaded
                val target = enrichedLoaded.firstOrNull { it.key == entry.key }
                    ?: if (!fallbackArtists.isNullOrEmpty() && entry.artists.isEmpty()) entry.copy(artists = fallbackArtists) else entry
                if (loaded.any { it === entry || it.key == entry.key }) play(enrichedLoaded, false, target)
                else play(listOf(target), false)
            } else {
                play(listOf(entry), false)
            }
        }
        else entry.browseId?.let { model.open(MusicRequest(it, entry.params)) }
            ?: entry.playlistId?.let { model.open(MusicRequest("VL$it", entry.params)) }
    }
    private fun play(entries: List<MusicEntry>, shuffle: Boolean, selected: MusicEntry? = null) {
        val pairs = entries.filter { it.available && !it.isBlocked() }.mapNotNull { entry -> entry.queueItem()?.let { entry to it } }
        val items = pairs.map { it.second }
        if (items.isEmpty()) return
        getKoin().get<PlayerViewModel>().startPlaylist(items, shuffle,
            startEntryId = pairs.firstOrNull { it.first === selected || (selected != null && it.first.key == selected.key) }?.second?.entryId)
        launchNavigation(MusicPlayerActivity.intent(this))
    }
    private fun failure(error: Exception) {
        if (error is SignInRequiredException) renderNotice(AppNotice.SignIn)
        else showMessage(getString(R.string.music_action_failed))
    }
    companion object {
        fun intent(context: Context, browseId: String, params: String? = null) = Intent(context, MusicActivity::class.java)
            .putExtra("music_browse", browseId).putExtra("music_params", params)
    }
}
