@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.player.engine

import android.content.Context
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.util.UnstableApi
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.extractor.Extractor
import com.hhst.youtubelite.extractor.Format
import com.hhst.youtubelite.extractor.PlaybackDemand
import com.hhst.youtubelite.music.playback.MusicNextTrackPrewarmer
import com.hhst.youtubelite.player.datasource.CodecCapabilities
import com.hhst.youtubelite.player.datasource.PlayerDataSource
import com.hhst.youtubelite.player.datasource.StreamSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Tail-of-video prewarmer (queue, playlist, autoplay next): always prefetches extraction/stream metadata
 * under the exact playback demand (unless private browsing); on unmetered networks with Data Saver off,
 * prewarms DASH init + sidx + first media chunk (<= 256 KiB video + <= 64 KiB audio) into SimpleCache.
 */
class WatchNextVideoPrewarmer(
    private val extractor: Extractor,
    private val prewarmHeads: (List<Format>) -> Unit,
    private val isMetered: () -> Boolean,
    private val isDataSaver: () -> Boolean,
    private val privateBrowsing: () -> Boolean = MediaSession::privateBrowsing,
    private val sessionGeneration: () -> Long = { MediaSession.snapshot().generation },
    private val isDecodable: (Format) -> Boolean = CodecCapabilities::isDecodable,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    constructor(
        context: Context,
        extractor: Extractor,
        dataSources: PlayerDataSource,
        prefs: ExtensionManager,
    ) : this(
        extractor = extractor,
        prewarmHeads = dataSources::prewarmDashHeads,
        isMetered = MusicNextTrackPrewarmer.meteredProvider(context),
        isDataSaver = { prefs.isEnabled(PreferenceKeys.DATA_SAVER) },
    )

    private data class PreparationKey(
        val videoId: String,
        val generation: Long,
        val demand: PlaybackDemand,
        val preferredQuality: String?,
        val preferredAudioBitrate: Int?,
    )

    private val lock = Any()
    private var active: PreparationKey? = null
    private var job: Job? = null

    fun prewarm(
        videoId: String?,
        demand: PlaybackDemand,
        preferredQuality: String? = null,
        preferredAudioBitrate: Int? = null,
    ) {
        if (videoId.isNullOrBlank() || privateBrowsing() || isDataSaver()) return
        val key = PreparationKey(videoId, sessionGeneration(), demand, preferredQuality, preferredAudioBitrate)
        synchronized(lock) {
            if (active == key) return
            job?.cancel()
            active = key
            job = scope.launch { runPrewarm(key) }
        }
    }

    fun cancel() = synchronized(lock) {
        job?.cancel()
        job = null
        active = null
    }

    private suspend fun runPrewarm(key: PreparationKey) {
        try {
            if (privateBrowsing() || isDataSaver() || sessionGeneration() != key.generation) return
            val preparation = extractor.prefetch(key.videoId, key.demand)
            val stream = try {
                preparation.extraction.stream.await()
            } finally {
                preparation.cancel()
            }
            val isLiveStream = (!stream.dashUrl.isNullOrBlank() || !stream.hlsUrl.isNullOrBlank()) &&
                stream.formats.none { it.hasDashRanges }
            if (privateBrowsing() || sessionGeneration() != key.generation || isLiveStream) return
            // Metered cellular with Data Saver OFF keeps light metadata extraction above, but skips media head bytes.
            if (isMetered() || isDataSaver()) return
            val candidates = selectPrewarmFormats(
                formats = stream.formats,
                demand = key.demand,
                preferredQuality = key.preferredQuality,
                preferredAudioBitrate = key.preferredAudioBitrate,
                isDecodable = isDecodable,
            )
            if (candidates.isNotEmpty()) {
                prewarmHeads(candidates)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Speculative only; playback extracts and streams normally on miss.
        }
    }

    companion object {
        const val LEAD_WINDOW_MS = 15_000L
        const val MIN_DURATION_MS = 20_000L
        private const val DEFAULT_AUTO_PREWARM_HEIGHT = 1080

        internal fun selectPrewarmFormats(
            formats: List<Format>,
            demand: PlaybackDemand,
            preferredQuality: String?,
            preferredAudioBitrate: Int?,
            isDecodable: (Format) -> Boolean = CodecCapabilities::isDecodable,
        ): List<Format> {
            val dashPool = formats.filter { it.hasDashRanges && it.requestPlan != null }
            if (dashPool.isEmpty()) return emptyList()
            val trackKey = demand.audioTrack?.let { "id:$it" }
            val audio = StreamSelection.selectAudioBitrate(
                StreamSelection.directAudioFormats(dashPool, trackKey),
                preferredAudioBitrate,
            )
            val video = if (demand.audioOnly) null else {
                val quality = preferredQuality ?: (demand.height.takeIf { it > 0 } ?: DEFAULT_AUTO_PREWARM_HEIGHT).let { "${it}p" }
                val playableVideos = dashPool.filter { it.videoOnly && isDecodable(it) }
                StreamSelection.selectVideo(playableVideos, quality)
            }
            return listOfNotNull(video, audio)
        }
    }
}
