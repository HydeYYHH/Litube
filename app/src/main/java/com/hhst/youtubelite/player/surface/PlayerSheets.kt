package com.hhst.youtubelite.player.surface

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.downloader.ui.DownloadEntries
import com.hhst.youtubelite.downloader.ui.DownloadUi
import com.hhst.youtubelite.extractor.VideoId
import com.hhst.youtubelite.player.PlayerUiState
import com.hhst.youtubelite.player.QueueItem
import com.hhst.youtubelite.player.engine.LoopMode
import com.hhst.youtubelite.player.engine.PlaybackDiagnostics
import com.hhst.youtubelite.ui.components.AppSheetHandle
import com.hhst.youtubelite.ui.components.audioTrackLabel
import com.hhst.youtubelite.ui.components.watchSheetHeight
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.theme.AppStyle
import com.hhst.youtubelite.ui.theme.SettingsTokens

import kotlinx.coroutines.flow.StateFlow
sealed interface PlayerSheet {
    data object More : PlayerSheet
    data object SubtitleStyle : PlayerSheet
    data object Queue : PlayerSheet
    data object Chapters : PlayerSheet
}

sealed interface PlayerDialog {
    data object EndBehavior : PlayerDialog
    data object Quality : PlayerDialog
    data object Speed : PlayerDialog
    data object Resize : PlayerDialog
    data object Audio : PlayerDialog
    /** Caption track picker; same onSubtitle semantics as the chrome anchor menu. */
    data object Captions : PlayerDialog
    data object Info : PlayerDialog
    data object Cast : PlayerDialog
    data object SleepTimer : PlayerDialog
}

sealed interface PlayerAnchorMenu {
    data object Subtitles : PlayerAnchorMenu
}

/** A null value selects Auto or the default. */
internal class OptionRow<T>(
    val value: T?,
    val label: String,
    val enabled: Boolean = true,
)

