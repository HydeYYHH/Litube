package com.hhst.youtubelite.downloader.ui
import com.hhst.youtubelite.ui.components.SwipeTabs
import com.hhst.youtubelite.ui.components.rememberSwipeTabsState
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

import android.content.Intent
import androidx.compose.ui.graphics.Color
import com.hhst.youtubelite.ui.appPageTransition
import com.hhst.youtubelite.ui.showMessage
import com.hhst.youtubelite.ui.design.LocalMotionScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hhst.youtubelite.R
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.core.HapticsController
import com.hhst.youtubelite.downloader.core.DownloadSettings
import com.hhst.youtubelite.downloader.core.DownloadStatus
import com.hhst.youtubelite.downloader.core.DownloadTarget
import com.hhst.youtubelite.downloader.core.RemoveMode
import com.hhst.youtubelite.ui.components.AppAlertDialog as AlertDialog
import com.hhst.youtubelite.ui.components.AppCheckbox as Checkbox
import com.hhst.youtubelite.ui.components.AppLinearProgressIndicator as LinearProgressIndicator
import com.hhst.youtubelite.ui.components.AppSlider as Slider
import com.hhst.youtubelite.ui.components.AppSwitch as Switch
import com.hhst.youtubelite.ui.components.AppTextButton as TextButton
import com.hhst.youtubelite.ui.components.AppTopAppBar as TopAppBar
import com.hhst.youtubelite.ui.components.ConstrainedPage
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.AppIconButton
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.CollapsingAppBar
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.SkeletonBox
import com.hhst.youtubelite.ui.design.SkeletonRadius
import com.hhst.youtubelite.ui.design.SkeletonTextLine
import com.hhst.youtubelite.ui.design.appStateLayer
import com.hhst.youtubelite.ui.design.rememberAppBarCollapseState
import com.hhst.youtubelite.ui.design.rememberAppInteractions
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.design.rememberShimmerBrush
import com.hhst.youtubelite.ui.theme.AppStyle
import com.hhst.youtubelite.ui.theme.settingsAppBarHeight
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

