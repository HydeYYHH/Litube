package com.hhst.youtubelite.player.datasource

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import com.hhst.youtubelite.diagnostics.DiagnosticContext
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.diagnostics.DiagnosticNetwork
import com.hhst.youtubelite.diagnostics.DiagnosticRedaction
import com.hhst.youtubelite.extractor.MediaRange
import com.hhst.youtubelite.extractor.MediaRequestPlan
import com.hhst.youtubelite.extractor.YoutubeMediaRequests
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Local-only speculative-read budget, carried through cache misses and range reopens. */
internal data class PrefetchDeadline(val elapsedRealtimeMs: Long)

/** Time already spent joining a speculative manifest, charged to the normal open budget. */
internal data class ManifestJoinWait(val elapsedMs: Long, val customData: Any?)

@UnstableApi
class YoutubeHttpDataSource private constructor(
    private val callFactory: Call.Factory,
    private val rangeParameterEnabled: Boolean,
    private val rnParameterEnabled: Boolean,
    private val userAgent: String,
    private val mediaRequests: YoutubeMediaRequests?,
    private val inheritedPlan: MediaRequestPlan?,
    private val planResolver: ((String) -> MediaRequestPlan?)?,
    private val openTimeoutMs: Long,
    private val onSlowInitialRead: (() -> Unit)?,
    private val bandwidthEstimate: (() -> Long)? = null,
    private val dataSaver: (() -> Boolean)? = null,
) : BaseDataSource(true), HttpDataSource {

    private val requestProperties = HttpDataSource.RequestProperties()
    private var dataSpec: DataSpec? = null
    private var response: Response? = null
    private var inputStream: InputStream? = null
    private var opened = false
    private var responseCode = 0
    private var bytesToRead = 0L
    private var bytesRead = 0L
    private var activePlan: MediaRequestPlan? = null
    private var windowRead = 0L
    private var windowLimit = 0L
    private var expectedWindow = -1L
    private var chunkIndex = 0
    private var currentChunkLimit = MediaRequestPlan.DEFAULT_CHUNK_LIMIT
    @Volatile private var activeCall: Call? = null
    @Volatile private var openCancelled = false
    private var effectiveRange = MediaRange.NONE
    private var rangeQueryApplied = false
    /** Complete representation size, excluding query-cropped response windows. */
    var resourceLength: Long = C.LENGTH_UNSET.toLong()
        private set

    override fun getUri(): Uri? =
        response?.request?.url?.toString()?.let(Uri::parse)

    override fun getResponseCode(): Int =
        if (response == null || responseCode <= 0) -1 else responseCode

    override fun getResponseHeaders(): Map<String, List<String>> =
        response?.headers?.toMultimap() ?: emptyMap()

    override fun setRequestProperty(name: String, value: String) {
        requestProperties.set(name, value)
    }

    override fun clearRequestProperty(name: String) {
        requestProperties.remove(name)
    }

    override fun clearAllRequestProperties() {
        requestProperties.clear()
    }

    override fun open(dataSpec: DataSpec): Long {
        openCancelled = false
        this.dataSpec = dataSpec
        bytesRead = 0
        bytesToRead = 0
        windowRead = 0
        expectedWindow = LENGTH_UNSET
        windowLimit = 0
        chunkIndex = 0
        currentChunkLimit = MediaRequestPlan.DEFAULT_CHUNK_LIMIT
        activePlan = planResolver?.invoke(dataSpec.uri.toString()) ?: inheritedPlan ?: mediaRequests?.plan(dataSpec.uri.toString())
        resourceLength = activePlan?.resourceLength?.takeIf { it > 0 } ?: LENGTH_UNSET
        rangeQueryApplied = false
        transferInitializing(dataSpec)

        activePlan?.resourceLength?.takeIf { it > 0 }?.let { total ->
            if (dataSpec.position > total) throw HttpDataSource.HttpDataSourceException(
                DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE), dataSpec,
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
            if (dataSpec.position == total) {
                opened = true
                responseCode = 200
                transferStarted(dataSpec)
                return 0
            }
        }

        val resp = try {
            makeConnection(dataSpec).also { response = it }
        } catch (e: IOException) {
            closeQuietly()
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }

        responseCode = resp.code
        val responseMessage = resp.message

        if (responseCode !in 200..299) {
            val headers = resp.headers.toMultimap()
            if (responseCode == 416) {
                val documentSize = HttpUtil.getDocumentSize(resp.header("Content-Range"))
                if (dataSpec.position == documentSize) {
                    opened = true
                    transferStarted(dataSpec)
                    resp.close()
                    return 0L
                }
            }
            resp.close()
            closeQuietly()
            if (responseCode == 403) {
                Log.w(
                    TAG,
                    "HTTP 403 resource=${DiagnosticRedaction.resource(resp.request.url.toString())} " +
                        "rangeParam=$rangeParameterEnabled rnParam=$rnParameterEnabled " +
                        "pos=${dataSpec.position} len=${dataSpec.length}",
                )
            }
            val cause = if (responseCode == 416) {
                DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            } else null
            val failure = HttpDataSource.InvalidResponseCodeException(
                responseCode, responseMessage, cause, headers, dataSpec, ByteArray(0),
            )
            val readyAt = activePlan?.availableAtNanos ?: 0
            if (responseCode == 403 && readyAt > System.nanoTime()) {
                throw MediaNotReadyException(readyAt, failure)
            }
            throw failure
        }

        activePlan?.let { plan ->
            val window = requireNotNull(mediaRequests).window(resp, plan)
            resourceLength = window.total ?: LENGTH_UNSET
            expectedWindow = window.expectedBytes
            windowLimit = if (effectiveRange == MediaRange.NONE) Long.MAX_VALUE
                else window.expectedBytes.takeIf { it >= 0 } ?: currentChunkLimit
        }

        // A 200 to a Range-header request starts at byte 0, but an `&range=` query already sliced the window; skipping again would drop its first bytes.
        val bytesToSkip = skipBytesOnOpen(
            responseCode,
            dataSpec.position,
            rangeQueryApplied,
        )

        val compressed = "gzip".equals(resp.header("Content-Encoding"), ignoreCase = true)
        if (compressed) {
            expectedWindow = LENGTH_UNSET
            windowLimit = Long.MAX_VALUE
        }
        if (activePlan == null && !compressed && !rangeQueryApplied) {
            resourceLength = HttpUtil.getDocumentSize(resp.header("Content-Range"))
        }
        if (resourceLength < 0 && !compressed && responseCode == 200 && !rangeQueryApplied && resp.header("Content-Range") == null) {
            resourceLength = resp.body?.contentLength() ?: LENGTH_UNSET
        }
        bytesToRead = if (!compressed) {
            if (dataSpec.length != LENGTH_UNSET) dataSpec.length
            else {
                val contentLength = HttpUtil.getContentLength(
                    resp.header("Content-Length"),
                    resp.header("Content-Range"),
                )
                if (contentLength != LENGTH_UNSET) contentLength - bytesToSkip
                else LENGTH_UNSET
            }
        } else dataSpec.length

        // Without a range plan this response is the entire read (never continued in another window); a server may shorten a range at EOF.
        if (activePlan == null && !compressed && dataSpec.length != LENGTH_UNSET) {
            HttpUtil.getContentLength(resp.header("Content-Length"), resp.header("Content-Range"))
                .takeIf { it >= 0 }?.let { count ->
                    bytesToRead = minOf(dataSpec.length, (count - bytesToSkip).coerceAtLeast(0))
                }
        }

        activePlan?.let { plan ->
            mediaRequests?.window(resp, plan)?.total?.let { total ->
                val available = (total - dataSpec.position).coerceAtLeast(0)
                if (dataSpec.length != LENGTH_UNSET) bytesToRead = minOf(dataSpec.length, available)
            }
        }

        // An HLS server may ignore Range and return the whole object; its Content-Length proves EOF. Treating a larger prefetch budget as the response length reopens the segment at EOF and can recache its prefix as the tail.
        if (activePlan?.range == MediaRange.NONE && responseCode == 200 && !rangeQueryApplied &&
            resp.header("Content-Range") == null && !compressed) {
            resp.body?.contentLength()?.takeIf { it >= 0 }?.let { total ->
                val available = (total - dataSpec.position).coerceAtLeast(0)
                bytesToRead = if (dataSpec.length == LENGTH_UNSET) available else minOf(dataSpec.length, available)
                expectedWindow = available
                windowLimit = available
            }
        }

        inputStream = try {
            resp.body?.byteStream()?.let { if (compressed) GZIPInputStream(it) else it }
                ?: throw IOException("Empty response body")
        } catch (e: IOException) {
            closeQuietly()
            throw HttpDataSource.HttpDataSourceException(
                e, dataSpec, PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        if (activePlan != null && effectiveRange != MediaRange.NONE && dataSpec.length == LENGTH_UNSET) {
            val total = activePlan?.resourceLength?.takeIf { it > 0 }
                ?: mediaRequests?.window(resp, requireNotNull(activePlan))?.total
            if (total != null) bytesToRead = total - dataSpec.position
            else if (resp.code == 200 && !rangeQueryApplied) bytesToRead = (resp.body?.contentLength() ?: LENGTH_UNSET).let { if (it < 0) it else it - dataSpec.position }
            else bytesToRead = LENGTH_UNSET
        }

        opened = true
        transferStarted(dataSpec)

        try {
            skipFully(bytesToSkip, dataSpec)
        } catch (e: IOException) {
            closeQuietly()
            if (e is HttpDataSource.HttpDataSourceException) throw e
            throw HttpDataSource.HttpDataSourceException(
                e, dataSpec, PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        return bytesToRead
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        try {
            return readInternal(buffer, offset, length)
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e, dataSpec!!, HttpDataSource.HttpDataSourceException.TYPE_READ,
            )
        }
    }

    override fun close() {
        openCancelled = true
        val reachedEof = opened && (
            (bytesToRead != LENGTH_UNSET && bytesRead >= bytesToRead) ||
            (expectedWindow >= 0L && windowRead >= expectedWindow)
        )
        // Only cancel the OkHttp call mid-stream or mid-open; cancelling a completed response tears down reusable keep-alive connections.
        if (!reachedEof) {
            activeCall?.cancel()
        }
        try {
            inputStream?.close()
        } catch (_: IOException) {
        } finally {
            inputStream = null
            closeQuietly()
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    private fun makeConnection(spec: DataSpec): Response {
        val boundPlan = planResolver?.invoke(spec.uri.toString()) ?: inheritedPlan ?: mediaRequests?.plan(spec.uri.toString())
        if (boundPlan != null) return execute(spec.uri.toString(), spec.httpMethod, spec.position, spec.length,
            spec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP), spec.httpRequestHeaders)
        var url = spec.uri.toString()
        var method = spec.httpMethod
        val allowGzip = spec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)

        var redirectCount = 0
        while (redirectCount++ <= MAX_REDIRECTS) {
            val resp = execute(url, method, spec.position, spec.length, allowGzip,
                spec.httpRequestHeaders)
            val code = resp.code
            val location = resp.header("Location")

            val redirect = when (method) {
                DataSpec.HTTP_METHOD_GET, DataSpec.HTTP_METHOD_HEAD -> code in REDIRECT_CODES
                DataSpec.HTTP_METHOD_POST -> code in REDIRECT_CODES_GET_FALLBACK
                else -> false
            }
            if (!redirect) return resp
            resp.close()
            if (location == null) {
                throw HttpDataSource.HttpDataSourceException(
                    "Null location redirect", spec,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            if (method == DataSpec.HTTP_METHOD_POST) method = DataSpec.HTTP_METHOD_GET
            url = resolveRedirect(url, location) ?: throw HttpDataSource.HttpDataSourceException(
                "Unresolvable redirect location: $location", spec,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        throw HttpDataSource.HttpDataSourceException(
            NoRouteToHostException("Too many redirects: $redirectCount"), spec,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN,
        )
    }

    /** RFC 3986 resolution via OkHttp's `HttpUrl.resolve`, covering the query-only and dot-segment refs googlevideo hands back. */
    private fun resolveRedirect(baseUrl: String, location: String): String? =
        baseUrl.toHttpUrlOrNull()?.resolve(location.trim())?.toString()

    private fun execute(
        url: String,
        method: Int,
        position: Long,
        length: Long,
        allowGzip: Boolean,
        requestParameters: Map<String, String>,
    ): Response {
        if (mediaRequests != null) {
            val plan = planResolver?.invoke(url) ?: inheritedPlan ?: mediaRequests.plan(url)
            if (plan != null) {
                activePlan = plan
                val range = when {
                    rangeParameterEnabled && url.toHttpUrlOrNull()?.encodedPath?.startsWith("/videoplayback") == true -> MediaRange.QUERY
                    plan.range != MediaRange.NONE -> plan.range
                    position > 0 || length >= 0 -> MediaRange.HEADER
                    else -> plan.range
                }
                effectiveRange = range
                rangeQueryApplied = range == MediaRange.QUERY
                val gzipAllowed = range == MediaRange.NONE && plan.range == MediaRange.NONE &&
                    (allowGzip || isManifestUrl(url))
                currentChunkLimit = chunkLimitFor(plan, chunkIndex)
                return executeCall(mediaRequests.build(url, plan, position, length, requestParameters, range,
                    allowGzip = gzipAllowed, chunkLimit = currentChunkLimit))
            }
            val builder = Request.Builder().url(url).header("User-Agent", userAgent)
            requestParameters.filterKeys { it.lowercase() !in setOf("cookie", "authorization") }.forEach { (k, v) -> builder.header(k, v) }
            HttpUtil.buildRangeRequestHeader(position, length)?.let { builder.header("Range", it) }
            return executeCall(builder.get().build())
        }
        val builder = Request.Builder().url(url).header("User-Agent", userAgent)
            .header("Accept-Encoding", if (allowGzip) "gzip" else "identity")
        requestParameters.filterKeys { it.lowercase() !in setOf("authorization", "cookie") }
            .forEach { (k, v) -> builder.header(k, v) }
        HttpUtil.buildRangeRequestHeader(position, length)?.let { builder.header("Range", it) }
        if (method == DataSpec.HTTP_METHOD_HEAD) builder.head()
        return executeCall(builder.build())
    }

    private fun chunkLimitFor(plan: MediaRequestPlan, index: Int): Long {
        val initial = plan.initialChunkLimit.coerceAtLeast(1L)
        val cap = plan.chunkLimit.coerceAtLeast(initial)
        val bps = bandwidthEstimate?.invoke() ?: -1L
        val saver = dataSaver?.invoke() == true
        // DASH opens once per ~5s segment: when Data Saver is off, fetch each segment in 1 RTT
        // instead of slicing 2-4 MiB segments into 512 KiB + 2 MiB serial round-trips.
        if (rangeParameterEnabled && !saver) {
            return adaptiveSteadyChunkLimit(cap, bps, false)
        }
        return when (index) {
            0 -> adaptiveInitialChunkLimit(initial, cap, bps, saver)
            1 -> if (saver) minOf(initial * 2L, minOf(1024L * 1024, cap))
                else minOf(initial * 4L, minOf(2L * 1024 * 1024, cap))
            else -> adaptiveSteadyChunkLimit(cap, bps, saver)
        }
    }

    private fun isManifestUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        if (parsed.host == "manifest.googlevideo.com") return true
        val path = parsed.encodedPath.lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".mpd")
    }

    private fun skipFully(bytesToSkip: Long, spec: DataSpec) {
        if (bytesToSkip == 0L) return
        val buffer = ByteArray(4096)
        var skipped = 0L
        while (skipped < bytesToSkip) {
            val read = (inputStream ?: throw IOException("InputStream is null"))
                .read(buffer, 0, minOf(bytesToSkip - skipped, buffer.size.toLong()).toInt())
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            if (read == -1) {
                throw HttpDataSource.HttpDataSourceException(
                    spec, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            skipped += read
            bytesTransferred(read)
        }
    }

    private fun executeCall(request: Request): Response {
        val joinWait = dataSpec?.customData as? ManifestJoinWait
        val customData = if (joinWait != null) joinWait.customData else dataSpec?.customData
        val diagnostic = customData as? DiagnosticContext
        val tagged = if (diagnostic != null) DiagnosticNetwork.tag(request, diagnostic) else request
        // A tiny DASH init/index read cannot progress while its TLS handshake hangs, so only these initial reads get the tighter bound; ordinary chunks keep the full budget.
        val spec = dataSpec
        val initialRead = spec != null && spec.position == 0L && spec.length in 1L..65_536L
        val prefetchDeadline = customData as? PrefetchDeadline
        val started = SystemClock.elapsedRealtime()
        val openDeadline = prefetchDeadline?.elapsedRealtimeMs
            ?: (started + (openTimeoutMs - (joinWait?.elapsedMs ?: 0L)).coerceAtLeast(1L))
        val deadline = if (initialRead) minOf(openDeadline, started + 6_000L) else openDeadline
        val plan = tagged.tag(MediaRequestPlan::class.java)
        val notified = AtomicBoolean()
        val slowOpen = onSlowInitialRead?.takeIf { initialRead }?.let { listener ->
            { if (notified.compareAndSet(false, true)) listener() }
        }
        var retried = false
        while (true) {
            if (openCancelled || Thread.currentThread().isInterrupted) throw InterruptedIOException("MEDIA_READ_CANCELLED")
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) {
                if (prefetchDeadline != null) throw InterruptedIOException("PREFETCH_DEADLINE")
                throw SocketTimeoutException("MEDIA_OPEN_TIMEOUT")
            }
            if (retried) {
                if (plan == null || mediaRequests?.isCurrent(plan) != true) throw IOException("MEDIA_SESSION_CHANGED")
                if (plan.expiresAtMillis <= System.currentTimeMillis()) throw IOException("MEDIA_URL_EXPIRED")
            }
            val call = callFactory.newCall(tagged)
            if (initialRead) call.timeout().timeout(minOf(6_000L, remaining), TimeUnit.MILLISECONDS)
            if (prefetchDeadline != null) call.timeout().deadline(remaining, TimeUnit.MILLISECONDS)
            activeCall = call
            if (openCancelled || Thread.currentThread().isInterrupted) {
                call.cancel()
                throw InterruptedIOException("MEDIA_READ_CANCELLED")
            }
            try {
                return if (prefetchDeadline == null) MediaOpenTimeout.execute(call, remaining, slowOpen) else call.execute()
            } catch (failure: IOException) {
                if (!retried && plan != null && tagged.method in setOf("GET", "HEAD") && bytesRead == 0L &&
                    !openCancelled && !call.isCanceled() && !Thread.currentThread().isInterrupted &&
                    MediaHandshakeRetry.allowed(failure)) {
                    retried = true
                    AppLog.detail(AppLog.Category.PLAYER, "media_handshake_retry",
                        mapOf("attempt" to 1, "duration_ms" to SystemClock.elapsedRealtime() - started), diagnostic)
                    continue
                }
                if (initialRead && prefetchDeadline == null && failure is InterruptedIOException &&
                    failure !is SocketTimeoutException && failure.message == "timeout") {
                    throw SocketTimeoutException("MEDIA_INIT_TIMEOUT").apply { initCause(failure) }
                }
                throw failure
            }
        }
    }

    private fun readInternal(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesToRead != LENGTH_UNSET && bytesRead >= bytesToRead) return C.RESULT_END_OF_INPUT
        val plan = activePlan
        if (plan != null && effectiveRange != MediaRange.NONE && windowRead >= windowLimit) {
            // A short window with no proven total is the final query-cropped view.
            if (bytesToRead == LENGTH_UNSET && windowLimit < currentChunkLimit) return C.RESULT_END_OF_INPUT
            inputStream?.close(); response?.close()
            val original = requireNotNull(dataSpec)
            val position = original.position + bytesRead
            val remaining = if (bytesToRead == LENGTH_UNSET) LENGTH_UNSET else bytesToRead - bytesRead
            chunkIndex++
            val next = makeConnection(original.buildUpon().setPosition(position).setLength(remaining).build())
            response = next
            responseCode = next.code
            if (next.code == 416 && HttpUtil.getDocumentSize(next.header("Content-Range")) == position) return C.RESULT_END_OF_INPUT
            if (!next.isSuccessful) throw HttpDataSource.InvalidResponseCodeException(next.code, next.message, null, next.headers.toMultimap(), original, ByteArray(0))
            val window = requireNotNull(mediaRequests).window(next, plan)
            expectedWindow = window.expectedBytes
            windowLimit = window.expectedBytes.takeIf { it >= 0 } ?: minOf(currentChunkLimit, if (remaining < 0) currentChunkLimit else remaining)
            window.total?.let {
                resourceLength = it
                if (bytesToRead == LENGTH_UNSET) bytesToRead = it - original.position
            }
            inputStream = next.body?.byteStream() ?: throw IOException("MEDIA_EMPTY_BODY")
            windowRead = 0
        }
        val stream = inputStream ?: return C.RESULT_END_OF_INPUT
        var count = if (bytesToRead == LENGTH_UNSET) length else minOf(length.toLong(), bytesToRead - bytesRead).toInt()
        if (plan != null && effectiveRange != MediaRange.NONE) count = minOf(count.toLong(), windowLimit - windowRead).toInt()
        if (count <= 0) return C.RESULT_END_OF_INPUT
        val read = stream.read(buffer, offset, count)
        if (read == -1) {
            if (expectedWindow >= 0 && windowRead < expectedWindow || bytesToRead != LENGTH_UNSET && bytesRead < bytesToRead) throw IOException("MEDIA_EARLY_EOF")
            return C.RESULT_END_OF_INPUT
        }
        bytesRead += read
        windowRead += read
        bytesTransferred(read)
        return read
    }

    private fun closeQuietly() {
        runCatching { response?.close() }
        response = null
        activeCall = null
    }

    class Factory(
        private val callFactory: Call.Factory,
        private val userAgent: String,
    ) : HttpDataSource.Factory {
        private var connectTimeoutMs = 20_000
        private var readTimeoutMs = 30_000
        private var rangeParameterEnabled = false
        private var rnParameterEnabled = false
        private var openTimeoutMs = 15_000L
        private var onSlowInitialRead: (() -> Unit)? = null

        fun setSlowInitialReadListener(value: (() -> Unit)?) = apply { onSlowInitialRead = value }

        fun setOpenTimeoutMs(value: Long) = apply { require(value > 0); openTimeoutMs = value }

        // Required by the Factory interface but unused: request headers come only from DataSpec.httpRequestHeaders, so factory-level defaults never reach a request.
        override fun setDefaultRequestProperties(properties: Map<String, String>): Factory = this

        fun setConnectTimeoutMs(value: Int) = apply {
            connectTimeoutMs = value
            timedCallFactory = null
        }
        fun setReadTimeoutMs(value: Int) = apply {
            readTimeoutMs = value
            timedCallFactory = null
        }
        fun setRangeParameterEnabled(value: Boolean) = apply { rangeParameterEnabled = value }
        fun setRnParameterEnabled(value: Boolean) = apply { rnParameterEnabled = value }
        private var mediaRequests: YoutubeMediaRequests? = null
        private var inheritedPlan: MediaRequestPlan? = null
        private var planResolver: ((String) -> MediaRequestPlan?)? = null
        private var bandwidthEstimate: (() -> Long)? = null
        private var dataSaver: (() -> Boolean)? = null
        fun setPlanResolver(value: (String) -> MediaRequestPlan?) = apply { planResolver = value }
        fun setBandwidthEstimate(value: (() -> Long)?) = apply { bandwidthEstimate = value }
        fun setDataSaver(value: (() -> Boolean)?) = apply { dataSaver = value }
        fun setMediaRequests(value: YoutubeMediaRequests?, plan: MediaRequestPlan? = null) = apply {
            mediaRequests = value; inheritedPlan = plan; timedCallFactory = null
        }

        override fun createDataSource(): YoutubeHttpDataSource = YoutubeHttpDataSource(
            sharedCallFactory(), rangeParameterEnabled,
            rnParameterEnabled, userAgent, mediaRequests, inheritedPlan, planResolver, openTimeoutMs, onSlowInitialRead,
            bandwidthEstimate, dataSaver,
        )

        @Volatile
        private var timedCallFactory: Call.Factory? = null

        /** One OkHttp client per factory so chunk loads share the connection pool. */
        private fun sharedCallFactory(): Call.Factory {
            timedCallFactory?.let { return it }
            synchronized(this) {
                timedCallFactory?.let { return it }
                val base = callFactory as? OkHttpClient ?: return callFactory
                return base.newBuilder()
                    .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                    .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                    .callTimeout(0L, TimeUnit.MILLISECONDS)
                    .apply {
                        mediaRequests?.let { followRedirects(false); followSslRedirects(false); addInterceptor(it.interceptor()) }
                    }
                    .build()
                    .also { timedCallFactory = it }
            }
        }
    }

    companion object {
        private const val TAG = "YoutubeHttpDataSource"
        private const val MAX_REDIRECTS = 20
        private val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)
        private val REDIRECT_CODES_GET_FALLBACK = setOf(300, 301, 302, 303)
        /** media3's C.LENGTH_UNSET is the int -1; this is the long form used by DataSpec lengths. */
        private const val LENGTH_UNSET: Long = C.LENGTH_UNSET.toLong()

        internal fun skipBytesOnOpen(
            responseCode: Int,
            position: Long,
            rangeQueryApplied: Boolean,
        ): Long {
            if (responseCode == 200 && position != 0L && !rangeQueryApplied) return position
            return 0L
        }

        /** Scales initial video chunk size on fast networks so seeks complete in 1 RTT instead of 2-3. */
        internal fun adaptiveInitialChunkLimit(
            initial: Long,
            cap: Long,
            bitrateEstimateBps: Long,
            isDataSaver: Boolean,
        ): Long {
            if (isDataSaver || cap <= MediaRequestPlan.AUDIO_CHUNK_LIMIT) return minOf(initial, cap)
            val initialCap = minOf(2L * 1024 * 1024, cap)
            return when {
                bitrateEstimateBps >= 30_000_000L -> initialCap
                bitrateEstimateBps >= 15_000_000L -> minOf(1536L * 1024, initialCap)
                else -> minOf(initial, initialCap)
            }
        }

        /** Widens steady-state video chunks (4-6 MiB) to cut mid-playback chunk-reopen hitches by 2-3x. */
        internal fun adaptiveSteadyChunkLimit(
            cap: Long,
            bitrateEstimateBps: Long,
            isDataSaver: Boolean,
        ): Long {
            if (cap <= MediaRequestPlan.AUDIO_CHUNK_LIMIT) return cap
            if (isDataSaver) return minOf(2L * 1024 * 1024, cap)
            return if (bitrateEstimateBps >= 20_000_000L) cap
            else minOf(MediaRequestPlan.STEADY_NORMAL_CHUNK_LIMIT, cap)
        }
    }
}
