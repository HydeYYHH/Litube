package com.hhst.youtubelite.player.surface

import androidx.compose.ui.geometry.Rect
import com.hhst.youtubelite.ui.design.AppMotion
import kotlin.math.abs
import kotlin.math.roundToInt

object MiniPlayerLayout {

    const val NO_WIDTH_OVERRIDE_DP = -1
    const val CORNER_DP = 16
    const val STROKE_COLOR = 0x12FFFFFF
    const val SCRIM_COLOR = 0x66000000
    private const val COMPACT_BREAKPOINT_DP = 600
    private const val COMPACT_MIN_WIDTH_DP = 190
    private const val COMPACT_MAX_WIDTH_DP = 320
    private const val LARGE_MIN_WIDTH_DP = 240
    private const val LARGE_MAX_WIDTH_DP = 420
    private const val MIN_OUTER_MARGIN_DP = 12
    private const val MAX_OUTER_MARGIN_DP = 24
    private const val CONTROL_GAP_DP = 18
    const val CONTROL_SIDE_DP = 30
    const val CONTROL_PLAY_DP = 34
    const val TRANSITION_MS = AppMotion.WINDOW_MS
    const val DISMISS_MS = 240
    const val COLLAPSED_PEEK_DP = 24
    const val COLLAPSE_THRESHOLD_DP = 48
    const val DEFAULT_ASPECT_RATIO = 16f / 9f

    enum class CollapsedSide { LEFT, RIGHT }

    enum class Corner(val left: Boolean, val top: Boolean) {
        TOP_LEFT(true, true), TOP_RIGHT(false, true),
        BOTTOM_LEFT(true, false), BOTTOM_RIGHT(false, false);

        companion object {
            fun of(left: Boolean, top: Boolean): Corner = entries.first { it.left == left && it.top == top }
        }
    }

    /** Only a deliberate horizontal drag beyond the wall folds the window. */
    fun collapseSide(leftPx: Float, widthPx: Float, parentWidthPx: Int,
        dx: Float, dy: Float, thresholdPx: Float): CollapsedSide? = when {
        parentWidthPx <= 0 || abs(dx) < thresholdPx || abs(dx) <= abs(dy) * 1.3f -> null
        leftPx < -thresholdPx -> CollapsedSide.LEFT
        leftPx + widthPx > parentWidthPx + thresholdPx -> CollapsedSide.RIGHT
        else -> null
    }

    fun collapsedTranslationX(side: CollapsedSide, layoutStartPx: Float,
        widthPx: Float, parentWidthPx: Int, peekPx: Float): Float =
        (if (side == CollapsedSide.LEFT) peekPx.coerceAtMost(widthPx) - widthPx
        else parentWidthPx - peekPx.coerceAtMost(widthPx)) - layoutStartPx
    private const val POPUP_MAX_WIDTH_RATIO = 0.8f

    data class Spec(
        val widthDp: Int,
        val heightDp: Int,
        val rightMarginDp: Int,
        val bottomMarginDp: Int,
    )

    private fun minWidthDpForScreen(screenWidthDp: Int): Int =
        if (isCompactScreen(screenWidthDp)) COMPACT_MIN_WIDTH_DP else LARGE_MIN_WIDTH_DP

    fun clampWidthDp(screenWidthDp: Int, widthDp: Int): Int {
        val screenMax = (screenWidthDp - 2 * outerMarginDp(screenWidthDp)).coerceAtLeast(1)
        val maxWidth = minOf(screenMax,
            if (isCompactScreen(screenWidthDp)) COMPACT_MAX_WIDTH_DP else LARGE_MAX_WIDTH_DP)
        return widthDp.coerceIn(minOf(minWidthDpForScreen(screenWidthDp), maxWidth), maxWidth)
    }

    fun defaultWidthDp(screenWidthDp: Int): Int = clampWidthDp(screenWidthDp, minWidthDpForScreen(screenWidthDp))