sealed class DownloadDest {
    data object List : DownloadDest()
    data class Batch(val batchId: String) : DownloadDest()
    data object Settings : DownloadDest()
    data object History : DownloadDest()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadManagerScreen(
    viewModel: DownloadViewModel,
    initialBatchId: String?,
    newBatchRequests: Flow<String> = emptyFlow(),
    onClose: () -> Unit,
) {
    var dest by rememberSaveable(stateSaver = Saver(
        save = { d ->
            when (d) {
                DownloadDest.List -> "list"
                is DownloadDest.Batch -> "batch:${d.batchId}"
                DownloadDest.Settings -> "settings"
                DownloadDest.History -> "history"
            }
        },
        restore = { raw ->
            when {
                raw == "settings" -> DownloadDest.Settings
                raw == "history" -> DownloadDest.History
                raw.startsWith("batch:") -> DownloadDest.Batch(raw.removePrefix("batch:"))
                else -> DownloadDest.List
            }
        },
    )) {
        mutableStateOf(
            if (!initialBatchId.isNullOrBlank()) DownloadDest.Batch(initialBatchId) else DownloadDest.List,
        )
    }
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val haptics: HapticsController = koinInject()
    var pendingDelete by remember { mutableStateOf<DownloadItemUiState?>(null) }
    var clearHistoryConfirm by remember { mutableStateOf(false) }
    val keywordPolicy by KeywordFilters.state.collectAsStateWithLifecycle()
    LaunchedEffect(keywordPolicy.revision, pendingDelete?.taskId) {
        pendingDelete?.let { if (KeywordFilters.blocks(it.title, it.author)) pendingDelete = null }
    }
    val listStates = ManagerFilter.entries.associateWith { rememberLazyListState() }
    // Keep one live snapshot while opening details/settings: a new cold Room subscription in each pane briefly replaced existing downloads with an empty state.
    val downloads = remember(viewModel) { viewModel.observeDownloads() }
    val downloadItems = downloads.collectAsStateWithLifecycle<List<DownloadItemUiState>?>(null)
    var filter by rememberSaveable { mutableStateOf(ManagerFilter.ALL) }
    LaunchedEffect(newBatchRequests) {
        newBatchRequests.collect { dest = DownloadDest.Batch(it) }
    }

    fun handle(item: DownloadItemUiState, action: DownloadRowAction) {
        if (KeywordFilters.blocks(item.title, item.author)) return
        // Rows reference tasks through items: address them by itemId so the coordinator's owned/skipped boundary holds across shared batches.
        val target = when (val id = item.itemId) {
            null -> DownloadTarget.Task(item.taskId)
            else -> DownloadTarget.Item(id)
        }
        if (item.skipped && action != DownloadRowAction.DELETE && action != DownloadRowAction.COPY_ID) {
            return
        }
        if (action in listOf(DownloadRowAction.PAUSE, DownloadRowAction.RESUME, DownloadRowAction.CANCEL, DownloadRowAction.RETRY, DownloadRowAction.REDOWNLOAD))
            haptics.perform(HapticsController.Event.CONFIRM)
        when (action) {
            DownloadRowAction.PAUSE -> viewModel.pause(target)
            DownloadRowAction.RESUME -> viewModel.resume(target)
            DownloadRowAction.CANCEL -> viewModel.cancel(target)
            DownloadRowAction.RETRY -> viewModel.retryFailed(target)
            DownloadRowAction.REDOWNLOAD -> viewModel.redownload(target)
            DownloadRowAction.OPEN -> openUri(context, item.publishedUris.firstOrNull())
            DownloadRowAction.SHARE -> shareUri(context, item.publishedUris.firstOrNull(), item.title)
            DownloadRowAction.COPY_ID -> copyId(context, item.videoId)
            DownloadRowAction.DELETE -> pendingDelete = item
        }
    }

    BackHandler(enabled = dest != DownloadDest.List) {
        dest = DownloadDest.List
    }

    val appBar = rememberAppBarCollapseState(dest to filter,
        enabled = dest != DownloadDest.Settings && !downloadItems.value.isNullOrEmpty())
    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(appBar.connection),
        containerColor = DesignTokens.Background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            CollapsingAppBar(appBar) {
                Column(Modifier.fillMaxWidth().background(DesignTokens.Background)) {
                    TopAppBar(
                        expandedHeight = settingsAppBarHeight(),
                        title = {
                            AppText(
                                text = when (dest) {
                                    DownloadDest.Settings -> stringResource(R.string.download_settings)
                                    DownloadDest.History -> stringResource(R.string.download_history)
                                    is DownloadDest.Batch -> stringResource(R.string.download_batch_details)
                                    DownloadDest.List -> stringResource(R.string.downloads)
                                },
                                size = 20,
                                line = 28,
                                weight = FontWeight.Bold,
                                color = DesignTokens.Ink,
                                maxLines = 1,
                            )
                        },
                        navigationIcon = {
                            AppIconButton(
                                icon = AppIcon.Back,
                                description = stringResource(R.string.navigate_back),
                                onClick = { if (dest != DownloadDest.List) dest = DownloadDest.List else onClose() },
                            )
                        },
                        actions = {
                            if (dest is DownloadDest.List) {
                                AppIconButton(
                                    icon = AppIcon.Clock,
                                    description = stringResource(R.string.download_history),
                                    onClick = { dest = DownloadDest.History },
                                )
                                val settings = stringResource(R.string.download_settings)
                                IconButton(
                                    onClick = { dest = DownloadDest.Settings },
                                    modifier = Modifier.semantics { contentDescription = settings },
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_settings),
                                        contentDescription = null,
                                        tint = DesignTokens.Ink,
                                    )
                                }
                            } else if (dest is DownloadDest.History &&
                                downloadItems.value.orEmpty().any(DownloadPresentation::isTerminal)) {
                                AppIconButton(
                                    icon = AppIcon.Delete,
                                    description = stringResource(R.string.download_clear_history),
                                    onClick = { clearHistoryConfirm = true },
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = DesignTokens.Background,
                            scrolledContainerColor = DesignTokens.Background,
                            titleContentColor = DesignTokens.Ink,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        ConstrainedPage {
            val motionScale = LocalMotionScale.current
            val layoutDirection = LocalLayoutDirection.current
            AnimatedContent(
                targetState = dest,
                transitionSpec = {
                    val toDepth = if (targetState == DownloadDest.List) 0 else 1
                    val fromDepth = if (initialState == DownloadDest.List) 0 else 1
                    appPageTransition(
                        forward = toDepth >= fromDepth,
                        motionScale = motionScale,
                        layoutDirection = layoutDirection,
                    )
                },
                label = "download-dest",
            ) { current ->
                when (current) {
                    DownloadDest.List -> DownloadListPane(
                        listStates = listStates,
                        downloadItems = downloadItems,
                        filter = filter,
                        onFilter = { filter = it },
                        padding = padding,
                        onOpenBatch = { dest = DownloadDest.Batch(it) },
                        onRemove = { item, mode -> viewModel.remove(item.target(), mode) },
                        onAction = ::handle,
                    )
                    is DownloadDest.Batch -> DownloadBatchPane(
                        batchId = current.batchId,
                        viewModel = viewModel,
                        padding = padding,
                        onAction = ::handle,
                    )
                    DownloadDest.Settings -> DownloadSettingsPane(
                        viewModel = viewModel,
                        padding = padding,
                    )
                    DownloadDest.History -> DownloadHistoryPane(
                        viewModel = viewModel,
                        downloadItems = downloadItems,
                        padding = padding,
                        onAction = ::handle,
                        snackbar = snackbar,
                        confirmClear = clearHistoryConfirm,
                        onDismissClear = { clearHistoryConfirm = false },
                    )
                }
            }
        }
    }

    pendingDelete?.takeUnless { keywordPolicy.rules.blocks(it.title, it.author) }?.let { item ->
        DeleteDialog(
            onDismiss = { pendingDelete = null },
            onConfirm = { mode ->
                if (KeywordFilters.blocks(item.title, item.author)) {
                    pendingDelete = null
                    return@DeleteDialog
                }
                val target = when (val id = item.itemId) {
                    null -> DownloadTarget.Task(item.taskId)
                    else -> DownloadTarget.Item(id)
                }
                haptics.perform(HapticsController.Event.CONFIRM)
                viewModel.remove(target, mode)
                pendingDelete = null
            },
        )
    }
}

@Composable
private fun DownloadListPane(
    listStates: Map<ManagerFilter, LazyListState>,
    downloadItems: State<List<DownloadItemUiState>?>,
    filter: ManagerFilter,
    onFilter: (ManagerFilter) -> Unit,
    padding: PaddingValues,
    onOpenBatch: (String) -> Unit,
    onRemove: (DownloadItemUiState, RemoveMode) -> Unit,
    onAction: (DownloadItemUiState, DownloadRowAction) -> Unit,
) {
    val loaded = downloadItems.value
    val swipeTabs = rememberSwipeTabsState(ManagerFilter.entries, filter)
    Column(
        Modifier
            .fillMaxSize()
            .padding(padding),
    ) {
        if (loaded == null || loaded.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = DownloadTokens.PageInset),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DownloadFilterChip(filter == ManagerFilter.ALL, stringResource(R.string.download_filter_all), compact = true,
                    selectionFraction = { swipeTabs.fraction(ManagerFilter.ALL) }) {
                    onFilter(ManagerFilter.ALL)
                }
                DownloadFilterChip(filter == ManagerFilter.IN_PROGRESS, stringResource(R.string.download_filter_in_progress), compact = true,
                    selectionFraction = { swipeTabs.fraction(ManagerFilter.IN_PROGRESS) }) {
                    onFilter(ManagerFilter.IN_PROGRESS)
                }
                DownloadFilterChip(filter == ManagerFilter.COMPLETED, stringResource(R.string.download_filter_completed), compact = true,
                    selectionFraction = { swipeTabs.fraction(ManagerFilter.COMPLETED) }) {
                    onFilter(ManagerFilter.COMPLETED)
                }
            }
        }
        SwipeTabs(ManagerFilter.entries, filter, onFilter, Modifier.weight(1f).fillMaxWidth(),
            enabled = loaded == null || loaded.isNotEmpty(), swipeState = swipeTabs) { tab, _ ->
            val items = remember(loaded, tab) {
                val phases = DownloadPresentation.managerFilter(tab).phases
                loaded.orEmpty().filter { phases == null || it.phase in phases }
            }
            val tabListState = listStates.getValue(tab)
            if (loaded == null) {
                DownloadsLoading()
            } else if (items.isEmpty()) {
                EmptyDownloads(filteredEmpty = loaded.isNotEmpty())
            } else {
                SelectableDownloads(items, listState = tabListState,
                    onOpen = { it.batchId?.let(onOpenBatch) }, onAction = onAction, onRemove = onRemove)
            }
        }
    }
}

@Composable
private fun DownloadsLoading(count: Int = 6) {
    val brush = rememberShimmerBrush()
    Column(
        Modifier.fillMaxSize().clearAndSetSemantics {}.padding(vertical = 4.dp),
    ) {
        repeat(count) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = DownloadTokens.PageInset, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                SkeletonBox(Modifier.size(128.dp, 72.dp), radiusDp = 8, brush = brush)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    SkeletonTextLine(0.84f, 14.dp, SkeletonRadius.SUBTITLE, brush)
                    SkeletonTextLine(0.52f, 12.dp, SkeletonRadius.SUBTITLE, brush)
                    SkeletonTextLine(0.68f, 12.dp, SkeletonRadius.SUBTITLE, brush)
                }
                Spacer(Modifier.size(DownloadTokens.RowActionWidth, DownloadTokens.MinTouch))
            }
        }
    }
}

