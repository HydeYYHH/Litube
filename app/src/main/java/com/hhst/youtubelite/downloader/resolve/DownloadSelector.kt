package com.hhst.youtubelite.downloader.resolve

import com.hhst.youtubelite.downloader.net.DownloadBitrate

import com.hhst.youtubelite.downloader.core.DownloadConfig
import com.hhst.youtubelite.downloader.net.DownloadResourceIdentity
import com.hhst.youtubelite.extractor.Format
import com.hhst.youtubelite.player.datasource.AudioTrackIdentity
import com.hhst.youtubelite.player.datasource.StreamSelection
import com.hhst.youtubelite.player.datasource.SubtitleSelection

/**
 * Download picks: unlike playback's unbounded [StreamSelection], caps default height
 * at 1080p and refuses gated mux combos and silent language fallbacks.
 */
object DownloadSelector {
    const val DEFAULT_MAX_HEIGHT = 1080

    fun select(catalog: DownloadCatalog, config: DownloadConfig): DownloadSelection {
        liveOrPremiere(catalog)?.let { return it }
        if (config.attachmentsOnly) return selectAttachments(catalog, config)
        val files = catalog.formats.filter(::isFileStream)
        if (files.isEmpty()) {
            return fail(
                DownloadUnavailableReason.NO_FILE_STREAMS,
                "no downloadable file streams",
            )
        }

        val subtitle = subtitleOutcome(catalog, config)

        if (config.audioOnly) {
            val audio = when (val result = selectAudio(files, config, catalog.videoId)) {
                is DownloadSelection.Failed -> return result
                is DownloadSelection.Ready -> result.plan.audio ?: return codecUnavailable()
            }
            return DownloadSelection.Ready(
                DownloadPlan(
                    audio = audio,
                    subtitle = subtitle.choice,
                    subtitleFailure = subtitle.failure,
                    cover = coverChoice(catalog, config),
                    coverFailure = coverFailure(catalog, config),
                ),
            )
        }

        val videoId = catalog.videoId
        val videoPick = when (val videoResult = selectVideo(files, config, videoId)) {
            is DownloadSelection.Failed -> return videoResult
            is DownloadSelection.Ready -> videoResult.plan
        }
        val media = if (videoPick.muxed != null) videoPick else {
            val video = videoPick.video ?: return codecUnavailable()
            val audioFiles = files.filter { it.audioOnly }
            val audioResult = if (audioFiles.isEmpty()) codecUnavailable() else selectAudio(audioFiles, config, videoId)
            val audio = (audioResult as? DownloadSelection.Ready)?.plan?.audio
            if (audio != null && DownloadCodecs.comboEnabled(video.format, audio.format, audioOnly = false)) {
                videoPick.copy(audio = audio)
            } else {
                // Exact selections and ambiguous audio must remain explicit; a progressive stream can otherwise supply both tracks.
                val fallback = if (config.videoItagHint == null &&
                    (audioResult as? DownloadSelection.Failed)?.reason != DownloadUnavailableReason.AUDIO_TRACK_AMBIGUOUS
                ) pickMuxed(files, config, videoId) else null
                fallback ?: return (audioResult as? DownloadSelection.Failed ?: codecUnavailable())
            }
        }

        return DownloadSelection.Ready(
            media.copy(
                subtitle = subtitle.choice,
                subtitleFailure = subtitle.failure,
                cover = coverChoice(catalog, config),
                coverFailure = coverFailure(catalog, config),
            ),
        )
    }

    private fun selectAttachments(catalog: DownloadCatalog, config: DownloadConfig): DownloadSelection {
        if (!config.includeSubtitle && !config.includeCover) {
            return fail(
                DownloadUnavailableReason.NO_FILE_STREAMS,
                "attachments-only download has no subtitle or cover",
            )
        }
        val subtitle = subtitleOutcome(catalog, config)
        val cover = coverChoice(catalog, config)
        if (subtitle.choice == null && cover == null) {
            return fail(
                subtitle.failure ?: coverFailure(catalog, config) ?: DownloadUnavailableReason.NO_FILE_STREAMS,
                "attachments-only download has no subtitle or cover",
            )
        }
        return DownloadSelection.Ready(
            DownloadPlan(
                subtitle = subtitle.choice,
                subtitleFailure = subtitle.failure,
                cover = cover,
                coverFailure = coverFailure(catalog, config),
            ),
        )
    }

    private fun liveOrPremiere(catalog: DownloadCatalog): DownloadSelection.Failed? {
        if (!catalog.isLive) return null
        return if (catalog.durationSec > 0L) {
            fail(DownloadUnavailableReason.PREMIERE_UNSTARTED, "unstarted premiere")
        } else {
            fail(DownloadUnavailableReason.LIVE, "live stream is not downloadable")
        }
    }

