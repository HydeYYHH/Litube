package com.hhst.youtubelite.ui.design

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Spatial changes share one curve; short control feedback never waits for a page transition. */
object AppMotion {
    const val WINDOW_MS = 240
    const val CONTENT_MS = 140
    const val EXPAND_MS = 160
    const val COLLAPSE_MS = 100
    const val CHROME_IN_MS = 100
    const val CHROME_OUT_MS = 80
    val Spatial: Easing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
    fun chromeEnter(scale: Float) = slideInVertically(
        tween(motionDuration(CHROME_IN_MS, scale), easing = Spatial)) { it / 16 } +
        scaleIn(tween(motionDuration(CHROME_IN_MS, scale), easing = Spatial), initialScale = .98f)

    fun chromeExit(scale: Float) = slideOutVertically(
        tween(motionDuration(CHROME_OUT_MS, scale), easing = FastOutLinearInEasing)) { it / 16 } +
        scaleOut(tween(motionDuration(CHROME_OUT_MS, scale), easing = FastOutLinearInEasing), targetScale = .98f)
    // Retain velocity when scroll direction changes, with no spring overshoot.
    fun scrollResponse(scale: Float): FiniteAnimationSpec<Float> = if (scale <= 0f) tween(0)
        else spring(dampingRatio = 1f, stiffness = 700f, visibilityThreshold = 0.01f)
}

/** Reveals opaque content without changing its layout or delaying surface handoff. */
internal fun Modifier.spatialReveal(progress: () -> Float): Modifier = drawWithContent {
    val reveal = progress().coerceIn(0f, 1f)
    if (reveal >= 0.999f) {
        drawContent()
        return@drawWithContent
    }
    clipRect(bottom = size.height * reveal) {
        translate(top = 12.dp.toPx() * (1f - reveal)) { this@drawWithContent.drawContent() }
    }
}

/** Entry, gesture and settling share one animation owner. */
internal class DismissMotion(
    private val scope: CoroutineScope,
    private val scale: () -> Float,
    private val enterMs: Int,
    private val exitMs: Int,
    private val enterEasing: Easing,
    initiallyVisible: Boolean = false,
    private val onDismiss: () -> Unit,
) {
    private val progress = Animatable(if (initiallyVisible || scale() <= 0f) 1f else 0f)
    private var animation: Job? = null
    private var seeking = false
    private var backStart = 1f
    var closing by mutableStateOf(false)
        private set
    val value: Float get() = progress.value

    fun enter() {
        if (closing || seeking) return
        animation?.cancel()
        animation = scope.launch {
            progress.animateTo(1f, tween(motionDuration((enterMs * (1f - value)).roundToInt(), scale()), easing = enterEasing))
        }
    }

    fun close(fromGesture: Boolean = false) {
        if (closing) return
        closing = true
        animation?.cancel()
        animation = scope.launch {
            progress.animateTo(0f, tween(motionDuration((exitMs * value).roundToInt(), scale()),
                easing = if (fromGesture) LinearEasing else FastOutLinearInEasing))
            onDismiss()
        }
    }

    suspend fun prepareBack() {
        if (closing) return
        seeking = true
        animation?.cancelAndJoin()
        backStart = value
    }

    suspend fun updateBack(fraction: Float) {
        if (seeking && !closing && scale() > 0f) progress.snapTo(backStart * (1f - fraction.coerceIn(0f, 1f)))
    }

    fun completeBack(onCommit: () -> Unit) {
        seeking = false
        if (!closing) {
            onCommit()
            close(fromGesture = true)
        }
    }

    fun cancelBack() {
        seeking = false
        if (!closing) enter()
    }
}

@Composable
internal fun DismissBackHandler(
    motion: DismissMotion,
    enabled: Boolean = true,
    dismissEnabled: Boolean = true,
    onStart: () -> Unit = {},
    onCommit: () -> Unit = {},
) {
    PredictiveBackHandler(enabled = enabled) { events ->
        try {
            if (dismissEnabled) {
                onStart()
                motion.prepareBack()
            }
            events.collect { event -> if (dismissEnabled) motion.updateBack(event.progress) }
            if (dismissEnabled) motion.completeBack(onCommit)
        } catch (cancelled: CancellationException) {
            if (dismissEnabled) motion.cancelBack()
            throw cancelled
        }
    }
}

@Composable
internal fun rememberDismissMotion(
    enterMs: Int,
    exitMs: Int,
    enterEasing: Easing = AppMotion.Spatial,
    onDismiss: () -> Unit,
    initiallyVisible: Boolean = false,
): DismissMotion {
    val scope = rememberCoroutineScope()
    val scale = rememberUpdatedState(LocalMotionScale.current)
    val dismiss = rememberUpdatedState(onDismiss)
    val motion = remember(scope, enterMs, exitMs, enterEasing, initiallyVisible) {
        DismissMotion(scope, { scale.value }, enterMs, exitMs, enterEasing, initiallyVisible) { dismiss.value() }
    }
    LaunchedEffect(motion) { motion.enter() }
    return motion
}

/** A panel owns its exit, including Back during entry. The host removes it only after it lands. */
@Composable
fun PanelTransition(
    fromBottom: Boolean,
    onDismiss: () -> Unit,
    backEnabled: Boolean = true,
    scrim: @Composable (Modifier, () -> Unit) -> Unit = { _, _ -> },
    content: @Composable (Modifier, () -> Unit) -> Unit,
) {
    val motion = rememberDismissMotion(180, 120, onDismiss = onDismiss)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val close = { motion.close() }
    DismissBackHandler(motion, enabled = backEnabled || motion.closing)
    scrim(Modifier.graphicsLayer { alpha = motion.value }, close)
    content(Modifier.graphicsLayer {
        if (fromBottom) translationY = (1f - motion.value) * size.height
        else translationX = (1f - motion.value) * size.width * if (rtl) -1f else 1f
    }, close)
}
