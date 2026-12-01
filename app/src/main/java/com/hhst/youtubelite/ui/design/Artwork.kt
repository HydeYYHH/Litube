package com.hhst.youtubelite.ui.design

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import com.hhst.youtubelite.R
import com.hhst.youtubelite.ui.YoutubeThumb

@Composable
fun Artwork(
    asset: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    fallback: String? = null,
    shape: Shape? = null,
    onAspectRatio: ((Float) -> Unit)? = null,
) {
    val clipModifier = shape?.let { Modifier.clip(it) } ?: Modifier
    if (asset.startsWith("https://") || asset.startsWith("http://") || asset.startsWith("//")) {
        YoutubeThumb(if (asset.startsWith("//")) "https:$asset" else asset,
            modifier, contentScale = contentScale, placeholderColor = DesignTokens.Surface,
            fallbackUrl = fallback?.let { if (it.startsWith("//")) "https:$it" else it },
            shape = shape,
            onAspectRatio = onAspectRatio)
        return
    }
    val preview = when (asset) {
        "dream" -> R.drawable.sample_dream
        "sintel" -> R.drawable.sample_sintel
        "bunny" -> R.drawable.sample_bunny
        else -> null
    }
    if (preview == null) {
        Box(modifier.then(clipModifier).background(DesignTokens.Surface))
        return
    }
    val painter = painterResource(preview)
    val size = painter.intrinsicSize
    if (onAspectRatio != null && size.width.isFinite() && size.height > 0f && size.height.isFinite()) {
        LaunchedEffect(asset, size) { onAspectRatio(size.width / size.height) }
    }
    Image(
        painter,
        contentDescription = null,
        modifier = modifier.then(clipModifier),
        contentScale = contentScale,
    )
}