    /** Scales the gap between prev/play (or play/next) so control centers stay proportional when the mini-player is resized. */
    fun computeGapByRatio(
        widthDp: Int,
        referenceWidthDp: Int,
        referenceGapDp: Int = CONTROL_GAP_DP,
        leftControlWidthDp: Int = CONTROL_SIDE_DP,
        rightControlWidthDp: Int = CONTROL_PLAY_DP,
    ): Int {
        if (referenceWidthDp <= 0) return referenceGapDp.coerceAtLeast(0)
        val referenceCenterDistanceDp =
            leftControlWidthDp / 2f + referenceGapDp + rightControlWidthDp / 2f
        val targetCenterDistanceDp = referenceCenterDistanceDp * widthDp / referenceWidthDp
        val computedGapDp = targetCenterDistanceDp -
            leftControlWidthDp / 2f -
            rightControlWidthDp / 2f
        return computedGapDp.roundToInt().coerceAtLeast(0)
    }

    fun controlGap(widthDp: Int, screenWidthDp: Int): Int =
        computeGapByRatio(widthDp, minWidthDpForScreen(screenWidthDp))

    fun popupWidthPx(contentPx: Int, screenPx: Int): Int {
        if (contentPx <= 0) return 0
        val cap = (screenPx * POPUP_MAX_WIDTH_RATIO).toInt()
        return minOf(contentPx, cap)
    }

    private fun computeBottomMarginDp(outerMarginDp: Int, bottomInsetDp: Int): Int =
        outerMarginDp + bottomInsetDp.coerceAtLeast(0)

    fun outerMarginDp(screenWidthDp: Int): Int =
        (screenWidthDp / 30f).roundToInt().coerceIn(MIN_OUTER_MARGIN_DP, MAX_OUTER_MARGIN_DP)

    fun computeSpec(
        screenWidthDp: Int,
        bottomInsetDp: Int,
        widthOverrideDp: Int,
        aspectRatio: Float = DEFAULT_ASPECT_RATIO,
        availableHeightDp: Int = Int.MAX_VALUE,
    ): Spec {
        val requestedWidth = if (widthOverrideDp == NO_WIDTH_OVERRIDE_DP) {
            defaultWidthDp(screenWidthDp)
        } else {
            clampWidthDp(screenWidthDp, widthOverrideDp)
        }
        val ratio = aspectRatio.takeIf { it.isFinite() && it > 0f } ?: DEFAULT_ASPECT_RATIO
        val heightLimit = availableHeightDp.coerceAtLeast(1)
        val widthDp = minOf(requestedWidth, (heightLimit * ratio).toInt().coerceAtLeast(1))
        val outerMarginDp = outerMarginDp(screenWidthDp)
        return Spec(
            widthDp = widthDp,
            heightDp = (widthDp / ratio).toInt().coerceIn(1, heightLimit),
            rightMarginDp = outerMarginDp,
            bottomMarginDp = computeBottomMarginDp(outerMarginDp, bottomInsetDp),
        )
    }

    fun clampTranslation(
        translationPx: Float,
        layoutStartPx: Int,
        viewSizePx: Int,
        parentSizePx: Int,
        startInsetPx: Float = 0f,
        endInsetPx: Float = startInsetPx,
    ): Float {
        // Reduce the insets together when a resized window leaves too little room.
        val available = (parentSizePx - viewSizePx).coerceAtLeast(0).toFloat()
        val totalInset = startInsetPx + endInsetPx
        val insetScale = if (totalInset > available) available / totalInset else 1f
        val minTranslation = startInsetPx * insetScale - layoutStartPx
        val maxTranslation = maxOf(minTranslation, available - endInsetPx * insetScale - layoutStartPx)
        return translationPx.coerceIn(minTranslation, maxTranslation)
    }

    fun snapX(
        translationPx: Float,
        layoutStartPx: Int,
        viewSizePx: Int,
        parentSizePx: Int,
        edgeMarginPx: Float = 0f,
    ): Float = snapAxis(translationPx, layoutStartPx, viewSizePx, parentSizePx, edgeMarginPx, edgeMarginPx)

    fun dockTranslation(
        start: Boolean,
        layoutStartPx: Int,
        viewSizePx: Int,
        parentSizePx: Int,
        startInsetPx: Float,
        endInsetPx: Float,
    ): Float = clampTranslation(if (start) Float.NEGATIVE_INFINITY else Float.POSITIVE_INFINITY,
        layoutStartPx, viewSizePx, parentSizePx, startInsetPx, endInsetPx)

