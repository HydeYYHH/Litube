package com.hhst.youtubelite.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import androidx.annotation.WorkerThread
import androidx.core.net.toUri
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.asImage
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.serviceLoaderEnabled
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import com.hhst.youtubelite.diagnostics.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Cache
import okhttp3.CacheControl
import com.hhst.youtubelite.data.media.MediaSession
import okhttp3.OkHttpClient
import okhttp3.Request

object YoutubeThumbnail {
    private val networkCache by lazy { Cache(File(context.cacheDir, "thumbnail-http"), 64L * 1024 * 1024) }
    @Volatile private var sharedClient: OkHttpClient? = null
    private val http by lazy { thumbnailHttpClient(sharedClient, networkCache) }

    /** Shares compatible warmed connections while retaining thumbnail cache and request policy. */
    internal fun bindSharedClient(client: OkHttpClient) {
        sharedClient = client
    }
    const val HOST = "i.ytimg.com"
    private const val CACHE_BYTES = 24 * 1024 * 1024
    private const val MAX_DOWNLOAD_BYTES = 4 * 1024 * 1024

    private val cache = MemoryCache.Builder().maxSizeBytes(CACHE_BYTES.toLong())
        // Clearing memory must also drop entries still owned by visible views.
        .weakReferencesEnabled(false).build()
    private lateinit var context: Context
    private val imageLoader by lazy {
        ImageLoader.Builder(context).memoryCache(cache).diskCache(null)
            // Only bounded ByteArrays enter Coil. Never discover another network fetcher.
            .serviceLoaderEnabled(false).build()
    }

    internal fun initialize(context: Context) {
        this.context = context.applicationContext
        scope.launch {
            val loaded = runCatching {
                val now = System.currentTimeMillis()
                persistedMisses.all.mapNotNull { (k, v) ->
                    val savedAt = v as? Long ?: return@mapNotNull null
                    if (now - savedAt < PERMANENT_MISS_TTL_MS) k to savedAt else null
                }
            }.getOrDefault(emptyList())
            synchronized(requestLock) {
                if (!permanentMissesLoaded) {
                    permanentMissesLoaded = true
                    for ((k, savedAt) in loaded) permanentMisses.putIfAbsent(k, savedAt)
                }
            }
        }
    }

