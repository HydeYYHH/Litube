@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.player.datasource

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.hls.DefaultHlsDataSourceFactory
import androidx.media3.exoplayer.hls.HlsDataSourceFactory
import com.hhst.youtubelite.core.Constants
import com.hhst.youtubelite.core.NetworkPreconnector
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.diagnostics.DiagnosticContext
import com.hhst.youtubelite.diagnostics.DiagnosticDataSource
import com.hhst.youtubelite.extractor.Format
import com.hhst.youtubelite.extractor.MediaRequestPlan
import com.hhst.youtubelite.extractor.YoutubeMediaRequests
import com.hhst.youtubelite.extractor.hexString
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.net.URI
import okhttp3.OkHttpClient
import java.util.concurrent.Executors

/** Shared plan execution with independent Media3 byte cache and live connections. */
class PlayerDataSource private constructor(
    val ytDash: DataSource.Factory,
    val ytProgressive: DataSource.Factory,
    /** UNCACHED: live streams must not write into (or replay from) the VOD LRU under the same cache key. */
    val ytLiveProgressive: DataSource.Factory,
    val live: DataSource.Factory,
    private val manifestFactory: ((MediaRequestPlan?) -> DataSource.Factory)? = null,
    private val formatFactory: ((List<Format>, Boolean, Boolean, (() -> Unit)?) -> DataSource.Factory)? = null,
    private val hlsFactory: ((MediaRequestPlan) -> HlsDataSourceFactory)? = null,
    private val hlsMediaFactory: ((MediaRequestPlan) -> CacheDataSource)? = null,
    private val headPrewarmer: ((List<Format>) -> Unit)? = null,
    private val urlPreconnector: ((String) -> Unit)? = null,
) {
    private constructor(
        ytDash: DataSource.Factory,
        ytProgressive: DataSource.Factory,
        ytLiveProgressive: DataSource.Factory,
        live: DataSource.Factory,
        manifestFactory: ((MediaRequestPlan?) -> DataSource.Factory)?,
        formatFactory: ((List<Format>, Boolean, Boolean, (() -> Unit)?) -> DataSource.Factory)?,
        hlsFactory: ((MediaRequestPlan) -> HlsDataSourceFactory)?,
        hlsMediaFactory: ((MediaRequestPlan) -> CacheDataSource)?,
    ) : this(ytDash, ytProgressive, ytLiveProgressive, live, manifestFactory, formatFactory, hlsFactory, hlsMediaFactory, null, null)
    internal fun prewarmDashHeads(formats: List<Format>) {
        headPrewarmer?.invoke(formats)
    }

    internal fun preconnectUrl(url: String) {
        urlPreconnector?.invoke(url)
    }

    fun withDiagnostics(context: DiagnosticContext): PlayerDataSource {
        fun scoped(factory: DataSource.Factory) = DataSource.Factory { DiagnosticDataSource(factory.createDataSource(), context) }
        return PlayerDataSource(scoped(ytDash), scoped(ytProgressive), scoped(ytLiveProgressive), scoped(live),
            manifestFactory = { scoped(manifest(it)) },
            formatFactory = { formats, dash, cached, slow -> scoped(this.formats(formats, dash, cached, slow)) },
            hlsFactory = { plan -> val original = vodHls(plan); HlsDataSourceFactory { type ->
                DiagnosticDataSource(original.createDataSource(type), context, type)
            } },
            hlsMediaFactory = { plan -> requireNotNull(vodHlsMedia(plan)) },
            headPrewarmer = headPrewarmer,
            urlPreconnector = urlPreconnector)
    }
    fun manifest(plan: MediaRequestPlan?): DataSource.Factory =
        if (plan != null) manifestFactory?.invoke(plan) ?: live else live
    fun formats(formats: List<Format>, dash: Boolean = true, cached: Boolean = true,
                onSlowInitialRead: (() -> Unit)? = null): DataSource.Factory =
        formatFactory?.invoke(formats, dash, cached, onSlowInitialRead) ?: if (dash) ytDash else if (cached) ytProgressive else ytLiveProgressive

    fun withSlowInitialRead(listener: () -> Unit): PlayerDataSource = PlayerDataSource(
        ytDash, ytProgressive, ytLiveProgressive, live,
        manifestFactory = { manifest(it) },
        formatFactory = { formats, dash, cached, slow -> this.formats(formats, dash, cached, slow ?: listener) },
        hlsFactory = { vodHls(it) }, hlsMediaFactory = { requireNotNull(vodHlsMedia(it)) },
        headPrewarmer = headPrewarmer,
        urlPreconnector = urlPreconnector,
    )
    fun vodHls(plan: MediaRequestPlan?): HlsDataSourceFactory =
        if (plan != null) hlsFactory?.invoke(plan) ?: DefaultHlsDataSourceFactory(live)
        else DefaultHlsDataSourceFactory(live)

    /** Cache-backed source for [plan]'s HLS stream, built by the same factory playback reads through so prefetched heads key exactly as playback's `hls:v1:` keys; null without an HLS media factory. */
    fun vodHlsMedia(plan: MediaRequestPlan?): CacheDataSource? = plan?.let { hlsMediaFactory?.invoke(it) }
    companion object {
        private const val CACHE_DIR = "player"
        private const val CACHE_BYTES = 512L * 1024 * 1024
        private const val CACHE_SINK_FRAGMENT_BYTES = 2L * 1024 * 1024
        private const val PREWARM_FIRST_VIDEO_BYTES = 256 * 1024
        private const val PREWARM_FIRST_AUDIO_BYTES = 64 * 1024
        const val PROGRESSIVE_LOAD_INTERVAL_BYTES = 128 * 1024

        @Volatile
        private var cache: SimpleCache? = null

        @Synchronized
        fun getCache(context: Context): SimpleCache {
            return cache ?: SimpleCache(
                cacheDirectory(context),
                LeastRecentlyUsedCacheEvictor(CACHE_BYTES),
                StandaloneDatabaseProvider(context),
            ).also { cache = it }
        }

        internal fun cacheDirectory(context: Context): File {
            val directory = File(context.cacheDir, CACHE_DIR)
            val legacy = File(context.noBackupFilesDir, CACHE_DIR)
            if (legacy.isDirectory && !legacy.renameTo(directory)) legacy.deleteRecursively()
            return directory
        }

        /** Builds the cache off the main thread before playback needs it. */
        fun precache(context: Context) {
            getCache(context)
        }

        fun create(
            context: Context,
            http: OkHttpClient,
            plans: YoutubeMediaRequests? = null,
            bandwidthEstimate: (() -> Long)? = null,
            dataSaver: (() -> Boolean)? = null,
        ): PlayerDataSource {
            val ytDashUpstream = youtubeFactory(http, range = true, rn = true, bandwidthEstimate, dataSaver).setMediaRequests(plans)
            val ytProgressiveUpstream = youtubeFactory(http, range = false, rn = true, bandwidthEstimate, dataSaver).setMediaRequests(plans)
            val liveUpstream = youtubeFactory(http, range = false, rn = false).setMediaRequests(plans)
                .setConnectTimeoutMs(30_000)
                .setReadTimeoutMs(45_000)
                .setOpenTimeoutMs(20_000L)

            val ytDash = maybeCache(context, ytDashUpstream)
            val ytProgressive = maybeCache(context, ytProgressiveUpstream)
            val manifests = VodManifestCache()
            val initIndexCache = InitIndexCoalescingDataSource.HeadCache()
            val headExecutor = Executors.newFixedThreadPool(2) { task ->
                Thread(task, "dash-head-prewarm").apply { isDaemon = true }
            }
            val prewarm: (List<Format>) -> Unit = { candidates ->
                val seenHosts = HashSet<String>(2)
                for (format in candidates) {
                    val host = runCatching { URI(format.url).host }.getOrNull()
                    if (!host.isNullOrBlank() && seenHosts.add(host)) {
                        NetworkPreconnector.preconnectHost(http, host)
                    }
                    val eligible = format.hasDashRanges &&
                        format.initStart == 0 &&
                        format.indexStart == format.initEnd + 1 &&
                        format.indexEnd in 1 until InitIndexCoalescingDataSource.MAX_COALESCED_HEAD_BYTES &&
                        format.requestPlan?.let { plans?.isCurrent(it) != false } ?: true
                    if (!eligible) continue
                    val key = YoutubePlaybackCacheKey.of(format)
                    if (initIndexCache.get(key) != null) continue
                    val totalHead = format.indexEnd + 1
                    val saving = dataSaver?.invoke() == true
                    val privateMode = MediaSession.privateBrowsing()
                    val firstSegmentExtra = if (!saving && !privateMode) {
                        if (format.audioOnly) PREWARM_FIRST_AUDIO_BYTES else PREWARM_FIRST_VIDEO_BYTES
                    } else 0
                    val resourceLen = format.requestPlan?.resourceLength?.takeIf { it > 0L } ?: Long.MAX_VALUE
                    val prewarmLen = minOf(resourceLen, totalHead.toLong() + firstSegmentExtra.toLong()).toInt()
                    headExecutor.execute {
                        if (initIndexCache.get(key) != null) return@execute
                        if (format.requestPlan?.let { plans?.isCurrent(it) != false } == false) return@execute
                        val rawUpstream = youtubeFactory(http, range = true, rn = false)
                            .setMediaRequests(plans, format.requestPlan)
                        // Write init + sidx + first segment through SimpleCache so ExoPlayer renders frame 1 from cache without a 2nd CDN RTT.
                        val source = if (firstSegmentExtra > 0) {
                            maybeCache(context, rawUpstream, CacheKeyFactory { key }).createDataSource()
                        } else {
                            rawUpstream.createDataSource()
                        }
                        try {
                            val spec = DataSpec.Builder()
                                .setUri(format.url)
                                .setKey(key)
                                .setPosition(0L)
                                .setLength(prewarmLen.toLong())
                                .setCustomData(PrefetchDeadline(SystemClock.elapsedRealtime() + 3_000L))
                                .build()
                            source.open(spec)
                            val headBytes = ByteArray(totalHead)
                            val scratch = ByteArray(16 * 1024)
                            var readTotal = 0
                            while (readTotal < prewarmLen) {
                                val remaining = prewarmLen - readTotal
                                val n = if (readTotal < totalHead) {
                                    source.read(headBytes, readTotal, minOf(totalHead - readTotal, remaining))
                                } else {
                                    source.read(scratch, 0, minOf(scratch.size, remaining))
                                }
                                if (n == C.RESULT_END_OF_INPUT) break
                                readTotal += n
                            }
                            if (readTotal >= totalHead && (format.requestPlan?.let { plans?.isCurrent(it) != false } ?: true)) {
                                initIndexCache.put(key, headBytes, format.requestPlan?.expiresAtMillis ?: Long.MAX_VALUE)
                            }
                        } catch (_: Throwable) {
                        } finally {
                            runCatching { source.close() }
                        }
                    }
                }
            }
            return PlayerDataSource(
                ytDash = ytDash,
                ytProgressive = ytProgressive,
                ytLiveProgressive = youtubeFactory(http, range = false, rn = true).setMediaRequests(plans).setOpenTimeoutMs(20_000L),
                live = liveUpstream,
                manifestFactory = { plan -> youtubeFactory(http, range = false, rn = false).setMediaRequests(plans, plan).setOpenTimeoutMs(20_000L) },
                formatFactory = { formats, dash, cached, slow ->
                    val byUrl = formats.associateBy { it.url }
                    val httpUpstream = youtubeFactory(http, range = dash, rn = false, bandwidthEstimate, dataSaver).setMediaRequests(plans)
                        .setPlanResolver { url -> byUrl[url]?.requestPlan }
                        .setSlowInitialReadListener(slow.takeIf { dash })
                    val upstream: DataSource.Factory = if (dash && cached) {
                        DataSource.Factory {
                            InitIndexCoalescingDataSource(httpUpstream.createDataSource(), byUrl, initIndexCache, plans)
                        }
                    } else httpUpstream
                    if (!cached) upstream else maybeCache(context, upstream, CacheKeyFactory { spec ->
                        byUrl[spec.uri.toString()]?.let(YoutubePlaybackCacheKey::of)
                            ?: VIDEO_PLAYBACK_CACHE_KEY.buildCacheKey(spec)
                    })
                },
                hlsFactory = { plan ->
                    val upstream = youtubeFactory(http, range = false, rn = false).setMediaRequests(plans, plan)
                    val current = { plans?.isCurrent(plan) != false }
                    val playlist = manifests.factory(plan.session.key, plan.expiresAtMillis, current, upstream)
                    // Hash cache keys so media credentials never enter the disk index; exact signed URL + session identity prove only this segment.
                    val media = hlsMediaCache(context, http, plans, plan)
                    HlsDataSourceFactory { type ->
                        if (type == C.DATA_TYPE_MANIFEST) playlist.createDataSource()
                        else if (type == C.DATA_TYPE_MEDIA || type == C.DATA_TYPE_MEDIA_INITIALIZATION) {
                            SessionCheckedDataSource(media.createDataSource(), plan, current) { plans?.invalidationReason(plan) ?: "unknown" }
                        } else upstream.createDataSource()
                    }
                },
                hlsMediaFactory = { plan ->
                    hlsMediaCache(context, http, plans, plan).createDataSource() as CacheDataSource
                },
                headPrewarmer = prewarm,
                urlPreconnector = { url ->
                    val host = runCatching { URI(url).host }.getOrNull()
                    if (!host.isNullOrBlank()) {
                        NetworkPreconnector.preconnectHost(http, host)
                    }
                },
            )
        }

        private fun youtubeFactory(
            http: OkHttpClient,
            range: Boolean,
            rn: Boolean,
            bandwidthEstimate: (() -> Long)? = null,
            dataSaver: (() -> Boolean)? = null,
        ): YoutubeHttpDataSource.Factory =
            YoutubeHttpDataSource.Factory(http, Constants.userAgent())
                .setConnectTimeoutMs(30_000)
                .setReadTimeoutMs(30_000)
                .setRangeParameterEnabled(range)
                .setRnParameterEnabled(rn)
                .setBandwidthEstimate(bandwidthEstimate)
                .setDataSaver(dataSaver)

        private val sha256 = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

        private fun hlsMediaCache(
            context: Context,
            http: OkHttpClient,
            plans: YoutubeMediaRequests?,
            plan: MediaRequestPlan,
        ): CacheDataSource.Factory {
            val upstream = youtubeFactory(http, range = false, rn = false).setMediaRequests(plans, plan)
            return maybeCache(context, upstream, CacheKeyFactory { spec ->
                val digest = sha256.get()!!.apply { reset() }
                "hls:v1:" + digest.digest("${plan.session.key}:${spec.uri}".toByteArray()).hexString()
            }) as CacheDataSource.Factory
        }

        private fun maybeCache(context: Context, upstream: DataSource.Factory, keys: CacheKeyFactory = VIDEO_PLAYBACK_CACHE_KEY): DataSource.Factory =
            CacheDataSource.Factory()
                .setCache(getCache(context))
                .setUpstreamDataSourceFactory(upstream)
                .setCacheWriteDataSinkFactory(
                    CacheDataSink.Factory()
                        .setCache(getCache(context))
                        .setFragmentSize(CACHE_SINK_FRAGMENT_BYTES),
                )
                .setCacheReadDataSourceFactory(FileDataSource.Factory())
                .setCacheKeyFactory(keys)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        /**
         * Key on stream identity (id + itag + audio xtags + clen): signature refresh reuses
         * cached bytes; different language or clen cannot replay the previous object.
         */
        private val VIDEO_PLAYBACK_CACHE_KEY = CacheKeyFactory { spec ->
            val uri = spec.uri
            if (!uri.path.orEmpty().contains("videoplayback")) {
                spec.key ?: uri.toString()
            } else {
                YoutubePlaybackCacheKey.ofQuery(uri.encodedQuery.orEmpty())
                    ?: run {
                        val b = uri.buildUpon().clearQuery()
                        uri.queryParameterNames.filter { it != "rn" }.sorted().forEach { name ->
                            uri.getQueryParameters(name).forEach { value ->
                                b.appendQueryParameter(name, value)
                            }
                        }
                        b.build().toString()
                    }
            }
        }
    }
}

