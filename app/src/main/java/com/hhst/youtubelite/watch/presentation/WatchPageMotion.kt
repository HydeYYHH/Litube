package com.hhst.youtubelite.watch.presentation

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import com.hhst.youtubelite.ui.design.spatialReveal

/** Entry and an interrupted exit share one clock; reversing never reveals more content. */
internal fun watchPageProgress(entry: Float, collapse: Float): Float =
    entry.coerceIn(0f, 1f) * (1f - collapse.coerceIn(0f, 1f))

/** The picture leads; the page unfolds near landing and retracts early on collapse. */
internal fun watchPageReveal(progress: Float): Float =
    ((progress - 0.8f) / 0.2f).coerceIn(0f, 1f)

/** The fullscreen picture covers the intact page; only navigation reveals its content. */
internal fun Modifier.watchPageContent(
    fullscreenProgress: () -> Float = { 0f },
    progress: () -> Float,
): Modifier = spatialReveal { watchPageReveal(progress()) }.drawWithContent {
    if (fullscreenProgress() < 1f) drawContent()
}
