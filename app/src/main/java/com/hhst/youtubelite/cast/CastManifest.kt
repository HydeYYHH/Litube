@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.cast

import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ChunkIndex
import com.hhst.youtubelite.core.Markup
import com.hhst.youtubelite.extractor.Format

/** DASH MPD for Chromecast/dash.js: sidx [ChunkIndex] emits SegmentList `?seg=` URLs (receiver cannot parse sidx); else BaseURL + SegmentBase. */
object CastManifest {

    /** ~4 h at 5 s/segment; longer videos fall back to SegmentBase. */
    private const val MAX_SEGMENT_LIST_ENTRIES = 3000

    fun usableSegmentIndex(index: ChunkIndex?): Boolean =
        index != null && index.length in 1..MAX_SEGMENT_LIST_ENTRIES

    fun build(
        video: Format?,
        audio: Format?,
        durationMs: Long,
        proxyBase: String,
        videoIndex: ChunkIndex? = null,
        audioIndex: ChunkIndex? = null,
        generation: Long = 0L,
    ): String? {
        val videoXml = video?.let { adaptation(it, "v", proxyBase, videoIndex, generation) }
        val audioXml = audio?.let { adaptation(it, "a", proxyBase, audioIndex, generation) }
        if (videoXml == null && audioXml == null) return null
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            append("<MPD xmlns=\"urn:mpeg:dash:schema:MPD:2011\"")
            append(" profiles=\"urn:mpeg:dash:profile:isoff-live:2011\"")
            append(" type=\"static\" minBufferTime=\"PT1.500S\"")
            append(" mediaPresentationDuration=\"${formatDuration(durationMs / 1000)}\">")
            append("<Period>")
            if (videoXml != null) append(videoXml)
            if (audioXml != null) append(audioXml)
            append("</Period></MPD>")
        }
    }

    private fun adaptation(
        format: Format,
        token: String,
        proxyBase: String,
        index: ChunkIndex?,
        generation: Long,
    ): String? {
        // Unusable without byte ranges: no init segment and no sidx → receiver cannot locate media.
        if (!format.hasDashRanges) return null
        // Container mime drives decoder choice; a mismatched container is MEDIA_ERR_DECODE on receivers.
        val mime = Markup.xml(format.mimeType.ifBlank {
            if (format.audioOnly) "audio/mp4" else "video/mp4"
        })
        val contentType = if (format.audioOnly) "audio" else "video"
        val codecs = Markup.xml(format.codec.orEmpty())
        val bandwidth = format.bitrate.takeIf { it > 0 } ?: 1
        val rawStreamUrl = streamUrl(proxyBase, token, generation)
        val streamUrl = Markup.xml(rawStreamUrl)
        return buildString {
            append("<AdaptationSet id=\"${if (format.audioOnly) 1 else 0}\"")
            append(" mimeType=\"$mime\" contentType=\"$contentType\"")
            append(" subsegmentAlignment=\"true\">")
            append("<Role schemeIdUri=\"urn:mpeg:dash:role:2011\" value=\"main\"/>")
            append("<Representation id=\"${format.itag ?: token}\"")
            append(" codecs=\"$codecs\" startWithSAP=\"1\" maxPlayoutRate=\"1\"")
            append(" bandwidth=\"$bandwidth\"")
            if (format.width > 0) append(" width=\"${format.width}\"")
            if (format.height > 0) append(" height=\"${format.height}\"")
            if (format.fps > 0) append(" frameRate=\"${format.fps}\"")
            append(">")
            if (format.audioOnly) {
                append("<AudioChannelConfiguration")
                append(" schemeIdUri=\"urn:mpeg:dash:23003:3:audio_channel_configuration:2012\"")
                append(" value=\"${if (format.audioChannels > 0) format.audioChannels else 2}\"/>")
            }
            if (index != null && usableSegmentIndex(index)) {
                // The bundled dash.js maps SegmentList URLs by timeline-entry index; keep one S per URL because r compression would replay an earlier chunk.
                val eptUs = index.timesUs[0]
                append("<SegmentList timescale=\"1000000\"")
                if (eptUs != 0L) append(" presentationTimeOffset=\"$eptUs\"")
                append(">")
                append("<Initialization sourceURL=\"$streamUrl\" range=\"${format.initStart}-${format.initEnd}\"/>")
                append("<SegmentTimeline>")
                for (i in 0 until index.length) {
                    append("<S")
                    if (i == 0 && eptUs != 0L) append(" t=\"$eptUs\"")
                    append(" d=\"${index.durationsUs[i]}\"/>")
                }
                append("</SegmentTimeline>")
                for (i in 0 until index.length) {
                    val start = index.offsets[i]
                    val end = start + index.sizes[i] - 1
                    append(
                        "<SegmentURL media=\"${Markup.xml(
                            "$rawStreamUrl${queryJoin(rawStreamUrl)}seg=$start-$end",
                        )}\"/>",
                    )
                }
                append("</SegmentList>")
            } else {
                append("<BaseURL>$streamUrl</BaseURL>")
                append("<SegmentBase indexRange=\"${format.indexStart}-${format.indexEnd}\"")
                append(">")
                append("<Initialization range=\"${format.initStart}-${format.initEnd}\"/>")
                append("</SegmentBase>")
            }
            append("</Representation></AdaptationSet>")
        }
    }

    private fun streamUrl(proxyBase: String, token: String, generation: Long): String {
        val base = "$proxyBase/stream/$token"
        return if (generation > 0L) "$base?g=$generation" else base
    }

    private fun queryJoin(url: String): String = if ('?' in url) "&" else "?"

    private fun formatDuration(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return "PT${h}H${m}M${s}S"
    }
}