/** Cached bytes still obey the session fence, including during an open read. */
private class SessionCheckedDataSource(
    private val inner: DataSource,
    private val plan: MediaRequestPlan,
    private val current: () -> Boolean,
    private val invalidationReason: () -> String,
) : DataSource by inner {
    private var nextCheck = 0L
    private var context: DiagnosticContext? = null
    private var reported = false
    override fun open(dataSpec: DataSpec): Long {
        context = dataSpec.customData as? DiagnosticContext
        reported = false
        if (plan.expiresAtMillis <= System.currentTimeMillis()) throw IOException("MEDIA_URL_EXPIRED")
        nextCheck = 0L
        checkSession()
        return inner.open(dataSpec)
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        checkSession()
        return inner.read(buffer, offset, length)
    }
    private fun checkSession() {
        val now = SystemClock.elapsedRealtime()
        if (now >= nextCheck) {
            if (!current()) {
                if (!reported) {
                    reported = true
                    AppLog.event(AppLog.Category.PLAYER,
                        "media_session_invalidated", mapOf("reason" to invalidationReason(), "phase" to "cached_media_read", "client" to plan.client.name),
                        critical = true, context = context)
                }
                throw IOException("MEDIA_SESSION_CHANGED")
            }
            nextCheck = now + 100
        }
    }
}
