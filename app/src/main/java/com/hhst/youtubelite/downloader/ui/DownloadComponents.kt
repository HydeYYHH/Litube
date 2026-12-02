package com.hhst.youtubelite.downloader.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.HapticsController
import com.hhst.youtubelite.downloader.core.DownloadPhase
import com.hhst.youtubelite.downloader.core.DownloadStatus
import com.hhst.youtubelite.downloader.resolve.DownloadUnavailableReason
import com.hhst.youtubelite.ui.YoutubeThumb
import com.hhst.youtubelite.ui.components.AppCheckbox
import com.hhst.youtubelite.ui.components.AppLinearProgressIndicator as LinearProgressIndicator
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.appStateLayer
import com.hhst.youtubelite.ui.design.motionDuration
import com.hhst.youtubelite.ui.design.rememberAppInteractions
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.theme.AppStyle
import com.hhst.youtubelite.ui.theme.SettingsTokens
import org.koin.compose.koinInject

@Composable
fun DownloadThumbnail(
    url: String?,
    modifier: Modifier = Modifier,
    audioOnly: Boolean = false,
) {
    Box(
        modifier = modifier
            .aspectRatio(DownloadTokens.ThumbAspect)
            .clip(RoundedCornerShape(8.dp))
            .background(DesignTokens.Surface),
    ) {
        YoutubeThumb(
            url = url,
            placeholderColor = DesignTokens.Surface,
            modifier = Modifier.fillMaxSize(),
        )
        if (audioOnly) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(AppIcon.Music, Modifier.size(12.dp), color = Color.White)
            }
        }
    }
}

