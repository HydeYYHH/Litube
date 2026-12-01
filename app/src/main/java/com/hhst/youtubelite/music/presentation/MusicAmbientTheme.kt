package com.hhst.youtubelite.music.presentation

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.hhst.youtubelite.core.YoutubeThumbnail
import com.hhst.youtubelite.core.artworkSources
import com.hhst.youtubelite.ui.design.AppPalette
import com.hhst.youtubelite.ui.design.DarkAppPalette
import com.hhst.youtubelite.ui.design.LocalAppColors
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.motionDuration
import com.hhst.youtubelite.ui.theme.AppAppearance
import com.hhst.youtubelite.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val DefaultAmbientTop = Color(0xFF1F2B38)
internal val DefaultAmbientBottom = Color(0xFF0E1117)
internal val DefaultAmbientAccent = Color(0xFF9EC3FF)

internal data class MusicAmbientColors(
    val active: Boolean = false,
    val topBg: Color = DefaultAmbientTop,
    val midBg: Color = Color(0xFF151C25),
    val bottomBg: Color = DefaultAmbientBottom,
    val surface: Color = Color(0xFF1A222C),
    val surfaceHigh: Color = Color(0xFF232D3A),
    val accent: Color = DefaultAmbientAccent,
    val blurredArt: ImageBitmap? = null,
)

internal val LocalMusicAmbient = compositionLocalOf { MusicAmbientColors() }

internal data class AmbientPaletteSpec(
    val top: Color,
    val bottom: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val accent: Color,
)

@Composable
internal fun MusicAmbientTheme(
    artworkUrl: String,
    content: @Composable () -> Unit,
) {
    val ambient = AppAppearance.mode == ThemeMode.Dynamic
    val motionScale = LocalMotionScale.current
    var extracted by remember {
        mutableStateOf(
            AmbientPaletteSpec(
                top = DefaultAmbientTop,
                bottom = DefaultAmbientBottom,
                surface = Color(0xFF1A222C),
                surfaceHigh = Color(0xFF232D3A),
                accent = DefaultAmbientAccent,
            ),
        )
    }
    var blurredArt by remember { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(ambient, artworkUrl) {
        if (!ambient || artworkUrl.isBlank()) {
            extracted = AmbientPaletteSpec(
                top = DefaultAmbientTop,
                bottom = DefaultAmbientBottom,
                surface = Color(0xFF1A222C),
                surfaceHigh = Color(0xFF232D3A),
                accent = DefaultAmbientAccent,
            )
            blurredArt = null
            return@LaunchedEffect
        }
        val (spec, blurred) = withContext(Dispatchers.Default) {
            val sources = artworkSources(artworkUrl, 128)
            var bitmap: Bitmap? = null
            for (src in sources) {
                bitmap = YoutubeThumbnail.await(src, 128)
                if (bitmap != null) break
            }
            if (bitmap != null) {
                extractAmbientPalette(bitmap) to softBlurBitmap(bitmap)
            } else {
                AmbientPaletteSpec(
                    top = DefaultAmbientTop,
                    bottom = DefaultAmbientBottom,
                    surface = Color(0xFF1A222C),
                    surfaceHigh = Color(0xFF232D3A),
                    accent = DefaultAmbientAccent,
                ) to null
            }
        }
        extracted = spec
        blurredArt = blurred
    }

    if (!ambient) {
        CompositionLocalProvider(LocalMusicAmbient provides MusicAmbientColors(active = false)) {
            content()
        }
        return
    }

    val duration = motionDuration(450, motionScale)
    val topBg by animateColorAsState(extracted.top, tween(duration), label = "ambient-top")
    val bottomBg by animateColorAsState(extracted.bottom, tween(duration), label = "ambient-bottom")
    val midBg = blendColors(topBg, bottomBg, 0.55f)
    val surface by animateColorAsState(extracted.surface, tween(duration), label = "ambient-surface")
    val surfaceHigh by animateColorAsState(extracted.surfaceHigh, tween(duration), label = "ambient-surface-high")
    val accent by animateColorAsState(extracted.accent, tween(duration), label = "ambient-accent")

    val ambientColors = MusicAmbientColors(
        active = true,
        topBg = topBg,
        midBg = midBg,
        bottomBg = bottomBg,
        surface = surface,
        surfaceHigh = surfaceHigh,
        accent = accent,
        blurredArt = blurredArt,
    )

    val musicScheme: ColorScheme = darkColorScheme(
        primary = accent,
        onPrimary = Color(0xFF101318),
        primaryContainer = surfaceHigh,
        onPrimaryContainer = Color.White,
        secondary = accent.copy(alpha = 0.85f),
        onSecondary = Color(0xFF101318),
        secondaryContainer = surfaceHigh,
        onSecondaryContainer = Color.White,
        tertiary = accent,
        onTertiary = Color(0xFF101318),
        tertiaryContainer = surfaceHigh,
        onTertiaryContainer = Color.White,
        background = bottomBg,
        onBackground = Color.White,
        surface = surface,
        onSurface = Color.White,
        surfaceVariant = surfaceHigh,
        onSurfaceVariant = Color.White.copy(alpha = 0.72f),
        surfaceTint = Color.Transparent,
        surfaceDim = bottomBg,
        surfaceBright = surfaceHigh,
        surfaceContainerLowest = bottomBg,
        surfaceContainerLow = surface,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceHigh,
        surfaceContainerHighest = surfaceHigh,
        outline = Color.White.copy(alpha = 0.16f),
        outlineVariant = Color.White.copy(alpha = 0.12f),
        error = Color(0xFFFF6B6B),
    )

    val musicPalette: AppPalette = DarkAppPalette.copy(
        background = bottomBg,
        ink = Color.White,
        secondary = Color.White.copy(alpha = 0.72f),
        surface = Color.White.copy(alpha = 0.11f),
        ghost = Color.White.copy(alpha = 0.16f),
        border = Color.White.copy(alpha = 0.14f),
        navigationDivider = Color.White.copy(alpha = 0.14f),
        scrim = Color.Black.copy(alpha = 0.48f),
        menuScrim = Color.Black.copy(alpha = 0.65f),
        stateLayer = Color.White.copy(alpha = 0.09f),
        red = accent,
        link = accent,
    )

    MaterialTheme(
        colorScheme = musicScheme,
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
    ) {
        CompositionLocalProvider(
            LocalAppColors provides musicPalette,
            LocalMusicAmbient provides ambientColors,
            content = content,
        )
    }
}

internal fun blendColors(first: Color, second: Color, fraction: Float): Color {
    val inv = 1f - fraction
    return Color(
        red = first.red * inv + second.red * fraction,
        green = first.green * inv + second.green * fraction,
        blue = first.blue * inv + second.blue * fraction,
        alpha = 1f,
    )
}

internal fun extractAmbientPalette(bitmap: Bitmap): AmbientPaletteSpec {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) {
        return AmbientPaletteSpec(
            top = DefaultAmbientTop,
            bottom = DefaultAmbientBottom,
            surface = Color(0xFF1A222C),
            surfaceHigh = Color(0xFF232D3A),
            accent = DefaultAmbientAccent,
        )
    }
    val stepX = (w / 16).coerceAtLeast(1)
    val stepY = (h / 16).coerceAtLeast(1)
    val buckets = FloatArray(18)
    val satSum = FloatArray(18)
    val count = IntArray(18)
    val hsv = FloatArray(3)
    var y = 0
    while (y < h) {
        var x = 0
        while (x < w) {
            val px = bitmap.getPixel(x, y)
            if (AndroidColor.alpha(px) >= 128) {
                AndroidColor.colorToHSV(px, hsv)
                if (hsv[2] > 0.08f && hsv[2] < 0.94f) {
                    val bucket = ((hsv[0] / 20f).toInt()).coerceIn(0, 17)
                    val score = 0.25f + hsv[1] * 2.5f
                    buckets[bucket] += score
                    satSum[bucket] += hsv[1]
                    count[bucket]++
                }
            }
            x += stepX
        }
        y += stepY
    }
    var best = -1
    var bestScore = 0f
    for (i in 0 until 18) {
        if (count[i] > 0 && buckets[i] > bestScore) {
            bestScore = buckets[i]
            best = i
        }
    }
    if (best < 0) {
        return AmbientPaletteSpec(
            top = DefaultAmbientTop,
            bottom = DefaultAmbientBottom,
            surface = Color(0xFF1A222C),
            surfaceHigh = Color(0xFF232D3A),
            accent = DefaultAmbientAccent,
        )
    }
    val hue = best * 20f + 10f
    val avgSat = (satSum[best] / count[best]).coerceIn(0.18f, 0.45f)
    val top = Color(AndroidColor.HSVToColor(floatArrayOf(hue, avgSat, 0.27f)))
    val bottom = Color(AndroidColor.HSVToColor(floatArrayOf(hue, (avgSat * 0.78f).coerceAtLeast(0.12f), 0.08f)))
    val surface = Color(AndroidColor.HSVToColor(floatArrayOf(hue, (avgSat * 0.70f).coerceAtLeast(0.12f), 0.14f)))
    val surfaceHigh = Color(AndroidColor.HSVToColor(floatArrayOf(hue, (avgSat * 0.65f).coerceAtLeast(0.12f), 0.21f)))
    val accent = Color(AndroidColor.HSVToColor(floatArrayOf(hue, (avgSat * 1.15f).coerceIn(0.28f, 0.58f), 0.94f)))
    return AmbientPaletteSpec(top, bottom, surface, surfaceHigh, accent)
}