@Composable
private fun EmptyDownloads(filteredEmpty: Boolean = false) {
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
        AppText(
            text = stringResource(if (filteredEmpty) R.string.ui_no_results_found else R.string.download_empty),
            color = DesignTokens.Secondary,
            size = 15,
            line = 22,
            weight = FontWeight.Normal,
            align = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 32.dp),
        )
    }
}

/** An emitted null is a missing batch; no emission yet is still loading. */
private data class LoadedBatch(val value: BatchUiState?)

@Composable
private fun DownloadBatchPane(
    batchId: String,
    viewModel: DownloadViewModel,
    padding: PaddingValues,
    onAction: (DownloadItemUiState, DownloadRowAction) -> Unit,
) {
    val batchFlow = remember(viewModel, batchId) { viewModel.observeBatch(batchId).map(::LoadedBatch) }
    val loaded = key(batchId) { batchFlow.collectAsStateWithLifecycle<LoadedBatch?>(null).value }
    val batch = loaded?.value
    val items = batch?.items.orEmpty()
    val stats = batch?.stats
    Column(Modifier.fillMaxSize().padding(padding)) {
        if (loaded == null) {
            val brush = rememberShimmerBrush()
            Column(
                Modifier.fillMaxWidth().clearAndSetSemantics {}.padding(horizontal = DownloadTokens.PageInset, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SkeletonTextLine(0.55f, 16.dp, SkeletonRadius.TITLE, brush)
                SkeletonTextLine(0.32f, 12.dp, SkeletonRadius.SUBTITLE, brush)
            }
            DownloadHairline()
            DownloadsLoading()
        } else {
            AppText(
                text = batch?.name.orEmpty(),
                modifier = Modifier.padding(start = DownloadTokens.PageInset, end = DownloadTokens.PageInset, top = 8.dp, bottom = 4.dp),
                color = DesignTokens.Ink,
                size = 18,
                line = 24,
                weight = FontWeight.Bold,
            )
            if (stats != null && stats.total > 0) {
                val completedText = stringResource(R.string.download_batch_progress, stats.completed, stats.total)
                val failedText = if (stats.failed > 0) {
                    stringResource(R.string.download_batch_failed_count, stats.failed)
                } else null
                AppText(
                    text = listOfNotNull(completedText, failedText).joinToString(" · "),
                    modifier = Modifier.padding(horizontal = DownloadTokens.PageInset),
                    size = 13,
                    line = 18,
                    color = DesignTokens.Secondary,
                )
                LinearProgressIndicator(
                    progress = { stats.completed.toFloat() / stats.total.toFloat() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = DownloadTokens.PageInset, vertical = 10.dp)
                        .clip(CircleShape),
                    color = AppStyle.Action,
                    trackColor = DesignTokens.Surface,
                )
            }
            // Batch controls mirror the per-row semantics offered by actionsFor.
            val target = { item: DownloadItemUiState ->
                item.itemId?.let(DownloadTarget::Item) ?: DownloadTarget.Task(item.taskId)
            }
            val pausable = remember(items) { items.filter {
                !it.skipped && it.status in setOf(
                    DownloadStatus.RUNNING,
                    DownloadStatus.PAUSING,
                    DownloadStatus.WAITING_SYSTEM,
                )
            } }
            val resumable = remember(items) { items.filter {
                !it.skipped && it.status in setOf(
                    DownloadStatus.PAUSED,
                    DownloadStatus.WAITING_NETWORK,
                    DownloadStatus.QUEUED,
                )
            } }
            if (pausable.isNotEmpty() || resumable.isNotEmpty()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = DownloadTokens.PageInset, end = DownloadTokens.PageInset, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (pausable.isNotEmpty()) {
                        Box(
                            Modifier
                                .heightIn(min = 34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(AppStyle.TonalContainer)
                                .clickable(role = Role.Button) { pausable.forEach { viewModel.pause(target(it)) } }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText(stringResource(R.string.download_pause_all), size = 13, line = 18, weight = FontWeight.Medium, color = AppStyle.OnTonalContainer)
                        }
                    }
                    if (resumable.isNotEmpty()) {
                        Box(
                            Modifier
                                .heightIn(min = 34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(AppStyle.TonalContainer)
                                .clickable(role = Role.Button) { resumable.forEach { viewModel.resume(target(it)) } }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText(stringResource(R.string.download_resume_all), size = 13, line = 18, weight = FontWeight.Medium, color = AppStyle.OnTonalContainer)
                        }
                    }
                }
            }
            if (items.isEmpty()) {
                EmptyDownloads()
            } else {
                SelectableDownloads(items,
                    onOpen = { onAction(it, DownloadRowAction.OPEN) }, onAction = onAction,
                    onRemove = { item, mode -> viewModel.remove(item.target(), mode) })
            }
        }
    }

}

@Composable
private fun DownloadSettingsPane(
    viewModel: DownloadViewModel,
    padding: PaddingValues,
) {
    var wifi by remember { mutableStateOf(viewModel.prefs.wifiOnly()) }
    var quality by remember { mutableStateOf(viewModel.prefs.defaultQuality()) }
    var connections by remember { mutableIntStateOf(viewModel.prefs.maxConnections()) }
    var showQualityDialog by remember { mutableStateOf(false) }
    val qualities = listOf("144p", "240p", "360p", "480p", "720p", "1080p", "1440p", "2160p")
    val haptic = rememberHapticAction()
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(padding),
    ) {
        val wifiInteractions = rememberAppInteractions()
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .appStateLayer(wifiInteractions, 0.dp)
                .toggleable(
                    value = wifi,
                    interactionSource = wifiInteractions,
                    indication = null,
                    role = Role.Switch,
                ) {
                    haptic()
                    wifi = it
                    viewModel.setWifiOnly(it)
                }
                .padding(horizontal = DownloadTokens.PageInset, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppText(
                stringResource(R.string.download_wifi_only),
                Modifier.weight(1f),
                size = 16,
                line = 22,
                color = DesignTokens.Ink,
            )
            Switch(checked = wifi, onCheckedChange = null)
        }
        val qualityInteractions = rememberAppInteractions()
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 62.dp)
                .appStateLayer(qualityInteractions, 0.dp)
                .hoverable(qualityInteractions)
                .clickable(interactionSource = qualityInteractions, indication = null, role = Role.Button) {
                    haptic()
                    showQualityDialog = true
                }
                .padding(horizontal = DownloadTokens.PageInset, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                AppText(
                    text = stringResource(R.string.download_quality),
                    size = 16,
                    line = 22,
                    color = DesignTokens.Ink,
                )
                AppText(
                    text = quality,
                    size = 14,
                    line = 20,
                    color = DesignTokens.Secondary,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = DownloadTokens.PageInset, vertical = 12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val connectionsLabel = stringResource(R.string.download_connections, connections)
                    .substringBefore(':')
                    .substringBefore('：')
                    .trim()
                AppText(
                    text = connectionsLabel,
                    modifier = Modifier.weight(1f),
                    size = 16,
                    line = 22,
                    color = DesignTokens.Ink,
                )
                AppText(
                    "${connections}x",
                    size = 14,
                    line = 20,
                    weight = FontWeight.Medium,
                    color = AppStyle.Action,
                )
            }
            Spacer(Modifier.height(6.dp))
            Slider(
                value = connections.toFloat(),
                onValueChange = {
                    val next = it.toInt().coerceIn(DownloadSettings.MIN_CONNECTIONS, DownloadSettings.MAX_CONNECTIONS)
                    if (next != connections) {
                        haptic()
                        connections = next
                        viewModel.setMaxConnections(next)
                    }
                },
                valueRange = DownloadSettings.MIN_CONNECTIONS.toFloat()..DownloadSettings.MAX_CONNECTIONS.toFloat(),
                steps = DownloadSettings.MAX_CONNECTIONS - DownloadSettings.MIN_CONNECTIONS - 1,
            )
        }
    }
    if (showQualityDialog) {
        AlertDialog(
            onDismissRequest = { showQualityDialog = false },
            containerColor = AppStyle.SheetPanel,
            tonalElevation = 0.dp,
            fullBleedContent = true,
            title = { AppText(stringResource(R.string.download_quality), size = 18, line = 24, weight = FontWeight.Medium) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    qualities.forEach { option ->
                        val selected = option == quality
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .background(if (selected) AppStyle.TonalContainer.copy(alpha = 0.55f) else Color.Transparent)
                                .clickable(role = Role.RadioButton) {
                                    if (!selected) haptic()
                                    quality = option
                                    viewModel.setDefaultQuality(option)
                                    showQualityDialog = false
                                }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppText(
                                option,
                                Modifier.weight(1f),
                                size = 14,
                                line = 20,
                                weight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = DesignTokens.Ink,
                            )
                            if (selected) AppIcon(AppIcon.Check, Modifier.size(18.dp), color = AppStyle.Action)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showQualityDialog = false }) {
                    AppText(stringResource(R.string.cancel), color = DesignTokens.Ink)
                }
            },
        )
    }
}

