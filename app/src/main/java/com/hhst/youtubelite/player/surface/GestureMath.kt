package com.hhst.youtubelite.player.surface

import kotlin.math.abs
import kotlin.math.roundToInt

object GestureMath {

    enum class DoubleTapZone { LEFT, CENTER, RIGHT }
    enum class DragMode { NONE, SEEK, BRIGHTNESS, VOLUME }

    /** Logical gesture zones for extension-pref gating. */
    enum class GestureZone { TAP, DOUBLE_TAP, LONG_PRESS, SEEK, BRIGHTNESS, VOLUME, FULLSCREEN_SWIPE }

    private const val SEEK_FULL_RANGE_MS = 120_000L
    const val DOUBLE_TAP_SEEK_MS = 10_000L

    /** Samples only the trailing [windowMs], so a slow hold before release is not a fling. */
    class VelocityTracker(private val windowMs: Long = 100L) {
        private val times = LongArray(16)
        private val offsets = FloatArray(16)
        private var count = 0

        fun reset() {
            count = 0
        }

        fun add(timeMs: Long, y: Float) {
            if (count == times.size) {
                val drop = count / 2
                System.arraycopy(times, drop, times, 0, count - drop)
                System.arraycopy(offsets, drop, offsets, 0, count - drop)
                count -= drop
            }
            times[count] = timeMs
            offsets[count] = y
            count++
        }

        fun velocityY(): Float {
            if (count < 2) return 0f
            val lastTime = times[count - 1]
            var first = count - 1
            while (first > 0 && lastTime - times[first - 1] <= windowMs) first--
            val dt = lastTime - times[first]
            if (dt <= 0L) return 0f
            return (offsets[count - 1] - offsets[first]) * 1000f / dt
        }
    }

    /** Suppresses the tap after zoom/long-press release: sibling pointerInput handlers see up first, so a hold cannot cancel via consumption; must exceed the double-tap wait window. */
    const val TAP_SUPPRESS_MS = 400L

    private const val BRIGHTNESS_ZONE_END = 0.35f
    private const val VOLUME_ZONE_START = 0.65f

    private const val BRIGHTNESS_FACTOR = 1.5f
    private const val VOLUME_FACTOR = 1.2f

    fun doubleTapZone(x: Float, width: Float): DoubleTapZone = when {
        width <= 0f -> DoubleTapZone.CENTER
        x < width / 3f -> DoubleTapZone.LEFT
        x > width * 2f / 3f -> DoubleTapZone.RIGHT
        else -> DoubleTapZone.CENTER
    }

    fun seekOffsetMs(dx: Float, width: Float): Long {
        if (width <= 0f) return 0L
        return (dx / width * SEEK_FULL_RANGE_MS).toLong()
    }

    fun brightnessDelta(dy: Float, height: Float): Float {
        if (height <= 0f) return 0f
        return -dy / height * BRIGHTNESS_FACTOR
    }

    fun volumeDelta(dy: Float, height: Float): Float {
        if (height <= 0f) return 0f
        return -dy / height * VOLUME_FACTOR
    }

    fun resolveDragMode(
        dx: Float,
        dy: Float,
        startX: Float,
        width: Float,
        verticalFeed: Boolean = false,
        fullscreenEntry: Boolean = false,
    ): DragMode {
        if (abs(dx) > abs(dy)) return DragMode.SEEK
        // Vertical feeds reserve every vertical drag for page switching; brightness/volume must not eat it.
        if (verticalFeed) return DragMode.NONE
        if (fullscreenEntry && dy < 0f && startX >= width * .2f && startX <= width * .8f) return DragMode.NONE
        return when {
            startX < width * BRIGHTNESS_ZONE_END -> DragMode.BRIGHTNESS
            startX > width * VOLUME_ZONE_START -> DragMode.VOLUME
            else -> DragMode.NONE
        }
    }

    /** Session-level accumulation avoids re-reading a quantized system value. */
    fun accumulateLevel(current: Float, delta: Float, min: Float, max: Float): Float =
        (current + delta).coerceIn(min, max)

    fun levelPercent(level: Float, max: Float): Int {
        if (max <= 0f) return 0
        return ((level / max) * 100f).roundToInt().coerceIn(0, 100)
    }

}
