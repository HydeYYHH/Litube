package com.hhst.youtubelite.player.surface

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.player.sponsor.SponsorBlockManager

private val PROGRESS_BRUSH_COLORS = listOf(Color(0xFFFF0033), Color(0xFFFF004D), Color(0xFFFF2772))

/**
 * Positions arrive as [State]s read in the draw scope, so a 4 Hz playback tick redraws only the
 * bar, not the caller's tree. The 48 dp hit area stays centered while the visible track draws
 * halfway down the hit canvas; BottomBar overlaps the lower half so the track sits near the labels.
 */
@Composable
fun PlayerTimeBar(
    positionState: State<Long>,
    bufferedPositionState: State<Long>,
    durationMs: Long,
    segments: List<SponsorBlockManager.Segment>,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    /** Target-time preview while dragging: non-null shows, null clears. */
    onPreview: (Long?) -> Unit = {},
    /** Drag released (gesture overlay hides even when the seek is a no-op). */
    onCommit: () -> Unit = {},
    chapterStarts: List<Long> = emptyList(),
) {
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val timeBarDescription = stringResource(R.string.player_time_bar)
    val validChapterStarts = remember(chapterStarts, durationMs) {
        if (durationMs > 0) chapterStarts.distinct().filter { it > 0 && it < durationMs } else emptyList()
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(PlayerUi.TIME_BAR_HIT_DP.dp)
            .semantics {
                contentDescription = timeBarDescription
                progressBarRangeInfo = ProgressBarRangeInfo(
                    PlayerUi.progressFraction(positionState.value, durationMs),
                    0f..1f,
                )
                // TalkBack and switch access adjust via SetProgress; the seek lands directly — the drag preview stays a pointer-only path.
                if (durationMs > 0) setProgress { target ->
                    onSeek((target.coerceIn(0f, 1f) * durationMs).toLong())
                    true
                }
            }
            .pointerInput(durationMs) {
                if (durationMs <= 0L) return@pointerInput
                awaitEachGesture {
                    try {
                        val down = awaitFirstDown()
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        fun fractionOf(x: Float) = (x / width).coerceIn(0f, 1f)
                        dragging = true
                        dragFraction = fractionOf(down.position.x)
                        // Preview follows the finger; the seek lands once on release — seeking per move event re-buffers.
                        onPreview((dragFraction * durationMs).toLong())
                        down.consume()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.positionChanged()) {
                                dragFraction = fractionOf(change.position.x)
                                onPreview((dragFraction * durationMs).toLong())
                                change.consume()
                            }
                            if (change.changedToUpIgnoreConsumed()) {
                                onSeek((dragFraction * durationMs).toLong())
                                break
                            }
                        }
                    } finally {
                        dragging = false
                        onPreview(null)
                        onCommit()
                    }
                }
            },
    ) {
        val positionMs = positionState.value
        val played = if (dragging) dragFraction else PlayerUi.progressFraction(positionMs, durationMs)
        val buffered = PlayerUi.bufferedFraction(bufferedPositionState.value, durationMs)

        val thickness = (if (dragging) 4.5.dp else PlayerUi.TIME_BAR_THICKNESS_DP.dp).toPx()
        val centerY = size.height / 2f
        val y = centerY - thickness / 2f
        val barSize = Size(size.width, thickness)
        val radius = CornerRadius(thickness / 2f, thickness / 2f)

        drawRoundRect(Color.White.copy(alpha = 0.25f), topLeft = Offset(0f, y), size = barSize, cornerRadius = radius)
        drawRoundRect(
            Color.White.copy(alpha = 0.45f),
            topLeft = Offset(0f, y),
            size = Size(size.width * buffered, thickness),
            cornerRadius = radius,
        )
        val playedWidth = (size.width * played).coerceIn(0f, size.width)
        if (playedWidth > 0f) {
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = PROGRESS_BRUSH_COLORS,
                    startX = 0f,
                    endX = playedWidth.coerceAtLeast(1f),
                ),
                topLeft = Offset(0f, y),
                size = Size(playedWidth, thickness),
                cornerRadius = radius,
            )
        }
        // Markers last so they stay visible over played and unplayed regions.
        segments.forEach { segment ->
            val range = PlayerUi.segmentRange(segment.startMs, segment.endMs, durationMs,
                point = segment.category == "poi_highlight") ?: return@forEach
            val point = range.first == range.second
            val width = (if (point) 4.dp.toPx() else
                (size.width * (range.second - range.first)).coerceAtLeast(2f)).coerceAtMost(size.width)
            val startX = (size.width * range.first - if (point) width / 2f else 0f)
                .coerceIn(0f, (size.width - width).coerceAtLeast(0f))
            drawRect(
                PlayerUi.segmentColor(segment.category),
                topLeft = Offset(startX, y),
                size = Size(width, thickness),
            )
        }
        validChapterStarts.forEach { start ->
            val x = size.width * (start.toFloat() / durationMs)
            drawRect(Color.Black, Offset(x - 1.dp.toPx(), y), Size(2.dp.toPx(), thickness))
        }
        val thumbRadius = (if (dragging) 8.dp else 6.dp).toPx()
        val thumbX = playedWidth.coerceIn(thumbRadius, (size.width - thumbRadius).coerceAtLeast(thumbRadius))
        val thumbCenter = Offset(thumbX, centerY)
        if (dragging) {
            drawCircle(
                color = Color(0x40FF0033),
                radius = 11.dp.toPx(),
                center = thumbCenter,
            )
        }
        drawCircle(
            color = Color(0xFFFF0033),
            radius = thumbRadius,
            center = thumbCenter,
        )
    }
}