@Composable
fun PlayerSheetHost(
    sheet: PlayerSheet?,
    state: PlayerUiState,
    positionState: State<Long>,
    callbacks: PlayerSurfaceCallbacks,
    onDismiss: () -> Unit,
    onOpenDialog: (PlayerDialog) -> Unit,
    onNavigate: (PlayerSheet) -> Unit,
    onOpenQueue: (() -> Unit)? = null,
) {
    if (sheet == null) return
    val context = LocalContext.current
    val queueAdded = stringResource(R.string.queue_item_added)
    val jumpedTemplate = stringResource(R.string.jumped_to_segment)
    PlayerModalSheet(onDismiss = onDismiss, fullscreen = state.fullscreen && !state.mini) {
        when (sheet) {
            PlayerSheet.More -> MoreSheet(
                onQueue = onOpenQueue,
                onLoop = onOpenQueue?.let { { onDismiss(); onOpenDialog(PlayerDialog.EndBehavior) } },
                loopMode = state.loopMode,
                onSpeed = { onDismiss(); onOpenDialog(PlayerDialog.Speed) },
                onQuality = { onDismiss(); onOpenDialog(PlayerDialog.Quality) },
                showPip = state.pipAvailable,
                onResize = { onDismiss(); onOpenDialog(PlayerDialog.Resize) },
                onCast = {
                    onDismiss()
                    onOpenDialog(PlayerDialog.Cast)
                },
                onPip = { callbacks.onPip(); onDismiss() },
                onAudio = { onDismiss(); callbacks.onAudioMenuOpened(); onOpenDialog(PlayerDialog.Audio) },
                onSubtitleStyle = { onNavigate(PlayerSheet.SubtitleStyle) },
                onInfo = {
                    onDismiss()
                    onOpenDialog(PlayerDialog.Info)
                },
                onDownload = {
                    DownloadEntries.single(
                        state.videoId,
                        state.title,
                        state.author,
                        state.videoId?.let(VideoId::thumbnailUrl),
                    )?.let { DownloadEntries.show(context, it) }
                    onDismiss()
                },
                onShare = { callbacks.onShare(); onDismiss() },
                onQueueAdd = {
                    state.videoId?.let { id ->
                        callbacks.onQueueAdd(QueueItem(id, VideoId.watchUrl(id), state.title, state.author, VideoId.thumbnailUrl(id)))
                        callbacks.onHint(queueAdded)
                    }
                    onDismiss()
                },
                onSleepTimer = {
                    onDismiss()
                    onOpenDialog(PlayerDialog.SleepTimer)
                },
                sleepTimerDetail = formatSleepTimerBadge(state),
            )
            PlayerSheet.SubtitleStyle -> SubtitleStyleEditor(
                style = state.subtitleStyle,
                coverUrl = state.videoId?.let { VideoId.thumbnailUrl(it) },
                onChange = callbacks::onSubtitleStyle,
                onBack = { onNavigate(PlayerSheet.More) },
                onDismiss = onDismiss,
            )
            PlayerSheet.Queue -> QueueSheet(
                items = state.queueItems,
                currentId = state.queueEntryId,
                loopMode = state.loopMode,
                isPlaying = state.isPlaying,
                onItem = { callbacks.onQueueEntry(it); onDismiss() },
                onClear = callbacks::onQueueClear,
                onRemove = callbacks::onQueueRemove,
                onLoop = { onOpenDialog(PlayerDialog.EndBehavior) },
                onClose = onDismiss,
                onMove = callbacks::onQueueMove,
                owner = state.queueOwner,
                onDownloadAll = {
                    DownloadUi.showBatchConfirm(context, DownloadEntries.queueSnapshot(state.queueItems))
                },
                onDownloadItem = { item ->
                    DownloadEntries.single(item)?.let { DownloadEntries.show(context, it) }
                },
                title = stringResource(R.string.queue),
                onClearRecommendations = callbacks::onQueueClearRecommendations,
            )
            PlayerSheet.Chapters -> ChaptersSheet(
                chapters = state.chapters,
                durationMs = state.durationMs,
                segments = state.sponsorSegments,
                positionState = positionState,
                fallbackThumb = state.videoId?.let { VideoId.thumbnailUrl(it) },
                onSeek = { startMs, label ->
                    callbacks.onSeek(startMs)
                    callbacks.onHint(jumpedTemplate.format(label))
                    onDismiss()
                },
                onPreviewSeek = { startMs, label ->
                    callbacks.onSeek(startMs)
                    callbacks.onHint(jumpedTemplate.format(label))
                },
                onDismiss = onDismiss,
                loopedChapterIndex = state.loopedChapterIndex,
                onLoopChapter = callbacks::onLoopChapter,
                onShareChapter = callbacks::onShareAt,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerModalSheet(
    onDismiss: () -> Unit,
    fullscreen: Boolean = false,
    expanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (fullscreen) {
        FullscreenPlayerSheet(onDismiss, content)
        return
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.statusBarsPadding().testTag("player-modal-sheet"),
        sheetState = sheetState,
        sheetMaxWidth = Dp.Unspecified,
        containerColor = AppStyle.Panel,
        shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        // Keep anchor constraints at window size: sizing the outer modifier would make Material calculate an expanded anchor at zero.
        Column((if (expanded) Modifier.fillMaxHeight(.94f) else Modifier)
            .fillMaxWidth().watchSheetHeight().navigationBarsPadding()) {
            AppSheetHandle()
            content()
        }
    }
}

@Composable
fun PlayerDialogHost(
    dialog: PlayerDialog?,
    state: PlayerUiState,
    callbacks: PlayerSurfaceCallbacks,
    onDismiss: () -> Unit,
    onCopyHint: (String) -> Unit = {},
    onRefreshCastState: () -> Unit = {},
    diagnosticsFlow: StateFlow<PlaybackDiagnostics>? = null,
) {
    if (dialog == null) return
    when (dialog) {
        PlayerDialog.EndBehavior -> OptionDialog(
            title = stringResource(R.string.settings_playback),
            rows = LoopMode.entries.map { OptionRow(it, stringResource(PlayerUi.loopLabelRes(it))) },
            selected = state.loopMode,
            onPick = { it?.let(callbacks::onLoopMode); onDismiss() },
            onDismiss = onDismiss,
            fullscreen = state.fullscreen && !state.mini,
            tag = "player-dialog-end-behavior",
        )
        PlayerDialog.Quality -> OptionDialog(
            title = stringResource(R.string.player_info_quality),
            rows = listOf(OptionRow<String>(null, stringResource(R.string.player_quality_auto))) +
                state.qualities.map { OptionRow(it, it) },
            selected = state.qualityLabel,
            onPick = { callbacks.onQuality(it); onDismiss() },
            onDismiss = onDismiss,
            fullscreen = state.fullscreen && !state.mini,
            tag = "player-dialog-quality",
        )
        PlayerDialog.Speed -> OptionDialog(
            title = stringResource(R.string.info_playback_speed),
            rows = PlayerUi.SpeedChoices.map { OptionRow(it, PlayerUi.speedLabel(it)) },
            selected = state.speed,
            onPick = { it?.let(callbacks::onSpeed); onDismiss() },
            onDismiss = onDismiss,
            fullscreen = state.fullscreen && !state.mini,
            tag = "player-dialog-speed",
        )
        PlayerDialog.Resize -> ResizeDialog(
            selected = state.resizeMode,
            onPick = { callbacks.onResize(it); onDismiss() },
            onDismiss = onDismiss,
            fullscreen = state.fullscreen && !state.mini,
        )
        PlayerDialog.Audio -> OptionDialog(
            title = stringResource(R.string.audio_track),
            rows = buildList<OptionRow<String>> {
                add(OptionRow(null, stringResource(if (state.loading && state.audioTracks.isEmpty()) R.string.a11y_loading else R.string.player_audio_default),
                    enabled = !state.loading || state.audioTracks.isNotEmpty()))
                state.audioTracks.forEach { add(OptionRow(it.key, audioTrackLabel(it))) }
            },
            selected = state.audioTrackKey,
            onPick = { callbacks.onAudioTrack(it); onDismiss() },
            onDismiss = onDismiss,
            fullscreen = state.fullscreen && !state.mini,
            tag = "player-dialog-audio",
        )
        PlayerDialog.Captions -> OptionDialog(
            title = stringResource(R.string.subtitles),
            rows = if (state.subtitleTracks.isEmpty()) {
                listOf(OptionRow<String>(null, stringResource(R.string.no_subtitles), enabled = false))
            } else {
                state.subtitleTracks.map { track ->
                    val lang = PlayerUi.languageLabel(track.language)
                    OptionRow(track.key, if (track.autoGenerated) "$lang ${stringResource(R.string.subtitle_auto_generated)}" else lang)
                }
            },
            selected = if (state.subtitleEnabled) state.subtitleKey else null,
            onPick = { it?.let(callbacks::onSubtitle); onDismiss() },
            onDismiss = onDismiss,
            fullscreen = state.fullscreen && !state.mini,
            tag = "player-dialog-captions",
        )
        PlayerDialog.Info -> InfoDialog(
            state = state,
            onDismiss = onDismiss,
            onCopyHint = onCopyHint,
            diagnosticsFlow = diagnosticsFlow,
        )
        PlayerDialog.Cast -> CastDialog(
            state = state,
            onDevice = { callbacks.onCastDevice(it) },
            onStop = { callbacks.onCastStop(); onDismiss() },
            onShareLink = { callbacks.onShareCastLink() },
            onCloseLink = callbacks::onCloseCastLink,
            onRefresh = onRefreshCastState,
            onDiscovery = callbacks::onCastDiscovery,
            onDismiss = onDismiss,
        )
        PlayerDialog.SleepTimer -> SleepTimerDialog(
            state = state,
            onMinutes = callbacks::onSleepTimerMinutes,
            onExtend = callbacks::onSleepTimerExtend,
            onEndOfTrack = callbacks::onSleepTimerEndOfTrack,
            onCancel = callbacks::onSleepTimerCancel,
            onDismiss = onDismiss,
            fullscreen = state.fullscreen && !state.mini,
        )
    }
}

@Composable
internal fun formatSleepTimerBadge(state: PlayerUiState): String? = when {
    state.sleepTimerEndOfTrack -> stringResource(R.string.sleep_timer_end_of_track)
    else -> state.sleepTimerRemainingMs?.takeIf { it > 0L }?.let { ms ->
        val totalSec = (ms + 999L) / 1000L
        "%d:%02d".format(totalSec / 60, totalSec % 60)
    }
}

@Composable
internal fun SleepTimerDialog(
    state: PlayerUiState,
    onMinutes: (Int) -> Unit,
    onExtend: (Int) -> Unit,
    onEndOfTrack: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    fullscreen: Boolean = false,
) {
    val haptic = rememberHapticAction()
    val badge = formatSleepTimerBadge(state)
    PlayerModalDialog(onDismiss, fullscreen, tag = "player-dialog-sleep-timer") {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.sleep_timer),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (badge != null) {
                    Text(
                        text = badge,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            @Composable
            fun optionRow(label: String, selected: Boolean, onClick: () -> Unit) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected = selected, role = Role.RadioButton) {
                            haptic()
                            onClick()
                            onDismiss()
                        }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = label,
                        modifier = Modifier.weight(1f),
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.size(12.dp))
                    if (selected) {
                        Icon(
                            painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    } else {
                        Spacer(Modifier.size(24.dp))
                    }
                }
            }
            optionRow(stringResource(R.string.sleep_timer_off), !state.sleepTimerActive) {
                onCancel()
            }
            listOf(15, 30, 45, 60).forEach { minutes ->
                optionRow(stringResource(R.string.sleep_timer_minutes, minutes), false) {
                    onMinutes(minutes)
                }
            }
            optionRow(stringResource(R.string.sleep_timer_end_of_track), state.sleepTimerEndOfTrack) {
                onEndOfTrack()
            }
            if (state.sleepTimerRemainingMs != null && state.sleepTimerRemainingMs > 0L) {
                HorizontalDivider(
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f),
                )
                optionRow(stringResource(R.string.sleep_timer_extend), false) {
                    onExtend(5)
                }
            }
        }
    }
}