@Composable
fun DownloadCapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
    iconRes: Int = 0,
) {
    val desc = contentDescription ?: text
    val haptic = rememberHapticAction()
    Button(
        onClick = { haptic(); onClick() },
        enabled = enabled,
        modifier = modifier
            .heightIn(min = DownloadTokens.MinTouch)
            .semantics { this.contentDescription = desc },
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = AppStyle.Action,
            contentColor = AppStyle.OnAction,
            disabledContainerColor = DesignTokens.Ghost,
            disabledContentColor = DesignTokens.Secondary.copy(alpha = 0.6f),
        ),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
    ) {
        if (iconRes != 0) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable
fun DownloadFilterChip(
    selected: Boolean,
    label: String,
    compact: Boolean = false,
    capsule: Boolean = false,
    selectionFraction: (() -> Float)? = null,
    onClick: () -> Unit,
) {
    val haptics: HapticsController = koinInject()
    val motionScale = LocalMotionScale.current
    val interactions = rememberAppInteractions()
    val selectedBg = AppStyle.Action
    val selectedFg = AppStyle.OnAction
    val fraction = selectionFraction?.invoke()
    val bg = if (fraction != null) lerpColor(DesignTokens.Surface, selectedBg, fraction) else animateColorAsState(
        targetValue = if (selected) selectedBg else DesignTokens.Surface,
        animationSpec = tween(motionDuration(140, motionScale)),
        label = "download-chip-bg",
    ).value
    val fg = if (fraction != null) lerpColor(DesignTokens.Ink, selectedFg, fraction) else animateColorAsState(
        targetValue = if (selected) selectedFg else DesignTokens.Ink,
        animationSpec = tween(motionDuration(140, motionScale)),
        label = "download-chip-fg",
    ).value
    val shape = if (capsule) CircleShape else RoundedCornerShape(8.dp)
    Box(
        Modifier
            .heightIn(min = DownloadTokens.MinTouch)
            .hoverable(interactions)
            .selectable(
                selected = selected,
                interactionSource = interactions,
                indication = null,
                role = Role.Tab,
                onClick = { if (!selected) haptics.perform(HapticsController.Event.SELECTION); onClick() },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .widthIn(min = 48.dp)
                .heightIn(min = if (compact) 32.dp else 34.dp)
                .clip(shape)
                .background(bg)
                .border(0.5.dp, lerpColor(DesignTokens.Border.copy(alpha = 0.45f), Color.Transparent,
                    fraction ?: if (selected) 1f else 0f), shape)
                .appStateLayer(interactions, if (capsule) 18.dp else 8.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            AppText(
                text = label,
                size = 14,
                line = 20,
                weight = FontWeight.Medium,
                color = fg,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun DownloadHairline() {
    HorizontalDivider(
        thickness = 0.5.dp,
        color = DesignTokens.Border,
    )
}

@Composable
fun DownloadItemRow(
    item: DownloadItemUiState,
    onOpen: () -> Unit,
    onAction: (DownloadRowAction) -> Unit,
    onLongClick: (() -> Unit)? = null,
    selectionMode: Boolean = false,
    selected: Boolean = false,
) {
    var moreExpanded by remember(item.itemId ?: item.taskId) { mutableStateOf(false) }
    val haptic = rememberHapticAction()
    val interactions = rememberAppInteractions()
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = DownloadTokens.MinTouch)
            .background(if (selected) AppStyle.TonalContainer.copy(alpha = 0.45f) else Color.Transparent)
            .appStateLayer(interactions, 0.dp)
            .hoverable(interactions)
            .combinedClickable(
                interactionSource = interactions,
                indication = null,
                onClick = { if (selectionMode) haptic(); onOpen() },
                onLongClick = onLongClick,
            )
            .semantics { if (selectionMode) this.selected = selected }
            .padding(start = DownloadTokens.PageInset, end = 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        val stacked = maxWidth < 320.dp || LocalDensity.current.fontScale > 1.3f
        Column {
            Row(verticalAlignment = Alignment.Top) {
                DownloadThumbnail(
                    url = item.thumbnailUrl,
                    modifier = Modifier.width(if (stacked) 96.dp else 132.dp),
                    audioOnly = item.audioOnly,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        minLines = 1,
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Medium,
                        fontSize = SettingsTokens.BODY_SIZE.sp,
                        lineHeight = SettingsTokens.BODY_LINE.sp,
                        color = DesignTokens.Ink,
                    )
                    Text(
                        text = item.author.orEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = DesignTokens.Secondary,
                    )
                    if (!stacked) DownloadRowDetails(item, stacked = false)
                }
                if (selectionMode) AppCheckbox(selected, { onOpen() })
                val actions = DownloadPresentation.actionsFor(item)
                val moreLabel = stringResource(R.string.download_more_actions)
                if (!selectionMode) Box {
                    IconButton(
                        onClick = { moreExpanded = true },
                        modifier = Modifier
                            .width(DownloadTokens.RowActionWidth).height(DownloadTokens.MinTouch)
                            .semantics { contentDescription = moreLabel },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_more),
                            contentDescription = null,
                            tint = DesignTokens.Ink,
                            modifier = Modifier.size(DownloadTokens.Icon),
                        )
                    }
                    DropdownMenu(
                        expanded = moreExpanded,
                        onDismissRequest = { moreExpanded = false },
                        modifier = Modifier.widthIn(min = 200.dp, max = 280.dp).heightIn(max = 360.dp),
                        shape = RoundedCornerShape(DownloadTokens.PanelCorner),
                        containerColor = AppStyle.SheetPanel,
                        shadowElevation = 6.dp,
                        tonalElevation = 0.dp,
                    ) {
                        actions.forEach { action ->
                            val label = actionLabel(action)
                            val tint = if (action == DownloadRowAction.DELETE) DesignTokens.Red else DesignTokens.Ink
                            DropdownMenuItem(
                                text = { AppText(label, size = 14, line = 20, color = tint, maxLines = 1) },
                                leadingIcon = {
                                    Icon(painterResource(actionIcon(action)), contentDescription = null,
                                        modifier = Modifier.size(20.dp), tint = tint)
                                },
                                onClick = {
                                    moreExpanded = false
                                    onAction(action)
                                },
                                modifier = Modifier.heightIn(min = DownloadTokens.MinTouch)
                                    .semantics { contentDescription = label },
                            )
                        }
                    }
                }
            }
            if (stacked) {
                Spacer(Modifier.height(8.dp))
                DownloadRowDetails(item, stacked = true)
            }
        }
    }
}

@Composable
private fun DownloadRowDetails(item: DownloadItemUiState, stacked: Boolean) {
    val phase = DownloadPresentation.phaseCopy(item)
    val phaseText = stringResource(phaseString(phase))
    val quality = item.qualityLabel.orEmpty()
    val size = item.expectedBytes?.let { DownloadPresentation.formatBytes(it) }.orEmpty()
    val kind = when {
        item.attachmentsOnly -> stringResource(R.string.download_kind_attachments)
        item.audioOnly -> stringResource(R.string.download_audio)
        else -> ""
    }
    val progressText = DownloadPresentation.progressText(item.status, item.progressBytes, item.expectedBytes)
    val failure = DownloadPresentation.failureReason(item)?.let { failureCopy(it) }
    Column(Modifier.fillMaxWidth()) {
        val meta = listOf(kind, quality, size).filter { it.isNotBlank() }.joinToString(" · ")
        // Preserve normal row height across status changes; stacked rows grow with their text.
        if (stacked && meta.isNotBlank()) Text(
            text = meta,
            modifier = overflowMarquee(),
            minLines = 1,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f),
            lineHeight = 16.sp,
        )
        Text(
            text = if (stacked) phaseText else listOf(meta, phaseText).filter { it.isNotBlank() }.joinToString(" · "),
            modifier = overflowMarquee(),
            minLines = 1,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            lineHeight = 16.sp,
        )
        if (!stacked || failure != null || !progressText.isNullOrBlank()) Text(
            text = failure ?: progressText.orEmpty(),
            modifier = overflowMarquee(),
            minLines = 1,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            fontSize = 12.sp,
            color = if (failure != null) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            lineHeight = 16.sp,
        )
        Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp)) {
            if (DownloadPresentation.isActivePhase(item.phase) &&
                item.status != DownloadStatus.FAILED && item.status != DownloadStatus.CANCELLED &&
                (item.status == DownloadStatus.RUNNING || item.progressBytes > 0L)) {
                val fraction = if (item.phase == DownloadPhase.TRANSFER) {
                    DownloadPresentation.progressFraction(item.progressBytes, item.expectedBytes)
                } else null
                val barModifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape)
                if (fraction != null) {
                    val smoothFraction by animateFloatAsState(
                        targetValue = fraction.coerceIn(0f, 1f),
                        animationSpec = spring(dampingRatio = 0.85f, stiffness = 300f),
                        label = "download-row-progress",
                    )
                    LinearProgressIndicator(progress = { smoothFraction }, modifier = barModifier,
                        color = AppStyle.Action, trackColor = DesignTokens.Surface)
                } else if (item.status == DownloadStatus.RUNNING) {
                    LinearProgressIndicator(modifier = barModifier,
                        color = AppStyle.Action, trackColor = DesignTokens.Surface)
                }
            }
        }
    }
}