    fun snapAxis(
        translationPx: Float,
        layoutStartPx: Int,
        viewSizePx: Int,
        parentSizePx: Int,
        startInsetPx: Float,
        endInsetPx: Float,
    ): Float {
        val minTranslation = dockTranslation(true, layoutStartPx, viewSizePx, parentSizePx, startInsetPx, endInsetPx)
        val maxTranslation = dockTranslation(false, layoutStartPx, viewSizePx, parentSizePx, startInsetPx, endInsetPx)
        val clamped = translationPx.coerceIn(minTranslation, maxTranslation)
        return if (abs(clamped - minTranslation) <= abs(maxTranslation - clamped)) {
            minTranslation
        } else {
            maxTranslation
        }
    }

    fun hitsCloseTarget(centerX: Float, centerY: Float, left: Float, top: Float, right: Float, bottom: Float): Boolean =
        right > left && bottom > top && centerX >= left && centerX <= right && centerY >= top && centerY <= bottom

    fun bottomCornerFor(corner: Corner): Corner =
        if (corner == Corner.TOP_LEFT || corner == Corner.BOTTOM_LEFT) Corner.BOTTOM_LEFT else Corner.BOTTOM_RIGHT

    /** While held, the picture center travels the same distance as the finger. */
    internal fun pullDownProgress(origin: Rect, dock: Rect, travel: Float): Float =
        (travel / (dock.center.y - origin.center.y).coerceAtLeast(1f)).coerceIn(0f, 1f)

    /** Interpolates pull-down geometry strictly toward bottom-left or bottom-right. */
    fun pullDownBounds(
        origin: Rect,
        bottomLeft: Rect,
        bottomRight: Rect,
        baseCorner: Corner,
        progress: Float,
        horizontalDx: Float,
        parentWidthPx: Float,
    ): Pair<Rect, Corner> {
        val baseBias = if (bottomCornerFor(baseCorner) == Corner.BOTTOM_LEFT) 0f else 1f
        val horizontalSpan = (bottomRight.left - bottomLeft.left)
            .coerceAtLeast(parentWidthPx * 0.4f)
            .coerceAtLeast(1f)
        val sideFraction = (baseBias + horizontalDx / horizontalSpan).coerceIn(0f, 1f)
        val targetCorner = if (sideFraction < 0.5f) Corner.BOTTOM_LEFT else Corner.BOTTOM_RIGHT
        val targetDock = Rect(
            left = bottomLeft.left + (bottomRight.left - bottomLeft.left) * sideFraction,
            top = bottomLeft.top + (bottomRight.top - bottomLeft.top) * sideFraction,
            right = bottomLeft.right + (bottomRight.right - bottomLeft.right) * sideFraction,
            bottom = bottomLeft.bottom + (bottomRight.bottom - bottomLeft.bottom) * sideFraction,
        )
        val clampedProgress = progress.coerceIn(0f, 1f)
        val bounds = Rect(
            left = origin.left + (targetDock.left - origin.left) * clampedProgress,
            top = origin.top + (targetDock.top - origin.top) * clampedProgress,
            right = origin.right + (targetDock.right - origin.right) * clampedProgress,
            bottom = origin.bottom + (targetDock.bottom - origin.bottom) * clampedProgress,
        )
        return bounds to targetCorner
    }

    fun dockBoundsPx(
        parentWidthPx: Float,
        parentHeightPx: Float,
        windowOffsetX: Float,
        windowOffsetY: Float,
        density: Float,
        spec: Spec,
        topInsetDp: Int,
        corner: Corner,
    ): Rect {
        val widthPx = spec.widthDp * density
        val heightPx = spec.heightDp * density
        val edgeMarginPx = spec.rightMarginDp * density
        val topMarginPx = topInsetDp * density + edgeMarginPx
        val bottomMarginPx = spec.bottomMarginDp * density
        val left = windowOffsetX + dockTranslation(
            start = corner.left,
            layoutStartPx = 0,
            viewSizePx = widthPx.roundToInt(),
            parentSizePx = parentWidthPx.roundToInt(),
            startInsetPx = edgeMarginPx,
            endInsetPx = edgeMarginPx,
        )
        val top = windowOffsetY + dockTranslation(
            start = corner.top,
            layoutStartPx = 0,
            viewSizePx = heightPx.roundToInt(),
            parentSizePx = parentHeightPx.roundToInt(),
            startInsetPx = topMarginPx,
            endInsetPx = bottomMarginPx,
        )
        return Rect(left, top, left + widthPx, top + heightPx)
    }


    private fun isCompactScreen(screenWidthDp: Int): Boolean = screenWidthDp < COMPACT_BREAKPOINT_DP
}
