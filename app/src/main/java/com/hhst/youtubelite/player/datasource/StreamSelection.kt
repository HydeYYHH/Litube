package com.hhst.youtubelite.player.datasource

import com.hhst.youtubelite.extractor.Format

object StreamSelection {

    /** Nearest lower height to [preferredQuality], then smallest step up; null/invalid selects the highest. */
    fun selectVideo(formats: List<Format>, preferredQuality: String?): Format? {
        val best = filterBest(formats)
        return selectVideoQuality(best, preferredQuality, { it.height }, { it.fps })
            ?: best.firstOrNull() // Missing dimensions alone do not make a stream unplayable.
    }

    internal fun <T> selectVideoQuality(
        candidates: List<T>, preferredQuality: String?, height: (T) -> Int, fps: (T) -> Int,
    ): T? {
        val sorted = candidates.filter { height(it) > 0 }
            .sortedWith(compareByDescending<T>(height).thenByDescending(fps))
        val target = preferredQuality?.let(::parseHeight) ?: 0
        if (target <= 0) return sorted.firstOrNull()
        val chosenHeight = sorted.firstOrNull { height(it) <= target }?.let(height)
            ?: sorted.lastOrNull()?.let(height) ?: return null
        val atHeight = sorted.filter { height(it) == chosenHeight }
        val targetFps = preferredQuality?.let(::parseFps) ?: 0
        return atHeight.firstOrNull { targetFps > 0 && fps(it) == targetFps } ?: atHeight.firstOrNull()
    }

    fun audioCandidates(formats: List<Format>, preferredKey: String? = null): List<Format> {
        val matching = if (preferredKey.isNullOrBlank()) formats
        else AudioTrackIdentity.matchingFormats(formats, preferredKey)
        return matching.filter(AudioTrackIdentity::isOriginal).ifEmpty {
            matching.filter { it.audioTrackType.equals("default", ignoreCase = true) }.ifEmpty { matching }
        }
    }

    /** Nearest lower audio bitrate to [preferredBitrate] (bps), else smallest step up; null selects highest. */
    fun selectAudioBitrate(candidates: List<Format>, preferredBitrate: Int?): Format? {
        if (candidates.isEmpty()) return null
        val target = preferredBitrate?.takeIf { it > 0 } ?: return candidates.maxByOrNull { it.bitrate }
        val atOrBelow = candidates.filter { it.bitrate in 1..target }.maxByOrNull { it.bitrate }
        if (atOrBelow != null) return atOrBelow
        return candidates.filter { it.bitrate > 0 }.minByOrNull { it.bitrate } ?: candidates.maxByOrNull { it.bitrate }
    }

    @JvmOverloads
    fun selectAudio(formats: List<Format>, preferredKey: String? = null, preferredBitrate: Int? = null): Format? =
        selectAudioBitrate(audioCandidates(formats, preferredKey), preferredBitrate)

    /** Distinct playable audio bitrates (bps) for the chosen track, sorted descending and deduped per kbps. */
    fun audioQualities(formats: List<Format>, preferredKey: String? = null, allowAndroidVr: Boolean = false): List<Int> {
        val pool = directAudioFormats(formats, preferredKey, allowAndroidVr)
        return pool.map { it.bitrate }.filter { it > 0 }
            .sortedDescending()
            .distinctBy { (it + 500) / 1000 }
    }

    internal fun directAudioFormats(formats: List<Format>, preferredKey: String?, allowAndroidVr: Boolean = false) =
        preferPlayable(audioCandidates(formats.filter { it.audioOnly }, preferredKey), allowAndroidVr)

    fun filterBest(formats: List<Format>): List<Format> {
        if (formats.isEmpty()) return emptyList()
        val best = LinkedHashMap<String, Format>()
        for (f in formats) {
            val key = "${f.height}#${f.fps}"
            val prev = best[key]
            if (prev == null || isBetter(f, prev)) best[key] = f
        }
        return best.values.sortedWith(
            compareByDescending<Format> { it.height }.thenByDescending { it.fps },
        )
    }

    internal fun isBetter(a: Format, b: Format): Boolean {
        if (a.requestPlan == null && b.requestPlan == null) {
            val potA = hasPoToken(a)
            val potB = hasPoToken(b)
            if (potA != potB) return potA
        }
        val hwA = CodecCapabilities.isHardwareDecodable(a)
        val hwB = CodecCapabilities.isHardwareDecodable(b)
        if (hwA != hwB) return hwA
        // Prefer standard SDR over 10-bit HDR in dedup (HDR uses 1.7x-3.6x bitrate).
        val hdrA = isHdr(a)
        val hdrB = isHdr(b)
        if (hdrA != hdrB) return !hdrA
        val pa = codecPriority(a.codec)
        val pb = codecPriority(b.codec)
        if (pa != pb) return pa > pb
        if (a.fps != b.fps) return a.fps > b.fps
        return if (a.bitrate > 0 && b.bitrate > 0) a.bitrate < b.bitrate else a.bitrate > b.bitrate
    }

