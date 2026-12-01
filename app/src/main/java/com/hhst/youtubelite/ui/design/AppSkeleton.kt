package com.hhst.youtubelite.ui.design

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

object SkeletonRadius {
    const val CARD = 12
    const val THUMB = 8
    const val TITLE = 6
    const val SUBTITLE = 4
}

/** Holds shimmer animation state so skeletons read progress in the Draw Phase with 0 recompositions/frame. */
private class DrawPhaseShimmerBrush(
    val colors: List<Color>,
    val progress: State<Float>,
) : ShaderBrush() {
    override fun createShader(size: Size): Shader = LinearGradientShader(
        from = Offset(-320f, -112f),
        to = Offset(100f, 108f),
        colors = colors,
    )
}

private fun Modifier.shimmerBackground(brush: Brush): Modifier =
    if (brush is DrawPhaseShimmerBrush) {
        drawBehind {
            val startX = -320f + brush.progress.value * 1280f
            drawRect(
                brush = Brush.linearGradient(
                    colors = brush.colors,
                    start = Offset(startX, startX * 0.35f),
                    end = Offset(startX + 420f, startX * 0.35f + 220f),
                ),
            )
        }
    } else background(brush)

@Composable
fun rememberShimmerBrush(darkSurface: Boolean = false): Brush {
    val base = if (darkSurface) Color(0xFF272727) else DesignTokens.Ghost
    if (LocalMotionScale.current <= 0f) return SolidColor(base)
    val isDark = darkSurface || DesignTokens.Background.luminance() < 0.5f
    val highlight = lerp(base, Color.White, if (isDark) 0.11f else 0.50f)
    val transition = rememberInfiniteTransition(label = "skeleton-shimmer")
    val progressState = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmer-offset",
    )
    return remember(base, highlight, progressState) {
        DrawPhaseShimmerBrush(listOf(base, highlight, base), progressState)
    }
}

@Composable
fun SkeletonBox(
    modifier: Modifier,
    radiusDp: Int = SkeletonRadius.TITLE,
    brush: Brush = rememberShimmerBrush(),
) {
    val clipped = if (radiusDp > 0) modifier.clip(RoundedCornerShape(radiusDp.dp)) else modifier
    Box(clipped.shimmerBackground(brush))
}

@Composable
fun SkeletonCircle(
    size: Dp,
    brush: Brush = rememberShimmerBrush(),
    modifier: Modifier = Modifier,
) {
    Box(modifier.size(size).clip(CircleShape).shimmerBackground(brush))
}

@Composable
fun SkeletonTextLine(
    widthFraction: Float = 1f,
    height: Dp = 14.dp,
    radiusDp: Int = SkeletonRadius.SUBTITLE,
    brush: Brush = rememberShimmerBrush(),
    modifier: Modifier = Modifier,
) {
    SkeletonBox(
        modifier = modifier.fillMaxWidth(widthFraction.coerceIn(0f, 1f)).height(height),
        radiusDp = radiusDp,
        brush = brush,
    )
}

@Composable
fun SkeletonPill(
    width: Dp,
    height: Dp = 36.dp,
    brush: Brush = rememberShimmerBrush(),
    modifier: Modifier = Modifier,
) {
    Box(modifier.width(width).height(height).clip(CircleShape).shimmerBackground(brush))
}
