package com.hhst.youtubelite.downloader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.downloader.core.DownloadTarget
import com.hhst.youtubelite.downloader.core.RemoveMode
import com.hhst.youtubelite.ui.components.AppCheckbox
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.theme.AppAppearance
import com.hhst.youtubelite.ui.theme.AppStyle
import com.hhst.youtubelite.ui.theme.ThemeMode

internal fun DownloadItemUiState.target(): DownloadTarget =
    itemId?.let(DownloadTarget::Item) ?: DownloadTarget.Task(taskId)

private val DownloadItemUiState.selectionKey get() = itemId ?: taskId

@Composable
internal fun SelectableDownloads(
    downloads: List<DownloadItemUiState>,
    onOpen: (DownloadItemUiState) -> Unit,
    onAction: (DownloadItemUiState, DownloadRowAction) -> Unit,
    onRemove: (DownloadItemUiState, RemoveMode) -> Unit,
    listState: LazyListState = rememberLazyListState(),
) {
    var keys by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var deleting by remember { mutableStateOf<List<DownloadItemUiState>?>(null) }
    val selected = downloads.filter { it.selectionKey in keys }
    val selecting = selected.isNotEmpty()
    LaunchedEffect(downloads.map { it.selectionKey }) {
        keys = keys.filter { key -> downloads.any { it.selectionKey == key } }
    }
    fun toggle(item: DownloadItemUiState) {
        keys = if (item.selectionKey in keys) keys - item.selectionKey else keys + item.selectionKey
    }
    BackHandler(selecting) { keys = emptyList() }
    val selectionBarColor = if (AppAppearance.mode == ThemeMode.Dynamic) {
        MaterialTheme.colorScheme.surfaceContainerLow
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    if (selecting) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(selectionBarColor),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val selectAll = stringResource(R.string.download_select_all)
                AppCheckbox(selected.size == downloads.size, { all ->
                    keys = if (all) downloads.map { it.selectionKey } else emptyList()
                }, Modifier.semantics { contentDescription = selectAll })
                AppText(
                    stringResource(R.string.download_selected_count, selected.size, downloads.size),
                    Modifier.weight(1f),
                    size = 14,
                    line = 20,
                    weight = FontWeight.Medium,
                    color = DesignTokens.Ink,
                )
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) { keys = emptyList() }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    AppText(stringResource(R.string.cancel), size = 13, line = 18, weight = FontWeight.Medium, color = DesignTokens.Secondary)
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val bulkActions = listOf(DownloadRowAction.PAUSE, DownloadRowAction.RESUME,
                    DownloadRowAction.CANCEL, DownloadRowAction.RETRY, DownloadRowAction.REDOWNLOAD, DownloadRowAction.DELETE)
                bulkActions.forEach { action ->
                    val eligible = selected.filter {
                        (action == DownloadRowAction.DELETE || !it.skipped) && action in DownloadPresentation.actionsFor(it)
                    }
                    if (eligible.isNotEmpty()) {
                        val isDelete = action == DownloadRowAction.DELETE
                        Box(
                            Modifier
                                .heightIn(min = 34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isDelete) DesignTokens.Red else AppStyle.TonalContainer)
                                .clickable(role = Role.Button) {
                                    if (isDelete) deleting = eligible.toList()
                                    else { eligible.forEach { onAction(it, action) }; keys = emptyList() }
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText(
                                actionLabel(action),
                                size = 13,
                                line = 18,
                                weight = FontWeight.Medium,
                                color = if (isDelete) Color.White else AppStyle.OnTonalContainer,
                            )
                        }
                    }
                }
            }
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 2.dp, bottom = 16.dp),
    ) {
        items(downloads, key = { it.selectionKey }) { item ->
            DownloadItemRow(
                item,
                onOpen = { if (selecting) toggle(item) else onOpen(item) },
                onLongClick = { toggle(item) },
                selectionMode = selecting,
                selected = item.selectionKey in keys,
                onAction = { onAction(item, it) },
            )
        }
    }
    deleting?.let { pending ->
        DeleteDialog(onDismiss = { deleting = null }, onConfirm = { mode ->
            pending.forEach { onRemove(it, mode) }
            deleting = null
            keys = emptyList()
        })
    }
}