    /** Identifies 10/12-bit HDR streams by quality label, known YouTube HDR itags, or RFC 6381 codec profile. */
    fun isHdr(format: Format): Boolean {
        if (format.qualityLabel?.contains("HDR", ignoreCase = true) == true) return true
        if (format.itag in HDR_ITAGS) return true
        val codec = format.codec?.lowercase() ?: return false
        if (codec.startsWith("vp09.02.") || codec.startsWith("vp09.03.")) return true
        if (codec.startsWith("av01.")) {
            val bitDepth = codec.split('.').getOrNull(3)
            if (bitDepth == "10" || bitDepth == "12") return true
        }
        if (codec.startsWith("hev1.2.") || codec.startsWith("hvc1.2.")) return true
        return false
    }

    private val HDR_ITAGS = setOf(
        330, 331, 332, 333, 334, 335, 336, 337, // VP9 60fps HDR (144p..2160p)
        694, 695, 696, 697, 698, 699, 700, 701, 702, // AV1 60fps HDR (144p..4320p)
    )

    /**
     * Decodable first, poToken first, then anything except ANDROID_VR (pot-less ANDROID_VR
     * 403s mid-stream). Empty when nothing is decodable so the caller fails fast into re-extract.
     */
    fun preferPlayable(formats: List<Format>, allowAndroidVr: Boolean = false): List<Format> {
        return preferTransport(formats.filter(CodecCapabilities::isDecodable), allowAndroidVr)
    }

    /** Preserve the transport-qualified catalog; decoder support only steers automatic selection. */
    fun preferTransport(formats: List<Format>, allowAndroidVr: Boolean = false): List<Format> {
        if (formats.any { it.requestPlan != null }) return formats.filter { it.requestPlan != null }
        val withPot = formats.filter(::hasPoToken)
        if (withPot.isNotEmpty()) return withPot
        val stable = formats.filter { !isAndroidVr(it) }
        if (stable.isNotEmpty()) return stable
        if (allowAndroidVr && formats.isNotEmpty()) return formats
        return emptyList()
    }

    internal fun videoCatalog(formats: List<Format>): List<Format> = filterBest(
        formats.groupBy { it.height to it.fps }.values.flatMap { alternatives ->
            alternatives.filter(CodecCapabilities::isDecodable).ifEmpty { alternatives }
        },
    )

    fun hasPoToken(format: Format): Boolean {
        val url = format.url
        return "?pot=" in url || "&pot=" in url
    }

    fun isAndroidVr(format: Format): Boolean = streamingClient(format.url) == "ANDROID_VR"

    fun isMuxed(format: Format): Boolean = !format.videoOnly && !format.audioOnly

    /**
     * True when the minting client serves adaptive URLs without the ~64 s read window that
     * pot-less IOS/ANDROID/WEB URLs are throttled by. As of 2026-08 only VISIONOS qualifies.
     */
    fun isWindowExempt(format: Format): Boolean =
        streamingClient(format.url) == "VISIONOS" || hasPoToken(format)

    fun streamingClient(url: String): String? {
        val amp = url.indexOf("&c=")
        val q = url.indexOf("?c=")
        val start = when {
            amp >= 0 && (q < 0 || amp < q) -> amp + 3
            q >= 0 -> q + 3
            else -> return null
        }
        val end = url.indexOf('&', start).let { if (it < 0) url.length else it }
        return url.substring(start, end).ifEmpty { null }
    }

    fun codecPriority(codec: String?): Int {
        val lower = codec?.lowercase() ?: return 0
        return when {
            lower.contains("av01") || lower.contains("av1") -> 4
            // VP9 arrives as "vp9" or RFC 6381 ("vp09.00.10.08" — no "vp9" substring).
            lower.startsWith("vp9") || lower.startsWith("vp09") || lower.contains("vp8") -> 3
            // HEVC arrives as h265/hevc or RFC 6381 ("hev1.1.6.L93").
            lower.contains("h265") || lower.contains("hevc") ||
                lower.startsWith("hvc1") || lower.startsWith("hev1") -> 2
            lower.startsWith("avc") || lower.startsWith("h264") -> 1
            else -> 0
        }
    }

    fun parseHeight(quality: String): Int {
        if (quality.equals("4K", ignoreCase = true)) return 2160
        val pIndex = quality.indexOf('p')
        if (pIndex > 0) {
            return quality.substring(0, pIndex).toIntOrNull() ?: 0
        }
        return quality.filter { it.isDigit() }.toIntOrNull() ?: 0
    }

    fun parseFps(quality: String): Int {
        val pIndex = quality.indexOf('p')
        if (pIndex < 0 || pIndex + 1 >= quality.length) return 0
        return quality.substring(pIndex + 1).toIntOrNull() ?: 0
    }
}