@Composable
private fun DownloadHistoryPane(
    viewModel: DownloadViewModel,
    downloadItems: State<List<DownloadItemUiState>?>,
    padding: PaddingValues,
    onAction: (DownloadItemUiState, DownloadRowAction) -> Unit,
    snackbar: SnackbarHostState,
    confirmClear: Boolean,
    onDismissClear: () -> Unit,
) {
    val items = downloadItems.value
    val terminal = remember(items) { items.orEmpty().filter(DownloadPresentation::isTerminal) }
    val scope = rememberCoroutineScope()
    var deleteFiles by remember { mutableStateOf(false) }
    val clearedMessage = stringResource(R.string.download_history_cleared)
    val failedMessage = stringResource(R.string.download_failed)
    val haptic = rememberHapticAction()
    Column(Modifier.fillMaxSize().padding(padding)) {
        if (items == null) {
            DownloadsLoading()
        } else if (terminal.isEmpty()) {
            EmptyDownloads()
        } else {
            LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) {
                items(terminal, key = { it.taskId }) { item ->
                    DownloadItemRow(
                        item = item,
                        onOpen = { onAction(item, DownloadRowAction.OPEN) },
                        onAction = { onAction(item, it) },
                    )
                }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = onDismissClear,
            containerColor = AppStyle.SheetPanel,
            tonalElevation = 0.dp,
            title = { AppText(stringResource(R.string.download_clear_history), size = 18, line = 24, weight = FontWeight.Medium) },
            text = {
                Column {
                    AppText(stringResource(R.string.download_clear_history_message), size = 14, line = 20, color = DesignTokens.Secondary)
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(value = deleteFiles, role = Role.Switch) { haptic(); deleteFiles = it },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppText(stringResource(R.string.download_delete_files), Modifier.weight(1f), size = 14, line = 20, color = DesignTokens.Ink)
                        Switch(checked = deleteFiles, onCheckedChange = null)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onDismissClear()
                    scope.launch {
                        val outcome = runCatching { viewModel.clearHistory(deleteFiles) }
                        snackbar.showSnackbar(if (outcome.isSuccess) clearedMessage else failedMessage)
                    }
                }) { AppText(stringResource(R.string.confirm), weight = FontWeight.SemiBold, color = DesignTokens.Red) }
            },
            dismissButton = {
                TextButton(onClick = onDismissClear) { AppText(stringResource(R.string.cancel), color = DesignTokens.Ink) }
            },
        )
    }
}


