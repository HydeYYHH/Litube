package com.hhst.youtubelite.player.surface

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import com.hhst.youtubelite.ui.design.GestureResistance
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

interface GestureCallbacks {
    fun onTap() {}
    fun onDoubleTapSeek(offsetMs: Long) {}
    fun onDoubleTapCenter() {}
    fun onLongPressStart() {}
    fun onLongPressEnd() {}
    fun onSeekPreview(offsetMs: Long) {}
    fun onSeekCommit(offsetMs: Long) {}
    fun onBrightness(delta: Float) {}
    fun onVolume(delta: Float) {}
    fun onFullscreenSwipe(up: Boolean) {}
    fun onFullscreenSwipeProgress(distancePx: Float) {}
    fun onWindowSwipeProgress(dx: Float, dy: Float) { onFullscreenSwipeProgress(dy) }
    fun onFullscreenSwipeCancel() {}
    /** True when a host consumed the release (interpolating window decides commit/cancel); false falls back to the fixed-fraction toggle. */
    fun onFullscreenSwipeRelease(distancePx: Float, velocityPxPerSec: Float): Boolean = false
    fun onGestureEnd() {}
    fun onZoomScale(factor: Float) {}
    fun onZoomPan(dx: Float, dy: Float) {}
}

private const val LONG_PRESS_MS = 400L

private class TapGuard {
    var suppressUntil = 0L
}

fun Modifier.playerGestures(
    callbacks: GestureCallbacks,
    zoneEnabled: (GestureMath.GestureZone) -> Boolean = { true },
    enabled: Boolean = true,
    zoomEnabled: Boolean = false,
    /** Extra key so captured lambdas (e.g. casting) restart both handlers together. */
    restartKey: Any? = null,
    /** Shorts (vertical feed): vertical drag switches video, not brightness/volume. */
    verticalFeed: Boolean = false,
    fullscreenEntry: Boolean = false,
): Modifier = composed {
    val tapGuard = remember { TapGuard() }
    val coordinates = remember { GestureCoordinates() }
    val density = LocalDensity.current.density
    val doubleTapEnabled = zoneEnabled(GestureMath.GestureZone.DOUBLE_TAP)
    this
        .onGloballyPositioned { coordinates.layout = it }
        .pointerInput(enabled, callbacks, zoomEnabled, restartKey, verticalFeed, fullscreenEntry, doubleTapEnabled) {
            if (!enabled) return@pointerInput
            detectTapGestures(
                onTap = {
                    if (SystemClock.uptimeMillis() < tapGuard.suppressUntil) return@detectTapGestures
                    if (zoneEnabled(GestureMath.GestureZone.TAP)) callbacks.onTap()
                },
                onDoubleTap = if (doubleTapEnabled) { offset ->
                    if (SystemClock.uptimeMillis() < tapGuard.suppressUntil) return@detectTapGestures
                    if (!zoneEnabled(GestureMath.GestureZone.DOUBLE_TAP)) return@detectTapGestures
                    when (GestureMath.doubleTapZone(offset.x, size.width.toFloat())) {
                        GestureMath.DoubleTapZone.LEFT ->
                            callbacks.onDoubleTapSeek(-GestureMath.DOUBLE_TAP_SEEK_MS)
                        GestureMath.DoubleTapZone.RIGHT ->
                            callbacks.onDoubleTapSeek(GestureMath.DOUBLE_TAP_SEEK_MS)
                        GestureMath.DoubleTapZone.CENTER -> callbacks.onDoubleTapCenter()
                    }
                } else null,
            )
        }
        .pointerInput(enabled, callbacks, zoomEnabled, restartKey, verticalFeed, fullscreenEntry) {
            if (!enabled) return@pointerInput
            awaitEachGesture { trackDrag(callbacks, zoneEnabled, tapGuard, zoomEnabled, verticalFeed, fullscreenEntry, density, coordinates::toWindow) }
        }
}

private class GestureCoordinates {
    var layout: LayoutCoordinates? = null

    fun toWindow(position: Offset): Offset =
        layout?.takeIf { it.isAttached }?.localToWindow(position) ?: position
}