@Composable
private fun overflowMarquee(): Modifier = if (LocalMotionScale.current > 0f) {
    Modifier.fillMaxWidth().basicMarquee(iterations = 3, initialDelayMillis = 1_500, velocity = 24.dp)
} else Modifier.fillMaxWidth()

@Composable
internal fun actionLabel(action: DownloadRowAction): String = stringResource(
    when (action) {
        DownloadRowAction.PAUSE -> R.string.action_pause
        DownloadRowAction.RESUME -> R.string.download_resume
        DownloadRowAction.CANCEL -> R.string.cancel
        DownloadRowAction.RETRY -> R.string.retry
        DownloadRowAction.REDOWNLOAD -> R.string.download_redownload
        DownloadRowAction.OPEN -> R.string.download_open
        DownloadRowAction.SHARE -> R.string.share
        DownloadRowAction.COPY_ID -> R.string.download_copy_id
        DownloadRowAction.DELETE -> R.string.download_delete
    },
)

@Composable
private fun failureCopy(reason: String): String = when {
    reason == "ENOSPC" -> stringResource(R.string.download_reason_storage)
    reason == "ENOMEM" || reason.startsWith("Failed to allocate") -> stringResource(R.string.download_reason_memory)
    reason == "403" || reason == "http-403" -> stringResource(R.string.download_reason_forbidden)
    reason.startsWith("429:") || reason == "http-429" -> stringResource(R.string.download_reason_rate_limit)
    DownloadUnavailableReason.entries.any { it.name == reason } ->
        unavailableCopy(reason)
    else -> reason
}

internal fun actionIcon(action: DownloadRowAction): Int = when (action) {
    DownloadRowAction.PAUSE -> R.drawable.ic_pause
    DownloadRowAction.RESUME -> R.drawable.ic_play
    DownloadRowAction.RETRY, DownloadRowAction.REDOWNLOAD -> R.drawable.ic_replay
    DownloadRowAction.OPEN -> R.drawable.ic_play
    DownloadRowAction.SHARE -> R.drawable.ic_share
    DownloadRowAction.COPY_ID -> R.drawable.ic_copy
    DownloadRowAction.CANCEL -> R.drawable.ic_close
    DownloadRowAction.DELETE -> R.drawable.ic_delete
}

internal fun phaseString(phase: PhaseCopy): Int = when (phase) {
    PhaseCopy.RESOLVING -> R.string.download_phase_resolve
    PhaseCopy.TRANSFERRING -> R.string.download_phase_transfer
    PhaseCopy.WAITING_PROCESS -> R.string.download_phase_waiting_process
    PhaseCopy.WAITING_NETWORK -> R.string.download_waiting_network
    PhaseCopy.MERGING -> R.string.download_phase_merging
    PhaseCopy.SAVING -> R.string.download_phase_saving
    PhaseCopy.COMPLETE -> R.string.download_complete
    PhaseCopy.FILE_NOT_FOUND -> R.string.download_file_not_found
    PhaseCopy.PAUSED -> R.string.download_paused
    PhaseCopy.FAILED -> R.string.download_failed
    PhaseCopy.CANCELLED -> R.string.download_cancelled
    PhaseCopy.QUEUED -> R.string.download_queued
}