    internal fun isFileStream(format: Format): Boolean {
        val url = format.url
        if (url.isBlank()) return false
        return "/videoplayback" in url || format.itag != null
    }

    private fun selectVideo(files: List<Format>, config: DownloadConfig, videoId: String): DownloadSelection {
        val hint = config.videoItagHint
        if (hint != null && hint > 0) {
            // An explicit confirm-sheet itag is an EXACT request: when gone the user must reselect.
            val hinted = files.firstOrNull { it.itag == hint && !it.audioOnly }
            if (hinted != null && DownloadCodecs.videoEnabled(hinted)) {
                return if (hinted.videoOnly) {
                    DownloadSelection.Ready(DownloadPlan(video = mediaChoice(videoId, hinted)))
                } else {
                    if (!DownloadCodecs.comboEnabled(hinted, null, audioOnly = false)) return codecUnavailable()
                    if (!matchesMuxedTrack(hinted, config)) return unavailableAudio(config.audioTrack)
                    DownloadSelection.Ready(DownloadPlan(muxed = mediaChoice(videoId, hinted)))
                }
            }
            return fail(
                DownloadUnavailableReason.QUALITY_UNAVAILABLE,
                "selected quality is unavailable; choose again",
            )
        }
        val cap = config.qualityCapHeight()
        val adaptive = files.filter { it.videoOnly && DownloadCodecs.videoEnabled(it) }
        val chosen = pickCappedVideo(adaptive, cap, config.videoQuality)
        if (chosen != null) {
            return DownloadSelection.Ready(DownloadPlan(video = mediaChoice(videoId, chosen)))
        }
        pickMuxed(files, config, videoId)?.let { return DownloadSelection.Ready(it) }
        if (!config.audioTrack.isNullOrBlank() && files.any { StreamSelection.isMuxed(it) &&
                DownloadCodecs.comboEnabled(it, null, audioOnly = false) && it.height <= cap })
            return unavailableAudio(config.audioTrack)
        val gatedExists = files.any { it.videoOnly || StreamSelection.isMuxed(it) }
        return if (gatedExists) codecUnavailable() else fail(
            DownloadUnavailableReason.NO_FILE_STREAMS,
            "no downloadable file streams",
        )
    }

    private fun pickMuxed(files: List<Format>, config: DownloadConfig, videoId: String): DownloadPlan? {
        val candidates = files.filter { StreamSelection.isMuxed(it) &&
            DownloadCodecs.comboEnabled(it, null, audioOnly = false) && matchesMuxedTrack(it, config) }
        return pickCappedVideo(candidates, config.qualityCapHeight(), config.videoQuality)
            ?.let { DownloadPlan(muxed = mediaChoice(videoId, it)) }
    }

    private fun matchesMuxedTrack(format: Format, config: DownloadConfig): Boolean =
        config.audioTrack.isNullOrBlank() || AudioTrackIdentity.matches(format, config.audioTrack)

    /** [qualityLabel] is a cap, not a preference, so retries keep the stored quality string. */
    private fun pickCappedVideo(formats: List<Format>, capHeight: Int, qualityLabel: String?): Format? {
        val best = StreamSelection.filterBest(formats).filter { it.height <= capHeight }
        if (best.isEmpty()) return null
        val fps = qualityLabel?.let { StreamSelection.parseFps(it) } ?: 0
        if (fps > 0) {
            best.firstOrNull { it.height == capHeight && it.fps == fps }?.let { return it }
        }
        return best.first()
    }

    private fun selectAudio(
        files: List<Format>,
        config: DownloadConfig,
        videoId: String,
    ): DownloadSelection {
        val pool = files.filter { it.audioOnly }.ifEmpty { files.filter(StreamSelection::isMuxed) }
        val preferred = config.audioTrack
        val chosenGroup = if (!preferred.isNullOrBlank()) {
            pool.filter { AudioTrackIdentity.matches(it, preferred) }.ifEmpty {
                return unavailableAudio(preferred)
            }
        } else {
            val tracks = pool.groupBy(AudioTrackIdentity::key)
            val originals = tracks.values.filter { group -> group.any(AudioTrackIdentity::isOriginal) }
            val defaults = tracks.values.filter { group -> group.any { it.audioTrackType.equals("default", ignoreCase = true) } }
            if (originals.size > 1 || defaults.size > 1) return ambiguousAudio()
            when {
                originals.size == 1 -> originals.single()
                defaults.size == 1 -> defaults.single()
                tracks.size == 1 -> tracks.values.single()
                else -> return ambiguousAudio()
            }
        }
        val available = chosenGroup.filter { format ->
            if (format.audioOnly) DownloadCodecs.audioEnabled(format)
            else DownloadCodecs.comboEnabled(format, null, audioOnly = false)
        }.ifEmpty { return codecUnavailable() }
        val bitrate = config.audioBitrate?.takeIf { it > 0 }
        val qualities = if (bitrate == null) available else available.filter { it.bitrate in 1..bitrate }
        val chosen = qualities.firstOrNull { config.audioItagHint != null && it.itag == config.audioItagHint }
            ?: qualities.maxByOrNull { it.bitrate }
            ?: return fail(DownloadUnavailableReason.QUALITY_UNAVAILABLE, "audio bitrate is unavailable")
        return DownloadSelection.Ready(
            DownloadPlan(audio = mediaChoice(videoId, chosen)),
        )
    }

