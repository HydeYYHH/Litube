@file:OptIn(UnstableApi::class)
package com.hhst.youtubelite.player.datasource

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi

import androidx.annotation.VisibleForTesting
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.CodecSpecificDataUtil
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.hhst.youtubelite.extractor.Format
import androidx.media3.common.Format as MediaFormat
import android.media.MediaFormat as PlatformFormat

object CodecCapabilities {
    internal class Decoder(val hardware: Boolean, val supports: (Format) -> Boolean)

    private val cache = HashMap<String, List<Decoder>?>()
    private var testDecoders: Map<String, List<Decoder>?>? = null

    /** Pre-populates MediaCodecInfo cache off the main thread so first playback selection has 0 IPC stall. */
    fun warm() {
        listOf(
            MimeTypes.VIDEO_H264,
            MimeTypes.VIDEO_VP9,
            MimeTypes.VIDEO_AV1,
            MimeTypes.AUDIO_AAC,
            MimeTypes.AUDIO_OPUS,
        ).forEach(::decoders)
    }

    fun isDecodable(format: Format): Boolean {
        if (format.audioOnly) return audioMime(format)?.let(::decoders)?.any { decoder ->
            runCatching { decoder.supports(format) }.getOrDefault(false)
        } == true
        val mime = videoMime(format)
        val av1 = mime == MimeTypes.VIDEO_AV1
        val decoders = mime?.let(::decoders)
            ?: return !av1
        if (format.width <= 0 || format.height <= 0) return !av1 && decoders.isNotEmpty()
        return decoders.any { decoder ->
            runCatching { decoder.supports(format) }.getOrDefault(false)
        }
    }

    fun isHardwareDecodable(format: Format): Boolean {
        if (format.audioOnly) return audioMime(format)?.let(::decoders)?.any { decoder ->
            decoder.hardware && runCatching { decoder.supports(format) }.getOrDefault(false)
        } == true
        val mime = videoMime(format) ?: return false
        val decoders = decoders(mime) ?: return false
        if (format.width <= 0 || format.height <= 0) return decoders.any { it.hardware }
        return decoders.any { decoder ->
            decoder.hardware && runCatching { decoder.supports(format) }.getOrDefault(false)
        }
    }

    private fun videoMime(format: Format): String? {
        val codec = format.codec?.lowercase()
        return MimeTypes.getVideoMediaMimeType(codec) ?: when {
            codec?.startsWith("av1") == true -> MimeTypes.VIDEO_AV1
            codec?.startsWith("h264") == true -> MimeTypes.VIDEO_H264
            codec?.startsWith("h265") == true || codec?.startsWith("hevc") == true -> MimeTypes.VIDEO_H265
            else -> null
        }
    }

    private fun audioMime(format: Format): String? =
        MimeTypes.getAudioMediaMimeType(format.codec)
            ?: format.mimeType.substringBefore(';').trim().takeIf {
                MimeTypes.isAudio(it) && it !in setOf("audio/mp4", "audio/webm")
            }

    internal fun audioDecoderFormat(source: Format, mime: String): MediaFormat =
        MediaFormat.Builder().setSampleMimeType(mime).setCodecs(source.codec).apply {
            if (source.sampleRate > 0) setSampleRate(source.sampleRate)
            if (source.audioChannels > 0) setChannelCount(source.audioChannels)
        }.build()

    @Synchronized
    private fun decoders(mime: String): List<Decoder>? {
        testDecoders?.let { return it[mime] }
        if (cache.containsKey(mime)) return cache[mime]
        val result = runCatching {
            MediaCodecUtil.getDecoderInfos(mime, false, false).map { info ->
                Decoder(info.hardwareAccelerated) { source ->
                    val format = if (source.audioOnly) audioDecoderFormat(source, mime) else
                        MediaFormat.Builder().setSampleMimeType(mime).setCodecs(source.codec)
                        .setWidth(source.width).setHeight(source.height)
                        .setFrameRate(source.fps.takeIf { it > 0 }?.toFloat() ?: MediaFormat.NO_VALUE.toFloat())
                        .build()
                    val platform = if (source.audioOnly) PlatformFormat().apply {
                        setString(PlatformFormat.KEY_MIME, info.codecMimeType)
                        if (source.sampleRate > 0) setInteger(PlatformFormat.KEY_SAMPLE_RATE, source.sampleRate)
                        if (source.audioChannels > 0) setInteger(PlatformFormat.KEY_CHANNEL_COUNT, source.audioChannels)
                    } else PlatformFormat.createVideoFormat(mime, source.width, source.height).apply {
                        if (source.fps > 0) setFloat(PlatformFormat.KEY_FRAME_RATE, source.fps.toFloat())
                    }
                    CodecSpecificDataUtil.getCodecProfileAndLevel(format)?.let { profile ->
                        platform.setInteger(PlatformFormat.KEY_PROFILE, profile.first)
                        platform.setInteger(PlatformFormat.KEY_LEVEL, profile.second)
                    }
                    info.capabilities?.isFormatSupported(platform) == true
                }
            }
        }.getOrNull()
        cache[mime] = result
        return result
    }

    @VisibleForTesting
    @Synchronized
    internal fun setDecodersForTest(decoders: Map<String, List<Decoder>?>) {
        testDecoders = decoders
    }

    @VisibleForTesting
    @Synchronized
    fun resetForTest() {
        cache.clear()
        testDecoders = null
    }
}
