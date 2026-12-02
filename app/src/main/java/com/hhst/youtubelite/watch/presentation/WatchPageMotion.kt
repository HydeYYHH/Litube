package com.hhst.youtubelite.watch.presentation

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent

/** The fullscreen picture covers the intact page; only navigation reveals its content. */
internal fun Modifier.watchPageContent(
    fullscreenProgress: () -> Float = { 0f },
    visible: () -> Boolean,
): Modifier = drawWithContent {
    if (visible() && fullscreenProgress() < 1f) drawContent()
}