private suspend fun AwaitPointerEventScope.trackDrag(
    callbacks: GestureCallbacks,
    zoneEnabled: (GestureMath.GestureZone) -> Boolean,
    tapGuard: TapGuard,
    zoomEnabled: Boolean,
    verticalFeed: Boolean,
    fullscreenEntry: Boolean,
    density: Float,
    toWindow: (Offset) -> Offset,
) {
    val down = awaitFirstDown(requireUnconsumed = false)
    val childPressed = down.isConsumed
    val start = down.position
    val startInWindow = toWindow(start)
    var lastYInWindow = startInWindow.y
    val startTime = SystemClock.uptimeMillis()
    val width = size.width.toFloat()
    val height = size.height.toFloat()

    var longPressActive = false
    var longPressResolved = childPressed
    var dragMode = GestureMath.DragMode.NONE
    /** Zone the slop-crossing drag actually started in, before pref gating. */
    var rawMode = GestureMath.DragMode.NONE
    /** True once slop was crossed, even if the zone resolved to NONE. */
    var dragResolved = false
    var totalDx = 0f
    var totalDy = 0f
    var zooming = false
    var lastSpan = 0f
    var lastCx = 0f
    var lastCy = 0f
    var released = false
    val velocity = GestureMath.VelocityTracker()
    velocity.add(startTime, startInWindow.y)

    try {
    while (true) {
        // While undecided, race the next event against the long-press timeout. A non-positive timeout must not be passed to withTimeoutOrNull — it returns immediately without suspending and spins the main thread.
        val event = if (!longPressResolved && !dragResolved && !zooming) {
            val remaining = LONG_PRESS_MS - (SystemClock.uptimeMillis() - startTime)
            if (remaining <= 0L) {
                longPressResolved = true
                if (zoneEnabled(GestureMath.GestureZone.LONG_PRESS)) {
                    longPressActive = true
                    callbacks.onLongPressStart()
                }
                awaitPointerEvent()
            } else {
                withTimeoutOrNull(remaining) { awaitPointerEvent() }
            }
        } else {
            awaitPointerEvent()
        }

        if (event == null) {
            longPressResolved = true
            if (zoneEnabled(GestureMath.GestureZone.LONG_PRESS)) {
                longPressActive = true
                callbacks.onLongPressStart()
            }
            continue
        }

        val pressed = event.changes.filter { it.pressed }
        if (pressed.size >= 2) {
            callbacks.onFullscreenSwipeCancel()
            if (!zoomEnabled) return
        }
        if (pressed.size >= 2) {
            if (longPressActive) {
                longPressActive = false
                callbacks.onLongPressEnd()
            }
            dragMode = GestureMath.DragMode.NONE
            rawMode = GestureMath.DragMode.NONE
            val a = pressed[0].position
            val b = pressed[1].position
            val span = hypot(a.x - b.x, a.y - b.y)
            val cx = (a.x + b.x) / 2f
            val cy = (a.y + b.y) / 2f
            if (!zooming) {
                zooming = true
                lastSpan = span
                lastCx = cx
                lastCy = cy
            } else {
                if (lastSpan > 0f && span > 0f) callbacks.onZoomScale(span / lastSpan)
                callbacks.onZoomPan(cx - lastCx, cy - lastCy)
                lastSpan = span
                lastCx = cx
                lastCy = cy
            }
            pressed.forEach { it.consume() }
            continue
        }

        val change = event.changes.firstOrNull { it.id == down.id } ?: break
        if (change.changedToUpIgnoreConsumed()) {
            released = true
            // Include the release timestamp: a fast move followed by a hold must settle by distance rather than reuse its old fling speed.
            velocity.add(change.uptimeMillis, toWindow(change.position).y)
            break
        }
        if (!change.positionChanged()) continue
        if (zooming) continue

        val inWindow = toWindow(change.position)
        totalDx = inWindow.x - startInWindow.x
        totalDy = inWindow.y - startInWindow.y
        val stepDy = inWindow.y - lastYInWindow
        lastYInWindow = inWindow.y
        velocity.add(change.uptimeMillis, inWindow.y)
        val slop = viewConfiguration.touchSlop

        if (longPressActive && max(abs(totalDx), abs(totalDy)) > slop) {
            longPressActive = false
            callbacks.onLongPressEnd()
        }

        if (!dragResolved && dragMode == GestureMath.DragMode.NONE) {
            if (max(abs(totalDx), abs(totalDy)) > slop) {
                if (change.isConsumed) return // a child owns this drag
                dragResolved = true
                rawMode = GestureMath.resolveDragMode(totalDx, totalDy, start.x, width, verticalFeed,
                    fullscreenEntry && zoneEnabled(GestureMath.GestureZone.FULLSCREEN_SWIPE))
                dragMode = when (rawMode) {
                    GestureMath.DragMode.SEEK ->
                        if (zoneEnabled(GestureMath.GestureZone.SEEK)) rawMode else GestureMath.DragMode.NONE
                    GestureMath.DragMode.BRIGHTNESS ->
                        if (zoneEnabled(GestureMath.GestureZone.BRIGHTNESS)) rawMode else GestureMath.DragMode.NONE
                    GestureMath.DragMode.VOLUME ->
                        if (zoneEnabled(GestureMath.GestureZone.VOLUME)) rawMode else GestureMath.DragMode.NONE
                    GestureMath.DragMode.NONE -> GestureMath.DragMode.NONE
                }
                val handlesWindowSwipe = !verticalFeed && rawMode == GestureMath.DragMode.NONE &&
                    zoneEnabled(GestureMath.GestureZone.FULLSCREEN_SWIPE)
                if (dragMode == GestureMath.DragMode.NONE && !handlesWindowSwipe && !verticalFeed) return
                if (dragMode != GestureMath.DragMode.NONE) change.consume()
                if (handlesWindowSwipe) callbacks.onWindowSwipeProgress(totalDx, totalDy)
            }
            continue
        }

        val handlesWindowSwipe = !verticalFeed && rawMode == GestureMath.DragMode.NONE &&
            zoneEnabled(GestureMath.GestureZone.FULLSCREEN_SWIPE)
        when (dragMode) {
            GestureMath.DragMode.SEEK ->
                callbacks.onSeekPreview(GestureMath.seekOffsetMs(totalDx, width))
            GestureMath.DragMode.BRIGHTNESS ->
                callbacks.onBrightness(GestureMath.brightnessDelta(stepDy, height))
            GestureMath.DragMode.VOLUME ->
                callbacks.onVolume(GestureMath.volumeDelta(stepDy, height))
            GestureMath.DragMode.NONE -> if (handlesWindowSwipe) callbacks.onWindowSwipeProgress(totalDx, totalDy)
        }
        if (dragMode != GestureMath.DragMode.NONE || handlesWindowSwipe || verticalFeed) change.consume()
    }

    if (!released) return
    when {
        zooming -> tapGuard.suppressUntil = SystemClock.uptimeMillis() + GestureMath.TAP_SUPPRESS_MS
        longPressActive -> {
            tapGuard.suppressUntil = SystemClock.uptimeMillis() + GestureMath.TAP_SUPPRESS_MS
            callbacks.onLongPressEnd()
            longPressActive = false
        }
        dragMode == GestureMath.DragMode.SEEK ->
            callbacks.onSeekCommit(GestureMath.seekOffsetMs(totalDx, width))
        // Fullscreen swipe (or Shorts feed switch) for center-zone / feed vertical drags. A disabled brightness/volume zone must not re-route into fullscreen; a feed still switches video.
        dragMode == GestureMath.DragMode.NONE && rawMode == GestureMath.DragMode.NONE &&
            (verticalFeed || zoneEnabled(GestureMath.GestureZone.FULLSCREEN_SWIPE)) &&
            (abs(totalDy) > abs(totalDx) || (!verticalFeed && totalDy > viewConfiguration.touchSlop * 2f)) -> {
            if (verticalFeed) {
                if (abs(totalDy) >= GestureResistance.fullscreenThreshold(height, density)) {
                    callbacks.onFullscreenSwipe(up = totalDy < 0)
                }
            } else if (!callbacks.onFullscreenSwipeRelease(totalDy, velocity.velocityY())) {
                val commit = if (fullscreenEntry && totalDy < 0f)
                    FullscreenSwipeMotion.commitsEntry(-totalDy, -velocity.velocityY(), height, density)
                    else abs(totalDy) >= GestureResistance.fullscreenThreshold(height, density)
                if (commit) {
                    callbacks.onFullscreenSwipe(up = totalDy < 0)
                }
            }
        }
    }
    } finally {
        if (longPressActive) callbacks.onLongPressEnd()
        callbacks.onGestureEnd()
    }
}
