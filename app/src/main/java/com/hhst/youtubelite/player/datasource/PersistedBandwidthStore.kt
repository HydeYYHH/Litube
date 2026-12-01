@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.player.datasource

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.hhst.youtubelite.extension.PrefStore

/** Persists per-network-class bitrate estimates across cold starts off the main thread. */
class PersistedBandwidthStore(
    private val store: PrefStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile private var lastPersistMs = 0L

    fun loadWifiEstimate(): Long? = loadEstimate(KEY_WIFI)
    fun loadCellularEstimate(): Long? = loadEstimate(KEY_CELLULAR)

    private fun loadEstimate(key: String): Long? {
        val raw = store.getLong(key, -1L)
        return raw.takeIf { it in MIN_ESTIMATE_BPS..MAX_ESTIMATE_BPS }
    }

    internal fun record(metered: Boolean, bytesTransferred: Long, bitrateEstimate: Long) {
        if (bytesTransferred < MIN_SAMPLE_BYTES) return
        if (bitrateEstimate !in MIN_ESTIMATE_BPS..MAX_ESTIMATE_BPS) return
        val now = clock()
        if (now - lastPersistMs < PERSIST_INTERVAL_MS) return
        lastPersistMs = now
        val key = if (metered) KEY_CELLULAR else KEY_WIFI
        val previous = loadEstimate(key)
        val smoothed = if (previous == null) bitrateEstimate
        else ((previous * 0.4) + (bitrateEstimate * 0.6)).toLong().coerceIn(MIN_ESTIMATE_BPS, MAX_ESTIMATE_BPS)
        store.putLong(key, smoothed)
    }

    fun createMeter(context: Context): DefaultBandwidthMeter {
        val app = context.applicationContext
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val builder = DefaultBandwidthMeter.Builder(app)
        loadWifiEstimate()?.let { wifi ->
            // Cap cold-start seed conservatively so a slow new Wi-Fi doesn't start on 4K.
            val seed = minOf(wifi, MAX_INITIAL_SEED_BPS)
            builder.setInitialBitrateEstimate(C.NETWORK_TYPE_WIFI, seed)
            builder.setInitialBitrateEstimate(C.NETWORK_TYPE_ETHERNET, seed)
        }
        loadCellularEstimate()?.let { cell ->
            val seed = minOf(cell, MAX_INITIAL_SEED_BPS)
            builder.setInitialBitrateEstimate(C.NETWORK_TYPE_5G_SA, seed)
            builder.setInitialBitrateEstimate(C.NETWORK_TYPE_5G_NSA, seed)
            builder.setInitialBitrateEstimate(C.NETWORK_TYPE_4G, seed)
            builder.setInitialBitrateEstimate(C.NETWORK_TYPE_3G, minOf(seed, 4_000_000L))
        }
        val meter = builder.build()
        val handler = Handler(workerThread.looper)
        meter.addEventListener(handler, BandwidthMeter.EventListener { _, bytesTransferred, bitrateEstimate ->
            val metered = runCatching { connectivity?.isActiveNetworkMetered == true }.getOrDefault(false)
            record(metered, bytesTransferred, bitrateEstimate)
        })
        return meter
    }

    companion object {
        internal const val KEY_WIFI = "perf:bandwidth_wifi_bps"
        internal const val KEY_CELLULAR = "perf:bandwidth_cellular_bps"
        internal const val MIN_ESTIMATE_BPS = 150_000L
        internal const val MAX_ESTIMATE_BPS = 100_000_000L
        internal const val MAX_INITIAL_SEED_BPS = 15_000_000L
        internal const val MIN_SAMPLE_BYTES = 64L * 1024L
        internal const val PERSIST_INTERVAL_MS = 30_000L

        private val workerThread by lazy {
            HandlerThread("bandwidth-persist").apply { isDaemon = true; start() }
        }
    }
}