    private data class Key(val url: String, val dimension: Int, val generation: Long, val hardware: Boolean)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requests = ArtworkRequests<Key, Bitmap?>(scope, parallelism = 6, capacity = 64) { key ->
        cached(key.url, key.dimension, key.hardware) ?: load(key.url, key.dimension, key.generation, allowHardware = key.hardware)
    }
    private val requestLock = Any()
    private data class Miss(val retryable: Boolean, val expiresAt: Long)
    private val misses = object : LinkedHashMap<String, Miss>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Miss>) = size > 256
    }
    private val persistedMisses by lazy {
        context.getSharedPreferences("thumbnail-permanent-misses", Context.MODE_PRIVATE)
    }
    private const val PERMANENT_MISS_TTL_MS = 7L * 24 * 60 * 60 * 1000L
    private const val MAX_PERSISTED_MISSES = 512
    private const val PERMANENT_MISS_FLUSH_DEBOUNCE_MS = 3_000L
    private var permanentMissesLoaded = false
    private val permanentMisses = object : LinkedHashMap<String, Long>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>) = size > MAX_PERSISTED_MISSES
    }
    private var permanentMissFlushJob: Job? = null

    /** O(1) url -> largest cached MemoryCache.Key indices so [cachedForDisplay] never scans all keys on the UI thread. */
    internal data class DisplayEntry(val key: MemoryCache.Key, val dimension: Int)
    private val displaySwIndex = ConcurrentHashMap<String, DisplayEntry>()
    private val displayHwIndex = ConcurrentHashMap<String, DisplayEntry>()

    private val generation = MutableStateFlow(0L)
    val version = generation.asStateFlow()
    private val refresh = MutableStateFlow(0L)
    /** Combined monotonic signal for cache clears and process foreground resumes (replaces per-card LifecycleObservers). */
    val refreshEpoch = refresh.asStateFlow()

    fun onAppResumed() {
        refresh.value++
    }

    internal fun recordDisplayEntry(url: String, key: MemoryCache.Key, dimension: Int, hardware: Boolean) {
        val index = if (hardware) displayHwIndex else displaySwIndex
        val existing = index[url]
        if (existing == null || dimension >= existing.dimension || cache[existing.key] == null) {
            index[url] = DisplayEntry(key, dimension)
        }
    }

    private fun useHardware(allowHardware: Boolean): Boolean =
        allowHardware && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    private fun isHardwareBitmap(bitmap: Bitmap): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE

    fun cached(url: String?, maxDim: Int = MAX_DECODE_DIM, allowHardware: Boolean = false): Bitmap? =
        url?.let { (cache[MemoryCache.Key(cacheKey(it, artworkDecodeDimension(maxDim), useHardware(allowHardware)))]?.image as? BitmapImage)?.bitmap }
            ?.takeUnless { it.isRecycled }

    /** O(1) lookup of an already decoded image while another display size is loading. */
    fun cachedForDisplay(url: String?, allowHardware: Boolean = false): Bitmap? = url?.let { target ->
        val allowHw = useHardware(allowHardware)
        fun lookup(index: ConcurrentHashMap<String, DisplayEntry>): Bitmap? {
            val entry = index[target] ?: return null
            val bmp = (cache[entry.key]?.image as? BitmapImage)?.bitmap
            if (bmp == null || bmp.isRecycled) {
                index.remove(target, entry)
                return null
            }
            return bmp
        }
        if (allowHw) lookup(displayHwIndex) ?: lookup(displaySwIndex)
        else lookup(displaySwIndex)
    }

    fun prefetch(url: String?, maxDim: Int, allowHardware: Boolean = true) {
        if (url.isNullOrBlank() || !isAllowed(url) || MediaSession.privateBrowsing()) return
        val dimension = artworkDecodeDimension(maxDim)
        if (cached(url, dimension, allowHardware) != null) return
        scope.launch {
            runCatching { await(url, dimension, allowHardware) }
        }
    }

    fun clearMemory() = synchronized(requestLock) {
        generation.value++
        refresh.value++
        cache.clear()
        displaySwIndex.clear()
        displayHwIndex.clear()
        misses.clear()
        permanentMisses.clear()
        permanentMissFlushJob?.cancel()
        permanentMissFlushJob = null
        requests.clear()
        if (::context.isInitialized) runCatching { persistedMisses.edit().clear().apply() }
    }

    /** Clears encoded HTTP responses, including outstanding cache writes; decoded views remain valid. */
    @WorkerThread
    fun clearNetworkCache() {
        networkCache.evictAll()
    }

    private fun cacheKey(url: String, maxDim: Int, hardware: Boolean = false) =
        if (hardware) "$url@$maxDim:hw" else "$url@$maxDim"

    fun isAllowed(url: String): Boolean {
        val uri = url.toUri()
        return uri.scheme?.equals("https", ignoreCase = true) == true &&
            // dearrow-thumb.ajay.app serves DeArrow community thumbnails only; each extra host is deliberate.
            uri.host in setOf(HOST, "i9.ytimg.com", "yt3.ggpht.com", "yt4.ggpht.com", "yt3.googleusercontent.com",
                "lh3.googleusercontent.com", "dearrow-thumb.ajay.app") &&
            uri.userInfo.isNullOrEmpty() && uri.port in setOf(-1, 443)
    }

    /** Server answers that mean "no image here" — a miss, not a malfunction. */
    private val EXPECTED_MISS_REASONS = setOf("http_204", "http_404")
    private val VIDEO_ID_PATTERN = Regex("[A-Za-z0-9_-]{11}")
    private const val MAX_DECODE_DIM = 1600

    @WorkerThread
    fun fetch(url: String?, maxDim: Int = MAX_DECODE_DIM): Bitmap? =
        try { runBlocking { await(url, maxDim) } }
        catch (_: CancellationException) { null }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); null }

    suspend fun await(url: String?, maxDim: Int = MAX_DECODE_DIM, allowHardware: Boolean = false): Bitmap? {
        if (url.isNullOrBlank() || !isAllowed(url)) return null
        val dimension = artworkDecodeDimension(maxDim)
        val hardware = useHardware(allowHardware)
        cached(url, dimension, hardware)?.let { return it }
        val key = synchronized(requestLock) {
            if (misses[url]?.expiresAt?.let { it > SystemClock.elapsedRealtime() } == true) return null
            if (isPersistedPermanentMiss(url)) return null
            Key(url, dimension, generation.value, hardware)
        }
        return requests.get(key)
    }

    /** Visible images may retry transient failures; permanent misses wait for a new source. */
    fun retryDelayMillis(url: String): Long? = synchronized(requestLock) {
        misses[url]?.takeIf { it.retryable }?.let {
            (it.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
        }
    }

    internal suspend fun load(
        url: String,
        maxDim: Int,
        requestGeneration: Long,
        client: OkHttpClient = http,
        allowHardware: Boolean = false,
    ): Bitmap? {
        val hardware = useHardware(allowHardware)
        val diagnostic = DiagnosticContext(videoId = url.toUri().pathSegments.getOrNull(1)?.takeIf(VIDEO_ID_PATTERN::matches))
        AppLog.detail(AppLog.Category.GALLERY, "thumbnail.start", DiagnosticRedaction.resource(url), diagnostic)
        var reason = "unknown"
        var success = false
        var mayRetry = false
        return try {
            repeat(2) { attempt ->
                var retryable = false
                val request = Request.Builder().url(url).apply {
                    if (MediaSession.privateBrowsing()) cacheControl(CacheControl.Builder().noStore().build())
                    else if (attempt > 0) cacheControl(CacheControl.FORCE_NETWORK)
                    else cacheControl(CacheControl.Builder().maxStale(7, TimeUnit.DAYS).build())
                }.build()
                val call = client.newCall(DiagnosticNetwork.tag(request, diagnostic))
                var completed = false
                try {
                    val bytes = call.readCancellable { conn ->
                        reason = "http_${conn.code}"
                        retryable = conn.code == 408 || conn.code == 429 || conn.code in 500..599
                        mayRetry = retryable
                        if (conn.code != 200) { conn.close(); return@readCancellable null }
                        val declared = conn.header("Content-Length")?.toLongOrNull() ?: -1
                        reason = "body_limit"
                        if (declared > MAX_DOWNLOAD_BYTES) { conn.close(); return@readCancellable null }
                        val downloaded = conn.body?.byteStream()?.use { readBounded(it, MAX_DOWNLOAD_BYTES) }
                        // Complete/abort the HTTP cache writer before the failure is published.
                        if (downloaded == null) conn.close() else completed = true
                        downloaded
                    }
                    val image = if (bytes != null) {
                        reason = "decode_failed"
                        decode(bytes, maxDim, hardware)?.also {
                            synchronized(requestLock) {
                                if (generation.value == requestGeneration) {
                                    val memKey = MemoryCache.Key(cacheKey(url, maxDim, hardware))
                                    cache[memKey] = MemoryCache.Value(it.asImage())
                                    recordDisplayEntry(url, memKey, maxDim, hardware)
                                }
                            }
                            success = true
                        }
                    } else null
                    if (image != null) return image
                } catch (failure: IOException) {
                    reason = "transport_failed"
                    retryable = true
                    mayRetry = true
                    if (attempt == 1) AppLog.event(AppLog.Category.GALLERY, "thumbnail.failed",
                        mapOf("reason" to reason), failure, context = diagnostic)
                } finally { if (!completed) call.cancel() }
                if (!retryable || attempt == 1) return null
                delay(250)
            }
            null
        } catch (cancelled: CancellationException) {
            reason = "cancelled"
            throw cancelled
        } catch (failure: Exception) {
            reason = "transport_failed"
            AppLog.event(AppLog.Category.GALLERY, "thumbnail.failed", mapOf("reason" to reason), failure, context = diagnostic)
            null
        } finally {
            synchronized(requestLock) {
                if (generation.value == requestGeneration && reason != "cancelled") {
                    if (success) misses.remove(url)
                    else {
                        misses[url] = Miss(mayRetry, SystemClock.elapsedRealtime() + if (mayRetry) 5_000L else 60_000L)
                        if (!mayRetry && reason in EXPECTED_MISS_REASONS && !MediaSession.privateBrowsing()) {
                            recordPersistedPermanentMiss(url)
                        }
                    }
                }
            }
            if (success) AppLog.detail(AppLog.Category.GALLERY, "thumbnail.end", mapOf("outcome" to "SUCCESS"), diagnostic)
            else AppLog.event(AppLog.Category.GALLERY, "thumbnail.end", mapOf("outcome" to "FAILURE", "reason" to reason),
                critical = reason != "cancelled" && reason !in EXPECTED_MISS_REASONS, context = diagnostic)
            AppLog.endContext(diagnostic)
        }
    }

    private fun isPersistedPermanentMiss(url: String): Boolean {
        if (!permanentMissesLoaded) return false
        val savedAt = permanentMisses[url] ?: return false
        if (System.currentTimeMillis() - savedAt < PERMANENT_MISS_TTL_MS) return true
        permanentMisses.remove(url)
        return false
    }

    private fun recordPersistedPermanentMiss(url: String) {
        if (!::context.isInitialized) return
        permanentMissesLoaded = true
        permanentMisses[url] = System.currentTimeMillis()
        permanentMissFlushJob?.cancel()
        permanentMissFlushJob = scope.launch {
            delay(PERMANENT_MISS_FLUSH_DEBOUNCE_MS)
            val snapshot = synchronized(requestLock) { LinkedHashMap(permanentMisses) }
            runCatching {
                val editor = persistedMisses.edit().clear()
                snapshot.forEach { (k, v) -> editor.putLong(k, v) }
                editor.apply()
            }
        }
    }

    internal suspend fun decode(bytes: ByteArray, maxDim: Int, allowHardware: Boolean = false): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        val target = minOf(largest, maxDim.coerceIn(64, MAX_DECODE_DIM))
        val hardware = useHardware(allowHardware)
        val result = imageLoader.execute(ImageRequest.Builder(context)
            .data(bytes).size(target, target).scale(Scale.FIT).precision(Precision.EXACT)
            .allowHardware(hardware)
            // Publish only under requestLock after checking the cache-clear generation.
            .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED)
            .build())
        return (result as? SuccessResult)?.image?.toBitmap()?.apply {
            if (!isHardwareBitmap(this)) density = Bitmap.DENSITY_NONE
        }
    }

    internal fun readBounded(stream: InputStream, max: Int): ByteArray? {
        val out = ByteArrayOutputStream(minOf(max, 64 * 1024))
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > max) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
