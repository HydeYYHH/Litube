package com.hhst.youtubelite.player.datasource

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleExtractor

/** Publishes caption tracks without eagerly fetching a sidecar HTTP response. */
@OptIn(UnstableApi::class)
internal object LazySubtitleSourceFactory {
    // Media3 keeps enableLazyLoadingWithSingleTrack package-private even though DefaultMediaSourceFactory delegates to it.
    private val enableLazySingleTrack by lazy {
        ProgressiveMediaSource.Factory::class.java
            .getDeclaredMethod("enableLazyLoadingWithSingleTrack", Int::class.javaPrimitiveType, Format::class.java)
            .apply { isAccessible = true }
    }

    fun create(transport: DataSource.Factory, format: Format, uri: Uri): MediaSource {
        val parsers = DefaultSubtitleParserFactory()
        require(parsers.supportsFormat(format)) { "Unsupported subtitle format" }
        val cueFormat = format.buildUpon()
            .setSampleMimeType(MimeTypes.APPLICATION_MEDIA3_CUES)
            .setCodecs(format.sampleMimeType)
            .setCueReplacementBehavior(parsers.getCueReplacementBehavior(format))
            .build()
        val factory = ProgressiveMediaSource.Factory(transport, ExtractorsFactory {
            arrayOf<Extractor>(SubtitleExtractor(parsers.create(format), null))
        })
        enableLazySingleTrack.invoke(factory, SubtitleExtractor.TRACK_ID, cueFormat)
        return factory
            .setLoadOnlySelectedTracks(true)
            // A denied caption must reach the engine's caption-only recovery immediately.
            .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy(0) {
                override fun getRetryDelayMsFor(error: LoadErrorInfo): Long = C.TIME_UNSET
            })
            .createMediaSource(MediaItem.fromUri(uri))
    }
}
