@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.music.playback

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.downloader.net.DownloadBitrate
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.extractor.Extractor
import com.hhst.youtubelite.extractor.Format
import com.hhst.youtubelite.extractor.PlaybackDemand
import com.hhst.youtubelite.player.datasource.PlayerDataSource
import com.hhst.youtubelite.player.datasource.PrefetchDeadline
import com.hhst.youtubelite.player.datasource.StreamSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/**
 * Lightly prewarms the next queued music track before the current song ends: reuses the
 * playback owner's demand so the next play shares its extraction, and on unmetered networks
 * caches at most [MAX_HEAD_BYTES] of audio head into the shared playback cache.
 */
class MusicNextTrackPrewarmer(
    private val extractor: Extractor,
    private val dataSources: PlayerDataSource,
    private val isMetered: () -> Boolean,
    private val privateBrowsing: () -> Boolean = MediaSession::privateBrowsing,
    private val sessionGeneration: () -> Long = { MediaSession.snapshot().generation },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val isDataSaver: () -> Boolean = { false },
) {
    constructor(
        context: Context,
        extractor: Extractor,
        dataSources: PlayerDataSource,
        prefs: ExtensionManager,
    ) : this(
        extractor = extractor,
        dataSources = dataSources,
        isMetered = meteredProvider(context),
        isDataSaver = { prefs.isEnabled(PreferenceKeys.DATA_SAVER) },
    )

    private data class PreparationKey(val videoId: String, val generation: Long,
        val demand: PlaybackDemand, val audioBitrate: Int?)
    private val lock = Any()
    private var active: PreparationKey? = null
    private var job: Job? = null

    fun prewarm(videoId: String?, demand: PlaybackDemand, preferredAudioBitrate: Int? = null) {
        if (videoId.isNullOrBlank() || privateBrowsing() || isDataSaver()) return
        val key = PreparationKey(videoId, sessionGeneration(), demand, preferredAudioBitrate)
        synchronized(lock) {
            if (active == key) return
            job?.cancel()
            active = key
            job = scope.launch {
                runPrewarm(key)
            }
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
            if (privateBrowsing() || isDataSaver() || sessionGeneration() != key.generation || isMetered()) return
            val audio = selectAudioFormat(stream.formats, key.demand, key.audioBitrate) ?: return
            val length = computeHeadBytes(audio)
            if (length <= 0) return
            runInterruptible {
                val source = dataSources.formats(listOf(audio), dash = true).createDataSource()
                if (source !is CacheDataSource) {
                    runCatching { source.close() }
                    return@runInterruptible
                }
                val deadline = SystemClock.elapsedRealtime() + HEAD_DEADLINE_MS
                try {
                    val spec = DataSpec.Builder().setUri(audio.url).setPosition(0).setLength(length)
                        .setCustomData(PrefetchDeadline(deadline)).build()
                    CacheWriter(source, spec, ByteArray(16 * 1024)) { _, _, _ ->
                        if (privateBrowsing() || isDataSaver() || sessionGeneration() != key.generation || SystemClock.elapsedRealtime() >= deadline) {
                            throw CancellationException("Music prewarm cancelled")
                        }
                    }.cache()
                } finally {
                    runCatching { source.close() }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Speculative only; playback extracts and streams normally on miss.
        }
    }

    companion object {
        const val MAX_HEAD_BYTES = 128L * 1024L
        const val LEAD_WINDOW_MS = 15_000L
        private const val HEAD_DEADLINE_MS = 2_000L

        internal fun meteredProvider(context: Context): () -> Boolean {
            val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            return { runCatching { cm?.isActiveNetworkMetered == true }.getOrDefault(false) }
        }

        internal fun selectAudioFormat(formats: List<Format>, demand: PlaybackDemand,
            preferredAudioBitrate: Int?): Format? {
            // Audio-only playback can select a progressive track; don't warm a different ranged
            // track just because it is cacheable. Video mode uses MediaSourceResolver.adaptive's pool.
            val pool = if (demand.audioOnly) formats else formats.filter { it.hasDashRanges }
            val trackKey = demand.audioTrack?.let { "id:$it" }
            val selected = StreamSelection.selectAudioBitrate(
                StreamSelection.directAudioFormats(pool, trackKey), preferredAudioBitrate)
            return selected?.takeIf { it.hasDashRanges && it.requestPlan != null }
        }

        internal fun computeHeadBytes(format: Format): Long {
            val initAndIndex = (maxOf(format.initEnd, format.indexEnd) + 1).coerceAtLeast(0).toLong()
            val target = (initAndIndex + 64L * 1024L).coerceAtMost(MAX_HEAD_BYTES)
            val total = format.requestPlan?.resourceLength?.takeIf { it > 0 }
                ?: DownloadBitrate.queryParam(format.url, "clen")?.toLongOrNull()
                ?: -1L
            return if (total > 0) minOf(target, total) else target
        }
    }
}
