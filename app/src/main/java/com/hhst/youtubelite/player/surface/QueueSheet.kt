package com.hhst.youtubelite.player.surface

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.HapticsController
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.player.QueueItem
import com.hhst.youtubelite.player.QueueOrigin
import com.hhst.youtubelite.player.QueueOwner
import com.hhst.youtubelite.player.engine.LoopMode
import com.hhst.youtubelite.ui.YoutubeThumb
import com.hhst.youtubelite.ui.components.AppAlertDialog as AlertDialog
import com.hhst.youtubelite.ui.components.AppTextButton as TextButton
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.AppIconButton
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.appStateLayer
import com.hhst.youtubelite.ui.design.motionDuration
import com.hhst.youtubelite.ui.design.rememberAppInteractions
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.theme.AppStyle
import kotlinx.coroutines.launch

@Composable
internal fun QueueSheet(
    items: List<QueueItem>,
    currentId: String?,
    loopMode: LoopMode,
    onItem: (String) -> Unit,
    onClear: () -> Unit,
    onRemove: (String) -> Unit,
    onLoop: (() -> Unit)?,
    onClose: () -> Unit,
    onMove: (Int, Int, QueueOwner?) -> Unit,
    /** Queue owner at composition time; drag commits carry the owner captured at start. */
    owner: QueueOwner = QueueOwner.DEVICE,
    onDownloadAll: () -> Unit = {},
    onDownloadItem: (QueueItem) -> Unit = {},
    repeatAll: Boolean = false,
    title: String? = null,
    onClearRecommendations: (() -> Unit)? = null,
    isPlaying: Boolean = true,
) {
    var confirmClear by remember { mutableStateOf(false) }
    val haptic = rememberHapticAction(HapticsController.Event.HOLD)
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val drag = remember(listState) { QueueDragState(listState, scope, items) }
    val source = rememberUpdatedState(items)
    val move = rememberUpdatedState(onMove)
    val ownerState = rememberUpdatedState(owner)
    val density = LocalDensity.current
    LaunchedEffect(items) { drag.synchronize(items) }
    LaunchedEffect(items.isNotEmpty()) {
        val index = items.indexOfFirst { it.entryId == currentId }
        if (index >= 0) listState.scrollToItem(index)
    }
    LaunchedEffect(drag.draggingKey) {
        if (drag.draggingKey == null) return@LaunchedEffect
        val edge = with(density) { AUTO_SCROLL_EDGE_DP.dp.toPx() }
        val speed = with(density) { AUTO_SCROLL_SPEED_DP.dp.toPx() }
        var lastFrame = 0L
        while (drag.draggingKey != null) {
            val now = withFrameNanos { it }
            if (lastFrame != 0L) {
                val dt = ((now - lastFrame) / 1_000_000_000f).coerceIn(0f, .05f)
                val info = listState.layoutInfo
                val y = drag.pointerY
                val fraction = when {
                    y < info.viewportStartOffset + edge ->
                        -((info.viewportStartOffset + edge - y) / edge).coerceIn(0f, 1f)
                    y > info.viewportEndOffset - edge ->
                        ((y - info.viewportEndOffset + edge) / edge).coerceIn(0f, 1f)
                    else -> 0f
                }
                if (fraction != 0f) listState.dispatchRawDelta(speed * fraction * dt)
            }
            lastFrame = now
            drag.reorderVisible()
        }
    }

    val currentIndex = remember(drag.items, currentId) {
        drag.items.indexOfFirst { it.entryId == currentId }
    }
    Column(Modifier.padding(bottom = 16.dp)) {
        if (title != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppText(
                    text = title,
                    size = 20,
                    line = 26,
                    weight = FontWeight.Medium,
                    color = DesignTokens.Ink,
                    maxLines = 1,
                )
                if (drag.items.isNotEmpty()) {
                    val positionSummary = if (currentIndex >= 0) {
                        "${currentIndex + 1} / ${drag.items.size}"
                    } else {
                        "${drag.items.size}"
                    }
                    AppText(
                        text = positionSummary,
                        size = 13,
                        line = 18,
                        color = DesignTokens.Secondary,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.weight(1f))
                AppIconButton(
                    icon = AppIcon.Close,
                    description = stringResource(R.string.close),
                    onClick = onClose,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (onLoop != null) {
                val loopLabel = stringResource(if (repeatAll) R.string.playback_repeat_all else PlayerUi.loopLabelRes(loopMode))
                val loopHighlighted = repeatAll || loopMode != LoopMode.QUEUE_NEXT
                QueueActionPill(
                    label = loopLabel,
                    highlighted = loopHighlighted,
                    onClick = onLoop,
                    icon = { color ->
                        if (repeatAll) AppIcon(AppIcon.RepeatAll, Modifier.size(16.dp), color = color)
                        else Icon(
                            painter = painterResource(PlayerUi.loopIcon(loopMode)),
                            contentDescription = null,
                            tint = color,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
            }
            QueueActionPill(
                label = stringResource(R.string.download_queue),
                enabled = items.isNotEmpty(),
                onClick = onDownloadAll,
                icon = { color -> AppIcon(AppIcon.Download, Modifier.size(16.dp), color = color) },
            )
            QueueActionPill(
                label = stringResource(R.string.clear_queue),
                enabled = items.isNotEmpty(),
                onClick = { confirmClear = true },
                icon = { color -> AppIcon(AppIcon.Delete, Modifier.size(16.dp), color = color) },
            )
            if (title == null) {
                Spacer(Modifier.width(4.dp))
                AppIconButton(
                    icon = AppIcon.Close,
                    description = stringResource(R.string.close),
                    diameter = 40.dp,
                    onClick = onClose,
                )
            }
        }
        if (confirmClear) {
            AlertDialog(
                onDismissRequest = { confirmClear = false },
                containerColor = AppStyle.Panel,
                title = {
                    AppText(
                        stringResource(R.string.clear_queue),
                        size = 18,
                        line = 24,
                        weight = FontWeight.Bold,
                        color = DesignTokens.Ink,
                    )
                },
                text = {
                    AppText(
                        stringResource(R.string.clear_queue_confirm),
                        size = 14,
                        line = 20,
                        color = DesignTokens.Secondary,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmClear = false
                        onClear()
                    }) {
                        AppText(stringResource(R.string.ok), weight = FontWeight.SemiBold, color = DesignTokens.Red)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmClear = false }) {
                        AppText(stringResource(R.string.cancel), color = DesignTokens.Ink)
                    }
                },
            )
        }
        if (drag.items.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(DesignTokens.Surface),
                    contentAlignment = Alignment.Center,
                ) {
                    AppIcon(AppIcon.Queue, Modifier.size(26.dp), color = DesignTokens.Secondary)
                }
                Spacer(Modifier.height(12.dp))
                AppText(
                    text = stringResource(R.string.queue_empty),
                    size = 15,
                    line = 20,
                    weight = FontWeight.Medium,
                    color = DesignTokens.Secondary,
                    align = TextAlign.Center,
                )
            }
        } else {
            val hasRecommendations = remember(drag.items) {
                drag.items.any { it.origin == QueueOrigin.RECOMMENDATION }
            }
            val hasClearableRecommendations = remember(drag.items, currentId) {
                drag.items.any { it.origin == QueueOrigin.RECOMMENDATION && it.entryId != currentId }
            }
            val hasSections = remember(drag.items, hasRecommendations) {
                hasRecommendations || drag.items.asSequence().map { it.origin }.distinct().take(2).count() > 1
            }
            val showJumpToCurrent by remember(currentIndex, listState) {
                derivedStateOf {
                    currentIndex >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == currentIndex }
                }
            }
            val accentColor = DesignTokens.Red
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    userScrollEnabled = drag.draggingKey == null,
                    modifier = Modifier.fillMaxSize().testTag("queue-list")
                        .pointerInput(drag) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    if (drag.start(it.y, ownerState.value)) haptic()
                                },
                                onDragEnd = { drag.finish(source.value, ownerState.value, false, move.value) },
                                onDragCancel = { drag.finish(source.value, ownerState.value, true, move.value) },
                            ) { change, amount ->
                                if (drag.draggingKey != null) {
                                    change.consume()
                                    drag.dragBy(amount.y)
                                }
                            }
                        },
                ) {
                    itemsIndexed(drag.items, key = { _, item -> item.entryId }) { index, item ->
                        val raised = drag.isRaised(item.entryId)
                        val dragging = drag.draggingKey == item.entryId
                        val startsSection = hasSections && (index == 0 || drag.items[index - 1].origin != item.origin)
                        Column(
                            modifier = Modifier
                                .animateItem(
                                    fadeInSpec = null,
                                    fadeOutSpec = null,
                                    placementSpec = if (raised) null else spring(stiffness = 650f, dampingRatio = 1f),
                                )
                                .zIndex(if (raised) 1f else 0f)
                                .graphicsLayer { translationY = drag.translation(item.entryId) },
                        ) {
                            if (startsSection) {
                                QueueSectionHeader(
                                    origin = item.origin,
                                    dragging = drag.draggingKey != null,
                                    actionLabel = if (
                                        item.origin == QueueOrigin.RECOMMENDATION &&
                                        hasClearableRecommendations &&
                                        onClearRecommendations != null
                                    ) {
                                        stringResource(R.string.queue_clear_autoplay)
                                    } else null,
                                    onAction = onClearRecommendations,
                                )
                            }
                            QueueRow(
                                item = item,
                                current = item.entryId == currentId,
                                isPlaying = isPlaying,
                                dragging = dragging,
                                accent = accentColor,
                                modifier = Modifier.testTag("queue-row-${item.entryId}"),
                                onItem = { if (drag.canTap()) { if (item.entryId == currentId) onClose() else onItem(item.entryId) } },
                                onRemove = { if (drag.canTap()) onRemove(item.entryId) },
                                onDownload = { if (drag.canTap()) onDownloadItem(item) },
                            )
                        }
                    }
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = showJumpToCurrent,
                    enter = fadeIn() + slideInVertically { it / 2 },
                    exit = fadeOut() + slideOutVertically { it / 2 },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        shadowElevation = 6.dp,
                        color = DesignTokens.Ink,
                        contentColor = DesignTokens.Background,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(role = Role.Button) {
                                scope.launch { listState.animateScrollToItem(currentIndex) }
                            }
                            .testTag("queue-jump-now-playing"),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LiveEqualizerBars(playing = isPlaying, color = accentColor)
                            AppText(
                                text = stringResource(R.string.queue_now_playing),
                                size = 13,
                                line = 18,
                                weight = FontWeight.SemiBold,
                                color = DesignTokens.Background,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueActionPill(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    highlighted: Boolean = false,
    icon: @Composable (Color) -> Unit,
) {
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction()
    val motionScale = LocalMotionScale.current
    val bg by animateColorAsState(
        targetValue = if (highlighted) DesignTokens.Ink else DesignTokens.Surface,
        animationSpec = tween(motionDuration(160, motionScale)),
        label = "queue-pill-bg",
    )
    val fg by animateColorAsState(
        targetValue = (if (highlighted) DesignTokens.Background else DesignTokens.Ink).copy(alpha = if (enabled) 1f else 0.4f),
        animationSpec = tween(motionDuration(160, motionScale)),
        label = "queue-pill-fg",
    )
    Row(
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(bg)
            .appStateLayer(interactions, 18.dp)
            .hoverable(interactions, enabled = enabled)
            .clickable(
                interactionSource = interactions,
                indication = null,
                enabled = enabled,
                role = Role.Button,
            ) {
                haptic()
                onClick()
            }
            .semantics { contentDescription = label }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        icon(fg)
        AppText(
            text = label,
            size = 12,
            line = 16,
            weight = FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
    }
}

@Composable
private fun QueueSectionHeader(
    origin: QueueOrigin,
    dragging: Boolean,
    actionLabel: String?,
    onAction: (() -> Unit)?,
) {
    val labelRes = when (origin) {
        QueueOrigin.MANUAL -> R.string.queue_section_manual
        QueueOrigin.SOURCE -> R.string.queue_section_source
        QueueOrigin.RECOMMENDATION -> R.string.queue_section_autoplay
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (dragging) 0f else 1f }
            .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppText(
            text = stringResource(labelRes),
            size = 13,
            line = 18,
            weight = FontWeight.SemiBold,
            color = DesignTokens.Secondary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        if (actionLabel != null && onAction != null) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DesignTokens.Surface)
                    .clickable(enabled = !dragging, role = Role.Button, onClick = onAction)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                AppText(
                    text = actionLabel,
                    size = 12,
                    line = 16,
                    weight = FontWeight.Medium,
                    color = DesignTokens.Ink,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun QueueRow(
    item: QueueItem,
    current: Boolean,
    isPlaying: Boolean,
    dragging: Boolean,
    accent: Color,
    modifier: Modifier,
    onItem: () -> Unit,
    onRemove: () -> Unit,
    onDownload: () -> Unit,
) {
    val interactions = rememberAppInteractions()
    val motionScale = LocalMotionScale.current
    val dragScale by animateFloatAsState(
        targetValue = if (dragging && motionScale > 0f) 1.015f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 480f),
        label = "queue-drag-scale",
    )
    val dragElevation by animateDpAsState(
        targetValue = if (dragging) 6.dp else 0.dp,
        animationSpec = tween(motionDuration(140, motionScale)),
        label = "queue-drag-elevation",
    )
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val thumbnailWidth = (maxWidth * .25f).coerceIn(88.dp, 116.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = dragScale
                    scaleY = dragScale
                }
                .shadow(dragElevation, RoundedCornerShape(0.dp), clip = false)
                .background(when {
                    dragging -> DesignTokens.Ghost
                    current -> DesignTokens.Surface
                    else -> Color.Transparent
                })
                .appStateLayer(interactions, 0.dp)
                .hoverable(interactions)
                .clickable(interactionSource = interactions, indication = null, role = Role.Button, onClick = onItem),
        ) {
            if (current) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .width(3.dp)
                        .height(36.dp)
                        .background(accent),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val isSquareArt = item.music != null && item.music.kind != MusicKind.VIDEO
            QueueThumbnail(
                url = item.thumbnailUrl,
                width = thumbnailWidth,
                isSquareArt = isSquareArt,
                isMusic = item.music != null,
                current = current,
                isPlaying = isPlaying,
                accent = accent,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (current) {
                    AppText(
                        text = stringResource(R.string.queue_now_playing),
                        size = 11,
                        line = 15,
                        weight = FontWeight.SemiBold,
                        color = accent,
                        maxLines = 1,
                    )
                }
                AppText(
                    text = item.title.ifBlank { item.entryId },
                    size = 14,
                    line = 19,
                    weight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                    color = DesignTokens.Ink,
                    maxLines = 2,
                )
                item.author?.takeIf { it.isNotBlank() }?.let {
                    AppText(
                        text = it,
                        size = 12,
                        line = 16,
                        color = DesignTokens.Secondary,
                        maxLines = 1,
                    )
                }
            }
            AppIconButton(
                icon = AppIcon.Download,
                description = stringResource(R.string.download),
                diameter = 38.dp,
                color = DesignTokens.Secondary,
                onClick = onDownload,
            )
                AppIconButton(
                    icon = AppIcon.Close,
                    description = stringResource(R.string.queue_remove),
                    diameter = 38.dp,
                    color = DesignTokens.Secondary,
                    onClick = onRemove,
                )
            }
        }
    }
}

/** Uniform 16:9 frame for video and music so titles stay aligned; square art centers on a blurred backdrop. */
@Composable
private fun QueueThumbnail(
    url: String?,
    width: Dp,
    isSquareArt: Boolean,
    isMusic: Boolean,
    current: Boolean,
    isPlaying: Boolean,
    accent: Color,
) {
    val height = width * 9f / 16f
    Box(
        modifier = Modifier
            .size(width = width, height = height)
            .clip(RoundedCornerShape(8.dp))
            .background(DesignTokens.Surface),
        contentAlignment = Alignment.Center,
    ) {
        if (isSquareArt) {
            YoutubeThumb(
                url = url,
                contentScale = ContentScale.Crop,
                placeholderColor = DesignTokens.Surface,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(12.dp)
                    .graphicsLayer { alpha = 0.55f },
            )
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
            YoutubeThumb(
                url = url,
                contentScale = ContentScale.Crop,
                placeholderColor = Color.Transparent,
                modifier = Modifier
                    .fillMaxHeight()
                    .aspectRatio(1f),
            ) {
                AppIcon(
                    AppIcon.Music,
                    modifier = Modifier.size(18.dp),
                    color = DesignTokens.Secondary.copy(alpha = 0.7f),
                )
            }
        } else {
            YoutubeThumb(
                url = url,
                contentScale = ContentScale.Crop,
                placeholderColor = DesignTokens.Surface,
                modifier = Modifier.fillMaxSize(),
            ) {
                AppIcon(
                    if (isMusic) AppIcon.Music else AppIcon.Play,
                    modifier = Modifier.size(18.dp),
                    color = DesignTokens.Secondary.copy(alpha = 0.6f),
                )
            }
        }
        if (current) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                LiveEqualizerBars(playing = isPlaying, color = Color.White)
            }
        } else if (isMusic) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.68f))
                    .padding(2.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(AppIcon.Music, Modifier.size(11.dp), color = Color.White)
            }
        }
    }
}

private const val AUTO_SCROLL_EDGE_DP = 56

/** Max auto-scroll speed at the very edge; ramps linearly to 0 at the band. */
private const val AUTO_SCROLL_SPEED_DP = 900

@Composable
private fun LiveEqualizerBars(
    playing: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val active = playing && LocalMotionScale.current > 0f
    val transition = rememberInfiniteTransition(label = "queue-equalizer")
    val heights = if (active) {
        val durations = listOf(420, 560, 480)
        val lows = listOf(0.28f, 0.35f, 0.25f)
        val highs = listOf(0.95f, 0.78f, 1.0f)
        durations.indices.map { idx ->
            transition.animateFloat(
                initialValue = lows[idx],
                targetValue = highs[idx],
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = durations[idx], easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "eq-$idx",
            ).value
        }
    } else {
        listOf(0.35f, 0.58f, 0.35f)
    }
    Row(
        modifier = modifier.height(12.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        heights.forEach { fraction ->
            Box(
                Modifier
                    .width(2.5.dp)
                    .height(12.dp * fraction)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(color),
            )
        }
    }
}