@Composable
private fun MoreSheet(
    onQueue: (() -> Unit)?,
    onLoop: (() -> Unit)?,
    loopMode: LoopMode,
    onSpeed: (() -> Unit)?,
    onQuality: (() -> Unit)?,
    showPip: Boolean,
    onResize: () -> Unit,
    onCast: () -> Unit,
    onPip: () -> Unit,
    onAudio: () -> Unit,
    onSubtitleStyle: () -> Unit,
    onInfo: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onQueueAdd: () -> Unit,
    onSleepTimer: () -> Unit,
    sleepTimerDetail: String?,
) {
    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
    ) {
        onQuality?.let { MoreRow(R.drawable.ic_quality, stringResource(R.string.player_info_quality), onClick = it) }
        onSpeed?.let { MoreRow(R.drawable.ic_playback_speed, stringResource(R.string.info_playback_speed), onClick = it) }
        MoreRow(
            appIcon = AppIcon.Clock,
            label = stringResource(R.string.sleep_timer),
            detail = sleepTimerDetail,
            onClick = onSleepTimer,
        )
        MoreRow(R.drawable.ic_track, stringResource(R.string.audio_track), onClick = onAudio)
        MoreRow(R.drawable.ic_subtitles_on, stringResource(R.string.subtitle_style), onClick = onSubtitleStyle)
        MoreRow(R.drawable.ic_resize, stringResource(R.string.resize_mode), onClick = onResize)
        MoreDivider()
        onQueue?.let { MoreRow(R.drawable.ic_queue, stringResource(R.string.queue), onClick = it) }
        MoreRow(R.drawable.ic_queue_add, stringResource(R.string.add_to_queue), onClick = onQueueAdd)
        onLoop?.let { MoreRow(PlayerUi.loopIcon(loopMode), stringResource(PlayerUi.loopLabelRes(loopMode)), onClick = it) }
        MoreDivider()
        MoreRow(R.drawable.ic_cast, stringResource(R.string.cast), onClick = onCast)
        if (showPip) MoreRow(R.drawable.ic_pip, stringResource(R.string.pip), onClick = onPip)
        MoreRow(R.drawable.ic_download, stringResource(R.string.download), onClick = onDownload)
        MoreRow(R.drawable.ic_share, stringResource(R.string.share), onClick = onShare)
        MoreDivider()
        MoreRow(R.drawable.ic_info, stringResource(R.string.info), onClick = onInfo)
    }
}

@Composable
private fun MoreDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
}

@Composable
private fun MoreRow(
    icon: Int? = null,
    label: String,
    appIcon: AppIcon? = null,
    detail: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = SettingsTokens.RowHeight)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (appIcon != null) {
            AppIcon(
                icon = appIcon,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(end = 16.dp)
                    .size(24.dp),
            )
        } else if (icon != null) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(end = 16.dp)
                    .size(24.dp),
            )
        }
        Text(
            text = label,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (!detail.isNullOrBlank()) {
            Text(
                text = detail,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
