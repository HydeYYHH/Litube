package com.hhst.youtubelite.library

import android.content.Context
import android.content.Intent
import com.hhst.youtubelite.core.PageSnapshotIdentity
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.openMusic
import com.hhst.youtubelite.music.MusicPlayerActivity
import android.os.Bundle

import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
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
import com.hhst.youtubelite.App
import com.hhst.youtubelite.R
import com.hhst.youtubelite.account.SignInFlow
import com.hhst.youtubelite.account.domain.AccountItem
import com.hhst.youtubelite.account.domain.AccountMenuAction
import com.hhst.youtubelite.account.presentation.AccountMenuHeader
import com.hhst.youtubelite.account.presentation.AccountSwitchSheet
import com.hhst.youtubelite.account.presentation.accountMenuActions
import com.hhst.youtubelite.channel.ChannelActivity
import com.hhst.youtubelite.core.TrafficVerificationActivity
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.AccountRestoration
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.notifications.MediaNotificationsRepository
import com.hhst.youtubelite.notifications.NotificationsActivity
import com.hhst.youtubelite.downloader.ui.DownloadUi
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.library.data.LibraryScenario
import com.hhst.youtubelite.library.domain.HistoryMenuAction
import com.hhst.youtubelite.library.domain.LibraryAction
import com.hhst.youtubelite.library.domain.LibraryContent
import com.hhst.youtubelite.library.domain.LibraryNavigationRequest
import com.hhst.youtubelite.library.domain.LibraryOverlay
import com.hhst.youtubelite.library.presentation.YouScreen
import com.hhst.youtubelite.library.presentation.YouViewModel
import com.hhst.youtubelite.library.presentation.verificationCompleted
import com.hhst.youtubelite.player.surface.LibraryQueueSheet
import com.hhst.youtubelite.playlist.PlaylistActivity
import com.hhst.youtubelite.saves.domain.NewPlaylistDraft
import com.hhst.youtubelite.saves.presentation.NewPlaylistSheet
import com.hhst.youtubelite.saves.presentation.SaveSheetLive
import com.hhst.youtubelite.saves.presentation.SaveToPlaylistSheet

import com.hhst.youtubelite.search.SearchResultsActivity
import com.hhst.youtubelite.settings.SettingsActivity
import com.hhst.youtubelite.share.ShareGateway
import com.hhst.youtubelite.ui.ContentActivity
import com.hhst.youtubelite.ui.about.AboutActivity
import com.hhst.youtubelite.ui.RootExitBackHandler
import com.hhst.youtubelite.ui.components.AppAlertDialog
import com.hhst.youtubelite.ui.components.AppTextButton
import com.hhst.youtubelite.ui.components.MainTab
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
import com.hhst.youtubelite.ui.theme.AppStyle
import com.hhst.youtubelite.watch.WatchActivity
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.koin.java.KoinJavaComponent

class YouActivity : ContentActivity() {
    lateinit var youViewModel: YouViewModel
        private set
    var lastNavigationRequest: LibraryNavigationRequest? = null
        private set

