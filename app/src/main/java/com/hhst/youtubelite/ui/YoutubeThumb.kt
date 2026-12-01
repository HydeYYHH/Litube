package com.hhst.youtubelite.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.hhst.youtubelite.core.YoutubeThumbnail
import com.hhst.youtubelite.core.artworkDecodeDimension
import com.hhst.youtubelite.core.artworkSources
import kotlinx.coroutines.delay

@Composable
fun YoutubeThumb(
    url: String?,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
    placeholderColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    fallbackUrl: String? = null,
    shape: Shape? = null,
    onAspectRatio: ((Float) -> Unit)? = null,
    hintSizeDp: Dp? = null,
    placeholder: @Composable BoxScope.() -> Unit = {},
) {
    val clipModifier = shape?.let { Modifier.clip(it) } ?: Modifier
    val density = LocalDensity.current
    var measuredMaxPx by remember { mutableIntStateOf(0) }
    val effectivePx = when {
        measuredMaxPx > 0 -> measuredMaxPx
        hintSizeDp != null -> with(density) { hintSizeDp.toPx().toInt() }
        else -> 0
    }
    val maxDim = if (effectivePx > 0) artworkDecodeDimension(effectivePx.coerceAtLeast(128)) else 0
    val refreshEpoch by YoutubeThumbnail.refreshEpoch.collectAsState()
    val sources = remember(url, fallbackUrl, maxDim) {
        val dim = if (maxDim > 0) maxDim else artworkDecodeDimension(128)
        (artworkSources(url, dim) + artworkSources(fallbackUrl, dim)).distinct()
    }
    fun acceptable(source: String, image: Bitmap): Boolean =
        source == url || source == fallbackUrl || maxOf(image.width, image.height) > 120
    // Decode-size/cache-clear must not erase an owned image; only source change resets identity.
    var bitmap by remember(url, fallbackUrl) {
        mutableStateOf(sources.firstNotNullOfOrNull { source ->
            val hit = if (maxDim > 0) {
                YoutubeThumbnail.cached(source, maxDim, allowHardware = true)
                    ?: YoutubeThumbnail.cachedForDisplay(source, allowHardware = true)
            } else {
                YoutubeThumbnail.cachedForDisplay(source, allowHardware = true)
            }
            hit?.takeIf { acceptable(source, it) }
        })
    }
    var loadedDim by remember(url, fallbackUrl) {
        mutableIntStateOf(bitmap?.let { maxOf(it.width, it.height) } ?: 0)
    }
    LaunchedEffect(url, fallbackUrl, maxDim, refreshEpoch) {
        if (sources.isEmpty()) {
            bitmap = null
            loadedDim = 0
            return@LaunchedEffect
        }
        // Constrained cards get exact px frame 1; wrap-content waits 32 ms so images never stall blank.
        val decodeDim = if (maxDim > 0) maxDim else {
            delay(32)
            artworkDecodeDimension(360)
        }
        // Already loaded at an adequate resolution for this URL: skip re-fetching on unrelated refreshEpoch bumps.
        if (bitmap != null && (loadedDim >= decodeDim || maxDim <= 0)) return@LaunchedEffect
        val fetchSources = if (decodeDim == maxDim) sources else {
            (artworkSources(url, decodeDim) + artworkSources(fallbackUrl, decodeDim)).distinct()
        }
        repeat(3) { attempt ->
            for (source in fetchSources) {
                val image = YoutubeThumbnail.await(source, decodeDim, allowHardware = true)
                if (image != null && acceptable(source, image)) {
                    bitmap = image
                    loadedDim = maxOf(image.width, image.height)
                    return@LaunchedEffect
                }
            }
            if (attempt == 2) return@LaunchedEffect
            val retryAfter = fetchSources.mapNotNull(YoutubeThumbnail::retryDelayMillis).minOrNull()
                ?: return@LaunchedEffect
            delay(retryAfter)
        }
    }
    Box(
        modifier
            .then(clipModifier)
            .background(placeholderColor)
            .onSizeChanged { size ->
                val next = maxOf(size.width, size.height)
                if (next > 0 && next != measuredMaxPx) measuredMaxPx = next
            },
        contentAlignment = Alignment.Center,
    ) {
        key(url, fallbackUrl) {
            val bmp = bitmap
            if (bmp != null) {
                if (onAspectRatio != null && bmp.height > 0) {
                    LaunchedEffect(bmp) { onAspectRatio(bmp.width.toFloat() / bmp.height) }
                }
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = contentDescription,
                    contentScale = contentScale,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                placeholder()
            }
        }
    }
}
