package com.hhst.youtubelite.dearrow

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import com.hhst.youtubelite.navigation.WatchTransition
import com.hhst.youtubelite.ui.design.Artwork
import org.koin.java.KoinJavaComponent.get

/** Display-layer DeArrow decoration; originals stay canonical until a replacement arrives, so item identity and persistence are untouched. */
@Composable
fun rememberDeArrowTitle(videoId: String?, original: String): String {
    if (videoId.isNullOrBlank()) return original
    val service = remember { get<DeArrowService>(DeArrowService::class.java) }
    val enabled by service.titlesEnabled.collectAsState()
    var replaced by remember(videoId, original) { mutableStateOf<String?>(null) }
    LaunchedEffect(videoId, original, enabled) {
        replaced = null
        if (!enabled) return@LaunchedEffect
        val branding = service.branding(videoId) ?: return@LaunchedEffect
        // The toggle may have flipped while the bucket was in flight.
        if (service.titlesEnabled.value) replaced = branding.title
    }
    return replaced?.takeIf { it.isNotBlank() } ?: original
}

@Composable
fun rememberDeArrowArtwork(videoId: String?, original: String): String {
    if (videoId.isNullOrBlank()) return original
    val service = remember { get<DeArrowService>(DeArrowService::class.java) }
    val enabled by service.thumbnailsEnabled.collectAsState()
    var replaced by remember(videoId, original) { mutableStateOf<String?>(null) }
    LaunchedEffect(videoId, original, enabled) {
        replaced = null
        if (!enabled) return@LaunchedEffect
        val branding = service.branding(videoId) ?: return@LaunchedEffect
        if (service.thumbnailsEnabled.value) replaced = deArrowThumbnailUrl(videoId, branding.thumbTime)
    }
    return replaced ?: original
}

@Composable
fun VideoArtwork(videoId: String?, original: String, modifier: Modifier = Modifier) {
    val view = LocalView.current
    val displayed = rememberDeArrowArtwork(videoId, original)
    Artwork(displayed,
        modifier.onGloballyPositioned { coordinates ->
            if (videoId != null) WatchTransition.artwork(view, videoId, coordinates.boundsInWindow())
        }, fallback = original)
}

fun deArrowThumbnailUrl(videoId: String, thumbTime: Double?): String? {
    val time = thumbTime ?: return null
    return "https://dearrow-thumb.ajay.app/api/v1/getThumbnail?videoID=$videoId&time=$time"
}
