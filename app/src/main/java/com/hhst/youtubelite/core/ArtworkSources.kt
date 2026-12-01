package com.hhst.youtubelite.core

import java.net.URI
import kotlin.math.roundToInt

private val coverPath = Regex("/(vi|vi_webp)/([A-Za-z0-9_-]{11})/(default|mqdefault|hqdefault|sddefault|hq720|maxresdefault)\\.(jpg|webp)")
private val googleSizeWH = Regex("=w(\\d+)-h(\\d+)([^/?#]*)$")
private val googleSizeSquare = Regex("=s(\\d+)([^/?#]*)$")
private val GOOGLE_ART_HOSTS = setOf(
    "lh3.googleusercontent.com",
    "yt3.ggpht.com",
    "yt4.ggpht.com",
    "yt3.googleusercontent.com",
)

private fun isGoogleArtHost(host: String): Boolean =
    host in GOOGLE_ART_HOSTS ||
        host.endsWith(".googleusercontent.com") ||
        host.endsWith(".ggpht.com")

/** Nearby card sizes share a decoded image, including during window resizing. */
internal fun artworkDecodeDimension(targetPx: Int): Int =
    ((targetPx.coerceIn(64, 1600) + 63) / 64 * 64).coerceAtMost(1600)

internal fun artworkSources(url: String?, targetPx: Int): List<String> {
    if (url.isNullOrBlank()) return emptyList()
    val uri = runCatching { URI(url) }.getOrNull() ?: return listOf(url)
    val host = uri.host ?: return listOf(url)
    if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in setOf(-1, 443)) return listOf(url)
    if (host in setOf("i.ytimg.com", "i9.ytimg.com")) {
        val match = coverPath.matchEntire(uri.path) ?: return listOf(url)
        val variant = match.groupValues[3]
        val ext = match.groupValues[4]
        val hasServerOptimization = uri.rawQuery?.contains("sqp=") == true
        if (targetPx <= 720) {
            // Prefer WebP for unparameterized JPEG thumbnails (43%-50% smaller on modern videos).
            if (!hasServerOptimization && ext == "jpg" && variant in setOf("hqdefault", "sddefault", "hq720")) {
                val webp = "https://$host/vi_webp/${match.groupValues[2]}/$variant.webp"
                return listOf(webp, url).distinct()
            }
            return listOf(url)
        }
        if (variant in setOf("hq720", "maxresdefault")) {
            if (!hasServerOptimization && ext == "jpg" && variant == "hq720") {
                val webp = "https://$host/vi_webp/${match.groupValues[2]}/hq720.webp"
                return listOf(webp, url).distinct()
            }
            return listOf(url)
        }
        // Preserve YouTube server-optimized ?sqp= covers unless the source is tiny (default/mqdefault).
        if (hasServerOptimization && variant in setOf("hqdefault", "sddefault")) return listOf(url)
        // Unparameterized hq720.webp is ~180 KiB (5x-9x larger than hqdefault.webp ~35 KiB); reserve hq720 for large >=1200px hero views without ?sqp=.
        val preferredVariant = if (!hasServerOptimization && targetPx >= 1200) "hq720.webp" else "hqdefault.webp"
        val preferred = "https://$host/vi_webp/${match.groupValues[2]}/$preferredVariant"
        return listOf(preferred, url).distinct()
    }
    if (!isGoogleArtHost(host)) return listOf(url)
    val desiredPx = if (targetPx <= 0) 256 else artworkDecodeDimension(targetPx).coerceAtMost(720)
    val split = url.indexOfAny(charArrayOf('?', '#'))
    val base = if (split >= 0) url.substring(0, split) else url
    val suffixQuery = if (split >= 0) url.substring(split) else ""
    val whMatch = googleSizeWH.find(base)
    val upgradedBase = if (whMatch != null) {
        val w = whMatch.groupValues[1].toIntOrNull()
        val h = whMatch.groupValues[2].toIntOrNull()
        val flags = whMatch.groupValues[3]
        if (w != null && h != null && w > 0 && h > 0 &&
            (maxOf(w, h) < desiredPx || maxOf(w, h) > desiredPx * 3 / 2)) {
            val newW = if (w >= h) desiredPx else ((w.toDouble() * desiredPx) / h).roundToInt().coerceAtLeast(1)
            val newH = if (h >= w) desiredPx else ((h.toDouble() * desiredPx) / w).roundToInt().coerceAtLeast(1)
            base.substring(0, whMatch.range.first) + "=w$newW-h$newH$flags"
        } else null
    } else {
        googleSizeSquare.find(base)?.let { sMatch ->
            val size = sMatch.groupValues[1].toIntOrNull()
            val flags = sMatch.groupValues[2]
            if (size != null && size > 0 && (size < desiredPx || size > desiredPx * 3 / 2)) {
                base.substring(0, sMatch.range.first) + "=s$desiredPx$flags"
            } else null
        }
    }
    val upgraded = upgradedBase?.plus(suffixQuery)
    return if (upgraded != null && upgraded != url) listOf(upgraded, url).distinct() else listOf(url)
}