    private val verificationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        // Cancelled verification keeps the card; a completed one grants one retry.
        if (result.resultCode == RESULT_OK) youViewModel.verificationCompleted(
            result.data?.getStringExtra(TrafficVerificationActivity.EXTRA_CHALLENGE))
    }

    /** Test seam: records the typed request without opening the downloads manager. */
    var launchDownloads: Boolean = true

    private var showQueue by mutableStateOf(false)
    private var showSwitchSheet by mutableStateOf(false)
    private var confirmSignOut by mutableStateOf(false)
    private var notificationCount by mutableStateOf<Long?>(null)
    private var notificationGeneration: Long? = null
    private var notificationJob: Job? = null
    private val notificationRepository by lazy {
        MediaNotificationsRepository(KoinJavaComponent.getKoin().get<MediaClient>())
    }

    val shareGateway: ShareGateway by lazy { ShareGateway(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sources = KoinJavaComponent.getKoin().get<ContentRepositories>()
        val fixtures = ContentRepositories.fixtures(intent)
        enableThemedEdgeToEdge()
        val signedIn = if (fixtures) intent.getBooleanExtra(EXTRA_SIGNED_IN, false) else MediaSession.optimisticSignedIn()
        val scenario = if (BuildConfig.DEBUG) LibraryScenario.parse(intent.getStringExtra(EXTRA_SCENARIO)) else LibraryScenario.Content
        youViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
                require(modelClass == YouViewModel::class.java)
                val repository = ContentSource.fixtureCatalog?.takeIf { fixtures }?.library(scenario) ?: sources.library()
                return YouViewModel(repository, extras.createSavedStateHandle(), scenario, signedIn,
                    if (fixtures) null else sources.saves,
                    snapshots = if (fixtures) null else sources.snapshots,
                    snapshotIdentity = if (fixtures) { { null } } else PageSnapshotIdentity::current) as T
            }
        })[YouViewModel::class.java]
        if (!fixtures) {
            observeAccountChanges(::syncSession)
            observeAccountRestoration(::syncSession)
        }
        if (!fixtures) observeLibraryChanges { youViewModel.onAction(LibraryAction.Retry) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                youViewModel.navigationRequests.collect { request ->
                    lastNavigationRequest = request
                    when (request) {
                        is LibraryNavigationRequest.MenuAction -> if (request.action == HistoryMenuAction.Share) {
                            val entry = (youViewModel.uiState.value.content as? LibraryContent.Ready)
                                ?.page?.history?.firstOrNull { it.videoId == request.videoId }
                            shareGateway.share(request.videoId, entry?.music)
                        }

                        is LibraryNavigationRequest.OpenVerification -> verificationLauncher.launch(
                            Intent(this@YouActivity, TrafficVerificationActivity::class.java)
                                .putExtra(TrafficVerificationActivity.EXTRA_CHALLENGE, request.challengeUrl))
                        is LibraryNavigationRequest.Watch -> {
                            val entry = (youViewModel.uiState.value.content as? LibraryContent.Ready)?.page?.history?.firstOrNull { it.videoId == request.videoId }
                            if (entry?.music != null) openMusic(MusicEntry(entry.music.kind,
                                entry.title, entry.videoId, playlistId = entry.music.playlistId, artists = entry.music.artists,
                                album = entry.music.album, artwork = entry.artwork, subtitle = entry.author))
                            else launchNavigation(WatchActivity.intent(this@YouActivity, request.videoId))
                        }
                        is LibraryNavigationRequest.Channel -> launchNavigation(ChannelActivity.intent(this@YouActivity, request.channelId))
                        is LibraryNavigationRequest.Playlist -> launchNavigation(PlaylistActivity.intent(this@YouActivity, request.playlistId))
                        is LibraryNavigationRequest.Search -> launchNavigation(SearchResultsActivity.intent(this@YouActivity, request.query))
                        LibraryNavigationRequest.OpenHistory -> launchNavigation(HistoryActivity.intent(this@YouActivity, scenario))
                        LibraryNavigationRequest.OpenPlaylists -> launchNavigation(PlaylistsActivity.intent(this@YouActivity, scenario))
                        LibraryNavigationRequest.OpenQueue -> showQueue = true
                        LibraryNavigationRequest.OpenDownloads ->
                            if (launchDownloads) DownloadUi.openManager(this@YouActivity)
                        LibraryNavigationRequest.VoiceSearch -> if (!fixtures) openVoiceSearch()
                        LibraryNavigationRequest.SignIn -> SignInFlow.open(this@YouActivity)
                        LibraryNavigationRequest.SwitchAccount -> showSwitchSheet = true
                        LibraryNavigationRequest.SignOut -> confirmSignOut = true
                        LibraryNavigationRequest.Settings -> launchNavigation(SettingsActivity.intent(this@YouActivity))
                        LibraryNavigationRequest.About ->
                            launchNavigation(Intent(this@YouActivity, AboutActivity::class.java))
                        is LibraryNavigationRequest.Destination -> openTab(request.tab)
                        // No `else`: a new request type must fail to compile here.
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                youViewModel.actionNotices.collect { notice ->
                    renderNotice(notice)
                }
            }
        }
        setAppContent {
            val state by youViewModel.uiState.collectAsStateWithLifecycle()
            val saveSheetState = youViewModel.saveSheet?.state?.collectAsStateWithLifecycle()?.value
            val restoration by MediaSession.restoration.collectAsStateWithLifecycle()
            WriteProgressOverlay(youViewModel.writes)
            youViewModel.saveSheet?.let { WriteProgressOverlay(it.writes) }
            val back: () -> Unit = {
                if (youViewModel.saveSheet?.state?.value != null) youViewModel.saveSheet?.dismiss()
                else if (confirmSignOut) confirmSignOut = false
                else if (showQueue) showQueue = false
                else if (showSwitchSheet) showSwitchSheet = false
                else if (state.overlay != LibraryOverlay.None) youViewModel.onAction(LibraryAction.CloseOverlay)
                else finish()
            }
            val youOverlay = saveSheetState != null || confirmSignOut || showQueue || showSwitchSheet ||
                state.overlay != LibraryOverlay.None
            BackHandler(enabled = youOverlay, onBack = back)
            RootExitBackHandler(enabled = !youOverlay)
            Column(Modifier.fillMaxSize().background(DesignTokens.Background)
                .windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                if (!fixtures) when (val restoring = restoration) {
                    AccountRestoration.Pending, AccountRestoration.Running ->
                        AppText(stringResource(R.string.ui_finishing_sign_in),
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    is AccountRestoration.Failed -> Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("account-restore-failed"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppText(stringResource(if (restoring.canRetry) R.string.ui_something_went_wrong_please_try_again else R.string.ui_sign_in_to_continue),
                            Modifier.weight(1f))
                        AppTextButton(onClick = {
                            if (restoring.canRetry) retrySavedSession() else SignInFlow.open(this@YouActivity)
                        }, modifier = Modifier.testTag("account-restore-retry")) {
                            AppText(stringResource(if (restoring.canRetry) R.string.retry else R.string.ui_sign_in))
                        }
                    }
                    AccountRestoration.Idle -> Unit
                }
                YouScreen(state, { action ->
                    if (!fixtures && action == LibraryAction.Retry &&
                        (MediaSession.restoration.value as? AccountRestoration.Failed)?.canRetry == true) retrySavedSession()
                    youViewModel.onAction(action)
                }, modifier = Modifier.weight(1f).fillMaxWidth(), notificationCount = notificationCount,
                    onNotifications = { launchNavigation(NotificationsActivity.intent(this@YouActivity)) })
            }
            if (showQueue) LibraryQueueSheet(
                onDismiss = { showQueue = false },
                onPlay = { id -> showQueue = false; launchNavigation(WatchActivity.intent(this, id)) },
                onPlayMusic = { showQueue = false; launchNavigation(MusicPlayerActivity.intent(this)) },
            )
            youViewModel.saveSheet?.let { sheet ->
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
            if (state.overlay == LibraryOverlay.Search) {
                val query = state.query.trim()
                val rows = rememberSearchRows(if (fixtures) null else sources.suggestions, query)
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                    SearchPanel(
                        query = state.query,
                        suggestions = rows?.suggestions ?: if (query.isBlank()) emptyList() else listOf(query, "$query documentary", "$query music", "$query live").distinct(),
                        history = rows?.history.orEmpty(),
                        onRemoveHistory = rows?.onRemove,
                        onQueryChanged = { youViewModel.onAction(LibraryAction.QueryChanged(it)) },
                        onSubmit = { youViewModel.onAction(LibraryAction.SubmitSearch(it)); rows?.onSubmit?.invoke(it) },
                        onClose = back,
                        onVoiceSearch = { youViewModel.onAction(LibraryAction.VoiceSearch) },
                    )
                }
            }
            if (state.overlay == LibraryOverlay.Account) {
                val account = (state.content as? LibraryContent.Ready)?.page?.account?.takeIf { state.signedIn }
                if (account == null) {
                    val actions = listOf(AccountMenuAction.SwitchAccount, AccountMenuAction.Settings, AccountMenuAction.About)
                    MenuBottomSheet(
                        items = actions.map { action ->
                            MenuSheetItem(null,
                                if (action == AccountMenuAction.SwitchAccount &&
                                    (fixtures || MediaSession.accounts().none { !it.disabled })) stringResource(R.string.ui_sign_in) else stringResource(action.labelResource),
                                tag = "account-action-${action.tag}")
                        },
                        onDismiss = { youViewModel.onAction(LibraryAction.CloseOverlay) },
                        onSelect = { youViewModel.onAction(LibraryAction.AccountSelected(actions[it])) },
                        tag = "account-menu", paneTitle = stringResource(R.string.ui_menu),
                    )
                } else {
                    MenuBottomSheet(
                        items = accountMenuActions.map { action ->
                            MenuSheetItem(null, stringResource(action.labelResource),
                                tag = "account-action-${action.tag}")
                        },
                        onDismiss = { youViewModel.onAction(LibraryAction.CloseOverlay) },
                        onSelect = { index -> youViewModel.onAction(LibraryAction.AccountSelected(accountMenuActions[index])) },
                        tag = "account-menu",
                        paneTitle = stringResource(R.string.ui_account_menu),
                        header = {
                            AccountMenuHeader(account) {
                                youViewModel.onAction(LibraryAction.AccountSelected(AccountMenuAction.ViewChannel))
                            }
                        },
                    )
                }
            }
            (state.overlay as? LibraryOverlay.Menu)?.let { menu ->
                val entry = (state.content as? LibraryContent.Ready)?.page?.history?.firstOrNull { it.videoId == menu.videoId }
                val actions = HistoryMenuAction.entries.filter { action ->
                    fixtures || action != HistoryMenuAction.RemoveFromHistory || !entry?.removeToken.isNullOrBlank()
                }
                MenuBottomSheet(
                    items = actions.map { action ->
                        MenuSheetItem(action.icon(), stringResource(action.labelResource))
                    },
                    onDismiss = { youViewModel.onAction(LibraryAction.CloseOverlay) },
                    onSelect = { index ->
                        youViewModel.onAction(LibraryAction.MenuSelected(actions[index]))
                    },
                    paneTitle = stringResource(R.string.ui_history_actions),
                )
            }
            if (showSwitchSheet) {
                // Fixtures keep a deterministic second account so the switcher is testable offline.
                val deviceSelected = !fixtures && MediaSession.anonymousMode()
                val items = if (fixtures) {
                    val current = (state.content as? LibraryContent.Ready)?.page?.account
                    listOfNotNull(current?.let { AccountItem(it.channelId, it.name, it.handle, it.avatar, selected = true) }) +
                        AccountItem("litube-maker", "Litube Maker", "@litube-maker", "", selected = false)
                } else {
                    val selectedId = if (deviceSelected) null else MediaSession.snapshot().accountId
                    MediaSession.accounts().filterNot { it.disabled }.map {
                        AccountItem(it.id, it.name.orEmpty(), it.email.orEmpty(), it.photo.orEmpty(), it.id == selectedId)
                    }
                }
                AccountSwitchSheet(items,
                    onSelect = { id ->
                        showSwitchSheet = false
                        if (!fixtures) {
                            if (MediaSession.selectAccount(id)) {
                                val session = MediaSession.snapshot()
                                youViewModel.updateSession(session.signedIn, session.generation)
                            }
                        }
                    },
                    onUseDevice = {
                        showSwitchSheet = false
                        if (!fixtures) {
                            MediaSession.setAnonymousMode(true)
                            val session = MediaSession.snapshot()
                            youViewModel.updateSession(session.signedIn, session.generation)
                        }
                    },
                    onAddAccount = {
                        showSwitchSheet = false
                        SignInFlow.open(this@YouActivity)
                    },
                    onDismiss = { showSwitchSheet = false })
            }
            if (confirmSignOut) {
                AppAlertDialog(
                    onDismissRequest = { confirmSignOut = false },
                    title = { AppText(stringResource(R.string.ui_sign_out)) },
                    text = { AppText(stringResource(R.string.ui_this_removes_the_account_from_this_device_downloads_and_settings_are_k)) },
                    confirmButton = {
                        AppTextButton(onClick = {
                            confirmSignOut = false
                            if (!fixtures) {
                                SignInFlow.signOut()
                                val session = MediaSession.snapshot()
                                youViewModel.updateSession(session.signedIn, session.generation)
                            }
                        }, modifier = Modifier.testTag("account-signout-confirm")) {
                            AppText(stringResource(R.string.ui_sign_out_2), color = AppStyle.Action)
                        }
                    },
                    dismissButton = {
                        AppTextButton(onClick = { confirmSignOut = false }) {
                            AppText(stringResource(R.string.cancel))
                        }
                    })
            }
        }
    }

    private fun HistoryMenuAction.icon() = when (this) {
        HistoryMenuAction.WatchLater -> AppIcon.Clock
        HistoryMenuAction.SaveToPlaylist -> AppIcon.Bookmark
        HistoryMenuAction.Share -> AppIcon.Share
        HistoryMenuAction.RemoveFromHistory -> AppIcon.Close
    }

    private fun openTab(tab: MainTab) {
        val intent = MainTabs.intent(this, tab, intent.getBooleanExtra(EXTRA_SIGNED_IN, false))
        if (intent != null) launchNavigation(intent)
    }

    override fun onResume() {
        super.onResume()
        syncSession()
        if (!ContentRepositories.fixtures(intent)) refreshNotificationCount(force = true)
    }

    private fun syncSession() {
        if (!ContentRepositories.fixtures(intent)) {
            MediaSession.snapshot().let {
                youViewModel.updateSession(it.signedIn || MediaSession.hasPendingSignIn(), it.generation)
            }
            refreshNotificationCount()
        }
    }

    private fun refreshNotificationCount(force: Boolean = false) {
        val current = MediaSession.snapshot()
        if (notificationGeneration != current.generation) {
            notificationJob?.cancel()
            notificationCount = null
        } else if (notificationJob?.isActive == true || !force) return
        notificationGeneration = current.generation
        if (!current.signedIn) {
            notificationCount = null
            return
        }
        notificationJob = lifecycleScope.launch {
            try {
                val count = notificationRepository.count(current.generation)
                if (MediaSession.snapshot().generation == current.generation) notificationCount = count
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (MediaSession.snapshot().generation == current.generation) notificationCount = null
            }
        }
    }

    private fun retrySavedSession() {
        lifecycleScope.launch {
            try {
                (application as App).restoreSavedSession(retry = true).await()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The restoration state keeps the account-page retry and failure visible.
            }
        }
    }

    companion object {
        const val EXTRA_SIGNED_IN = "library_signed_in"
        const val EXTRA_SCENARIO = "library_scenario"

        fun intent(context: Context, signedIn: Boolean, scenario: LibraryScenario? = null) =
            Intent(context, YouActivity::class.java)
                .putExtra(EXTRA_SIGNED_IN, signedIn)
                .apply { if (scenario != null) putExtra(EXTRA_SCENARIO, scenario.argument) }
    }
}