internal fun softBlurBitmap(source: Bitmap): ImageBitmap? {
    val w = 48
    val h = 48
    val scaled = runCatching { Bitmap.createScaledBitmap(source, w, h, true) }.getOrNull() ?: return null
    val pixels = IntArray(w * h)
    scaled.getPixels(pixels, 0, w, 0, 0, w, h)
    val temp = IntArray(w * h)
    val radius = 4
    val div = radius * 2 + 1
    repeat(2) {
        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                var r = 0
                var g = 0
                var b = 0
                for (dx in -radius..radius) {
                    val sx = (x + dx).coerceIn(0, w - 1)
                    val c = pixels[rowOffset + sx]
                    r += (c shr 16) and 0xFF
                    g += (c shr 8) and 0xFF
                    b += c and 0xFF
                }
                temp[rowOffset + x] = (0xFF shl 24) or ((r / div) shl 16) or ((g / div) shl 8) or (b / div)
            }
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                var r = 0
                var g = 0
                var b = 0
                for (dy in -radius..radius) {
                    val sy = (y + dy).coerceIn(0, h - 1)
                    val c = temp[sy * w + x]
                    r += (c shr 16) and 0xFF
                    g += (c shr 8) and 0xFF
                    b += c and 0xFF
                }
                pixels[y * w + x] = (0xFF shl 24) or ((r / div) shl 16) or ((g / div) shl 8) or (b / div)
            }
        }
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(pixels, 0, w, 0, 0, w, h)
    return out.asImageBitmap()
}