@Composable
private fun SettingsRow(
    title: String,
    subtitle: String?,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = DownloadTokens.MinTouch)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            AppText(title, size = 15, line = 22, weight = FontWeight.Medium, color = DesignTokens.Ink)
            if (subtitle != null) {
                AppText(subtitle, size = 12, line = 18, color = DesignTokens.Secondary)
            }
        }
        trailing?.invoke()
    }
}

@Composable
internal fun DeleteDialog(
    onDismiss: () -> Unit,
    onConfirm: (RemoveMode) -> Unit,
) {
    var files by remember { mutableStateOf(false) }
    val haptic = rememberHapticAction()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppStyle.SheetPanel,
        tonalElevation = 0.dp,
        title = { AppText(stringResource(R.string.download_delete), size = 18, line = 24, weight = FontWeight.Bold, color = DesignTokens.Ink) },
        text = {
            Row(
                Modifier.fillMaxWidth().heightIn(min = DownloadTokens.MinTouch)
                    .toggleable(value = files, role = Role.Checkbox,
                        onValueChange = { haptic(); files = it }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = files, onCheckedChange = null)
                AppText(stringResource(R.string.download_delete_local_file), Modifier.padding(start = 8.dp), size = 14, line = 20, color = DesignTokens.Ink)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(if (files) RemoveMode.RECORD_AND_FILES else RemoveMode.RECORD_ONLY)
            }) { AppText(stringResource(R.string.download_delete), weight = FontWeight.SemiBold, color = DesignTokens.Red) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { AppText(stringResource(R.string.cancel), color = DesignTokens.Ink) }
        },
    )
}

private fun openUri(context: Context, uri: String?) {
    val parsed = DownloadFileShare.parseOpenable(uri) ?: return
    runCatching { context.startActivity(DownloadFileShare.viewIntent(parsed)) }
}

private fun shareUri(context: Context, uri: String?, title: String) {
    val parsed = DownloadFileShare.parseOpenable(uri) ?: return
    runCatching {
        context.startActivity(
            Intent.createChooser(
                DownloadFileShare.sendIntent(parsed, title),
                title,
            ).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }
}

private fun copyId(context: Context, videoId: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("videoId", videoId))
    context.showMessage(context.getString(R.string.copied))
}