    /** Subtitle selection never aborts the media plan; failures ride along. */
    private class SubtitleOutcome(
        val choice: DownloadSidecarChoice?,
        val failure: DownloadUnavailableReason?,
    )

    private fun subtitleOutcome(catalog: DownloadCatalog, config: DownloadConfig): SubtitleOutcome {
        if (!config.includeSubtitle) return SubtitleOutcome(null, null)
        val language = config.subtitleLanguage
        if (language.isNullOrBlank()) {
            return SubtitleOutcome(
                null,
                DownloadUnavailableReason.SUBTITLE_LANGUAGE_UNAVAILABLE,
            )
        }
        val picked = SubtitleSelection.select(catalog.subtitles, language).firstOrNull { sub ->
            !language.contains('|') || SubtitleSelection.key(sub.languageCode, sub.autoGenerated) == language
        }
            ?: return SubtitleOutcome(
                null,
                DownloadUnavailableReason.SUBTITLE_LANGUAGE_UNAVAILABLE,
            )
        return SubtitleOutcome(
            DownloadSidecarChoice(
                url = picked.url,
                mimeType = picked.mimeType.ifBlank { "text/vtt" },
                extension = subtitleExtension(picked.mimeType),
                language = picked.languageCode,
                requestPlan = picked.requestPlan,
            ),
            null,
        )
    }

    private fun coverFailure(catalog: DownloadCatalog, config: DownloadConfig): DownloadUnavailableReason? {
        if (!config.includeCover) return null
        return if (catalog.thumbnailUrl.isNullOrBlank()) {
            DownloadUnavailableReason.NO_FILE_STREAMS
        } else {
            null
        }
    }

    private fun coverChoice(catalog: DownloadCatalog, config: DownloadConfig): DownloadSidecarChoice? {
        if (!config.includeCover) return null
        val url = catalog.thumbnailUrl?.takeIf { it.isNotBlank() } ?: return null
        val extension = when {
            url.contains(".webp", ignoreCase = true) -> "webp"
            url.contains(".png", ignoreCase = true) -> "png"
            else -> "jpg"
        }
        val mime = when (extension) {
            "webp" -> "image/webp"
            "png" -> "image/png"
            else -> "image/jpeg"
        }
        return DownloadSidecarChoice(url = url, mimeType = mime, extension = extension)
    }

    internal fun subtitleExtension(mime: String): String {
        val lower = mime.lowercase()
        return when {
            "vtt" in lower -> "vtt"
            "ttml" in lower || "xml" in lower -> "ttml"
            "srv3" in lower || "3gpp" in lower -> "srv3"
            "srt" in lower -> "srt"
            else -> "vtt"
        }
    }

    internal fun mediaChoice(videoId: String, format: Format): DownloadMediaChoice {
        val durationSec = if (format.approxDurationMs > 0) format.approxDurationMs / 1000L else 0L
        return DownloadMediaChoice(
            format = format,
            expectedBytes = format.requestPlan?.resourceLength?.takeIf { it > 0 }
                ?: DownloadBitrate.contentLengthFromUrl(format.url),
            estimatedBytes = DownloadBitrate.expectedBytes(format, durationSec),
            resourceIdentity = DownloadResourceIdentity.of(videoId, format),
            audioTrackKey = AudioTrackIdentity.key(format).takeIf { it.isNotBlank() },
        )
    }

    private fun codecUnavailable() = fail(
        DownloadUnavailableReason.CODEC_NOT_ENABLED,
        "selected codec is not on the download whitelist",
    )

    private fun ambiguousAudio() = fail(
        DownloadUnavailableReason.AUDIO_TRACK_AMBIGUOUS,
        "audio track is ambiguous; choose original or a specific track",
    )

    private fun unavailableAudio(track: String?) = fail(
        DownloadUnavailableReason.AUDIO_LANGUAGE_UNAVAILABLE,
        "audio track $track is unavailable",
    )

    private fun fail(reason: DownloadUnavailableReason, message: String) =
        DownloadSelection.Failed(reason, message)
}
