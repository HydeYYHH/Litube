package com.hhst.youtubelite.cast

import android.content.Context

import android.net.ConnectivityManager
import android.os.SystemClock
import android.view.View
import androidx.core.net.toUri
import androidx.core.os.ConfigurationCompat
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.extractor.ChunkIndex
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.Constants
import com.hhst.youtubelite.core.Markup
import com.hhst.youtubelite.diagnostics.*
import com.hhst.youtubelite.extractor.MediaRequestPlan
import com.hhst.youtubelite.extractor.YoutubeMediaRequests
import com.hhst.youtubelite.player.datasource.YoutubeHttpDataSource
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PrintWriter
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import okhttp3.OkHttpClient
import com.hhst.youtubelite.player.engine.HlsCastSource

@UnstableApi
class LocalStreamProxy(
    context: Context,
    http: OkHttpClient,
    port: Int = 0,
    private val advertisedHost: String,
    private val mediaRequests: YoutubeMediaRequests? = null,
) : NanoHTTPD(advertisedHost, port) {
    init { setAsyncRunner(BoundedProxyRunner()) }

    @Volatile var diagnosticContext = DiagnosticContext(castSessionId = UUID.randomUUID().toString())

    fun interface UrlRefresher {
        fun refreshUrl(token: String, videoId: String?, itag: Int?): String?
        fun backupUrl(token: String, videoId: String?, itag: Int?, failedProfile: String?): String? = null
    }

    private data class StreamInfo(
        val youtubeUrl: String,
        val mimeType: String = "",
        val indexStart: Long,
        val indexEnd: Long,
        val contentLength: Long,
        val configId: Long,
        val publishedVideoId: String? = null,
        val itag: Int? = null,
        val requestPlan: MediaRequestPlan? = null,
        val diagnostic: DiagnosticContext = DiagnosticContext(),
    )

    internal data class PreparedHls(val key: String, val session: DlnaHlsSession,
        val variant: DlnaHlsPlaylist.Variant, val source: HlsCastSource)
    private data class PublishedHls(val prepared: PreparedHls, val generation: Long)
    @Volatile private var hlsPresentation: PublishedHls? = null

    private val httpClient = http
    private val appContext = context.applicationContext
    private val dataSourceFactory = YoutubeHttpDataSource.Factory(
        http,
        Constants.userAgent(),
    )
        .setConnectTimeoutMs(30_000)
        .setReadTimeoutMs(10_000)
        .setRangeParameterEnabled(true)
        .setRnParameterEnabled(true)
        .setMediaRequests(mediaRequests)

    /** Atomic swap; readers snapshot the map once. */
    @Volatile private var streamInfo: Map<String, StreamInfo> = emptyMap()
    /** Serializes read-modify-write swaps on [streamInfo] across NanoHTTPD threads. */
    private val streamInfoLock = Any()
    private val lastRefreshMs = ConcurrentHashMap<String, Long>()
    private val configGen = AtomicLong()

    @Volatile var urlRefresher: UrlRefresher? = null
    private data class PublishedManifest(val xml: String, val videoId: String?, val marker: String)
    @Volatile private var manifest: PublishedManifest? = null
    @Volatile private var videoTitle: String? = null
    @Volatile private var lastLinkPeerSeenMs = 0L
    /** Unlisted path prefix. LAN clients must have the shared URL; the port alone is not sufficient. */
    private val accessKey = UUID.randomUUID().toString().replace("-", "")

    fun isLinkPeerConnected(): Boolean {
        val last = lastLinkPeerSeenMs
        if (last == 0L) return false
        return SystemClock.elapsedRealtime() - last < LINK_PEER_TIMEOUT_MS
    }

    fun allocateGeneration(): Long = configGen.incrementAndGet()

    fun currentConfigId(): Long = configGen.get()

    fun configure(
        manifestXml: String?,
        videoTitle: String,
        videoId: String?,
        videoUrl: String?,
        videoMime: String?,
        audioUrl: String?,
        audioMime: String?,
        video: StreamRanges?,
        audio: StreamRanges?,
        videoItag: Int? = null,
        audioItag: Int? = null,
        generation: Long? = null,
        videoRequestPlan: MediaRequestPlan? = null,
        audioRequestPlan: MediaRequestPlan? = null,
    ) {
        val configId = generation ?: configGen.incrementAndGet()
        val tokens = mutableMapOf<String, StreamInfo>()
        if (!videoUrl.isNullOrBlank() && video != null) {
            tokens["v"] = StreamInfo(
                youtubeUrl = videoUrl,
                mimeType = videoMime.orEmpty(),
                indexStart = video.indexStart,
                indexEnd = video.indexEnd,
                contentLength = video.contentLength,
                configId = configId,
                publishedVideoId = videoId,
                itag = videoItag,
                requestPlan = videoRequestPlan,
                diagnostic = diagnosticContext.copy(videoId = videoId, generation = configId),
            )
        }
        if (!audioUrl.isNullOrBlank() && audio != null) {
            tokens["a"] = StreamInfo(
                youtubeUrl = audioUrl,
                mimeType = audioMime.orEmpty(),
                indexStart = audio.indexStart,
                indexEnd = audio.indexEnd,
                contentLength = audio.contentLength,
                configId = configId,
                publishedVideoId = videoId,
                itag = audioItag,
                requestPlan = audioRequestPlan,
                diagnostic = diagnosticContext.copy(videoId = videoId, generation = configId),
            )
        }
        this.videoTitle = videoTitle
        // Publish tokens under the lock before the manifest: an unlocked swap could expose unregistered /stream tokens or revert a concurrent 403 refresh/backfill.
        synchronized(streamInfoLock) {
            // New generation: previous video's cooldowns must not mute this config's first 403 refresh.
            hlsPresentation?.prepared?.session?.close()
            hlsPresentation = null
            lastRefreshMs.clear()
            this.streamInfo = tokens
            val marker = manifest?.takeIf { it.videoId == videoId }?.marker
                ?: UUID.randomUUID().toString()
            this.manifest = manifestXml?.let { PublishedManifest(it, videoId, marker) }
        }
    }

    internal suspend fun prepareHls(source: HlsCastSource,
        current: () -> Boolean): PreparedHls {
        val key = UUID.randomUUID().toString().replace("-", "")
        val session = DlnaHlsSession(httpClient, mediaRequests, source.requestPlan, source.playlistUrl,
            Constants.userAgent(), { token -> proxyUrl("/hls/$key/$token") }, current)
        val variant = session.prepare(source.quality)
        return PreparedHls(key, session, variant, source)
    }

    internal fun publishHls(prepared: PreparedHls, generation: Long): String? = synchronized(streamInfoLock) {
        if (configGen.get() != generation) return@synchronized null
        val source = prepared.source.source
        configure(null, source.title, source.videoId, null, null, null, null, null, null, generation = generation)
        hlsPresentation = PublishedHls(prepared, generation)
        proxyUrl("/hls/${prepared.key}/${DlnaHlsSession.MASTER}")
    }

    override fun stop() {
        hlsPresentation?.prepared?.session?.close()
        hlsPresentation = null
        super.stop()
    }

    data class StreamRanges(
        val indexStart: Long,
        val indexEnd: Long,
        val contentLength: Long,
    )

    fun proxyUrl(path: String): String {
        val suffix = when {
            path.isEmpty() -> ""
            path.startsWith("/") -> path
            else -> "/$path"
        }
        return "http://$advertisedHost:$listeningPort/$accessKey$suffix"
    }

    fun fetchChunkIndex(token: String): ChunkIndex? {
        val info = streamInfo[token] ?: return null
        if (info.indexStart < 0 || info.indexEnd <= info.indexStart) return null
        val length = info.indexEnd - info.indexStart + 1
        return fetchSidx(info, info.indexStart, length)
            // Past readFully's 512 KiB window the index can never be found; don't burn an upstream request.
            ?: SIDX_READ_CAP_BYTES.takeIf { info.indexEnd + 1 <= it }
                ?.let { fetchSidx(info, 0L, info.indexEnd + 1) }
    }

    private fun fetchSidx(info: StreamInfo, start: Long, length: Long): ChunkIndex? {
        val operation = AppLog.operation(AppLog.Category.CAST, "sidx", info.diagnostic.child(), mapOf("itag" to info.itag, "range_start" to start, "length" to length))
        val source = DiagnosticDataSource((info.requestPlan?.let { plan ->
            YoutubeHttpDataSource.Factory(httpClient, plan.userAgent)
                .setMediaRequests(mediaRequests, mediaRequests?.plan(info.youtubeUrl) ?: plan)
                .setRangeParameterEnabled(true)
        } ?: dataSourceFactory).createDataSource(), operation.context, category = AppLog.Category.CAST)
        return try {
            val spec = DataSpec.Builder()
                .setUri(info.youtubeUrl.toUri())
                .setPosition(start)
                .setLength(length)
                .build()
            source.open(spec)
            val bytes = readFully(source, length.coerceAtMost(SIDX_READ_CAP_BYTES).toInt())
            SidxParser.parse(bytes, start).also { operation.finish(if (it != null) DiagnosticOutcome.SUCCESS else DiagnosticOutcome.FAILURE, if (it != null) "parsed" else "sidx_unavailable") }
        } catch (t: Throwable) {
            operation.finish(DiagnosticOutcome.FAILURE, "sidx_failed", t)
            null
        } finally {
            runCatching { source.close() }
        }
    }

    override fun serve(session: IHTTPSession): Response {
        val response = serveRequest(session)
        if (session.method != Method.HEAD) return response
        // Include validation errors: HEAD must never leave bytes on a reused socket.
        return try { asHeadResponse(response) } finally { runCatching { response.close() } }
    }

    private fun serveRequest(session: IHTTPSession): Response {
        val expectedHost = if (listeningPort == 80) advertisedHost else "$advertisedHost:$listeningPort"
        val host = header(session, "host")?.trim()
        if (!expectedHost.equals(host, ignoreCase = true) &&
            !(listeningPort == 80 && "$advertisedHost:80".equals(host, ignoreCase = true))
        ) return text(Response.Status.FORBIDDEN, "Forbidden")
        AppLog.detail(AppLog.Category.CAST, "proxy_request", mapOf("method" to session.method.name), diagnosticContext)
        val raw = session.uri ?: return text(Response.Status.NOT_FOUND, "Not found")
        val prefix = "/$accessKey"
        if (!raw.startsWith(prefix)) return text(Response.Status.FORBIDDEN, "Forbidden")
        val uri = raw.substring(prefix.length).ifEmpty { "/" }
        if (session.method == Method.OPTIONS) {
            return corsPreflight(header(session, "user-agent"))
        }
        return serveGet(session, uri)
    }

    // NanoHTTPD's gzip writer emits framing bytes even for an empty HEAD body, corrupting the next response on the receiver's persistent connection.
    override fun useGzipWhenAccepted(response: Response): Boolean =
        response.requestMethod != Method.HEAD && super.useGzipWhenAccepted(response)

    private fun serveGet(session: IHTTPSession, uri: String): Response = when {
        uri.startsWith("/hls/") -> serveHls(session, uri.removePrefix("/hls/"))
        uri == "/player" -> servePlayer(header(session, "user-agent"))
        uri == "/dash.all.min.js" -> serveAsset("cast/dash.all.min.js", "application/javascript")
        uri == "/manifest.mpd" -> serveManifest(session)
        uri.startsWith("/stream/") -> {
            // NanoHTTPD's session.uri never carries the query string.
            val token = uri.removePrefix("/stream/")
            if (token != "v" && token != "a") {
                text(Response.Status.NOT_FOUND, "Bad stream token")
            } else {
                serveStream(session, token)
            }
        }
        else -> text(Response.Status.NOT_FOUND, "Not found")
    }

    private fun serveHls(session: IHTTPSession, path: String): Response {
        val state = hlsPresentation ?: return text(Response.Status.NOT_FOUND, "No presentation")
        val pieces = path.split('/', limit = 2)
        if (pieces.size != 2 || pieces[0] != state.prepared.key)
            return text(Response.Status.FORBIDDEN, "Stale presentation")
        if (session.method !in setOf(Method.GET, Method.HEAD))
            return text(Response.Status.METHOD_NOT_ALLOWED, "Method not allowed")
        return try {
            val body = state.prepared.session.playlist(pieces[1])
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                newFixedLengthResponse(Response.Status.OK, DlnaHlsSession.MIME, ByteArrayInputStream(bytes), bytes.size.toLong())
            } else {
                val resource = state.prepared.session.resource(pieces[1])?.takeUnless { it.playlist }
                    ?: return text(Response.Status.NOT_FOUND, "Unknown resource")
                val token = "hls-" + resource.token
                synchronized(streamInfoLock) {
                    if (hlsPresentation !== state) return text(Response.Status.FORBIDDEN, "Stale presentation")
                    if (token !in streamInfo) streamInfo = streamInfo + (token to StreamInfo(resource.url,
                        "application/octet-stream", -1, -1, 0, state.generation,
                        state.prepared.source.source.videoId, requestPlan = state.prepared.source.requestPlan,
                        diagnostic = diagnosticContext.copy(videoId = state.prepared.source.source.videoId, generation = state.generation)))
                }
                // The presentation nonce already proved the current generation; an old HLS nonce can never authorize a new source.
                serveStream(session, token, state.generation)
            }
        } catch (_: Exception) { text(Response.Status.INTERNAL_ERROR, "HLS resource unavailable") }
    }

    private fun serveManifest(session: IHTTPSession): Response {
        val ua = header(session, "user-agent")
        // Browser-UA manifest fetch is the link-cast liveness probe; curl/scanner probes must not light the banner.
        if (!isReceiverUa(ua) && isLinkPeerUa(ua)) lastLinkPeerSeenMs = SystemClock.elapsedRealtime()
        val published = manifest ?: return text(Response.Status.NOT_FOUND, "No manifest")
        var xml = published.xml
        if (!published.videoId.isNullOrBlank()) {
            val marker = "<!-- vid:${published.marker} -->"
            if (!xml.contains(marker)) {
                val decl = xml.indexOf("?>")
                xml = if (decl >= 0) {
                    xml.substring(0, decl + 2) + marker + xml.substring(decl + 2)
                } else {
                    marker + xml
                }
            }
        }
        val bytes = xml.toByteArray(Charsets.UTF_8)
        return newFixedLengthResponse(
            Response.Status.OK, "application/dash+xml", ByteArrayInputStream(bytes), bytes.size.toLong(),
        ).also { addCors(it, ua) }
    }

    private fun servePlayer(ua: String?): Response {
        // Same liveness gate as [serveManifest]: finding the unlisted /player URL alone must not light the banner.
        if (!isReceiverUa(ua) && isLinkPeerUa(ua)) lastLinkPeerSeenMs = SystemClock.elapsedRealtime()
        return try {
            val raw = appContext.assets.open("cast/player.html").use { it.readBytes() }
            var html = String(raw, Charsets.UTF_8)
            val locale = ConfigurationCompat.getLocales(appContext.resources.configuration)[0]?.toLanguageTag() ?: "en"
            val direction = if (appContext.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) "rtl" else "ltr"
            html = html.replace("__VIDEO_TITLE__", Markup.html(videoTitle ?: appContext.getString(R.string.player)))
                .replace("__LANGUAGE__", Markup.html(locale))
                .replace("__DIRECTION__", direction)
                .replace("__SOURCE_ERROR__", Markup.jsString(appContext.getString(R.string.web_source_unavailable)))
                .replace("__PLAYBACK_ERROR__", Markup.jsString(appContext.getString(R.string.player_error)))
                .replace("__MANIFEST_URL__", Markup.jsString(proxyUrl("/manifest.mpd")))
            val bytes = html.toByteArray(Charsets.UTF_8)
            newFixedLengthResponse(
                Response.Status.OK, "text/html", ByteArrayInputStream(bytes), bytes.size.toLong(),
            )
        } catch (_: Exception) {
            text(Response.Status.INTERNAL_ERROR, "Failed to serve player page")
        }
    }

    private fun serveAsset(path: String, mime: String): Response {
        return try {
            val bytes = appContext.assets.open(path).use { it.readBytes() }
            newFixedLengthResponse(
                Response.Status.OK, mime, ByteArrayInputStream(bytes), bytes.size.toLong(),
            )
        } catch (_: Exception) {
            text(Response.Status.NOT_FOUND, "Not found")
        }
    }

    private fun serveStream(session: IHTTPSession, token: String, trustedGeneration: Long? = null): Response {
        val info = streamInfo[token] ?: return text(Response.Status.NOT_FOUND, "Unknown token")
        val reqGen = trustedGeneration ?: query(session, "g")?.toLongOrNull()
        if (!acceptsGeneration(reqGen, info.configId)) {
            return text(Response.Status.FORBIDDEN, "Stale generation")
        }
        val ua = header(session, "user-agent")
        val chunkMax = chunkMaxBytes(ua)
        var rangeStart = 0L
        var rangeEnd = if (info.contentLength > 0) info.contentLength - 1 else LENGTH_UNSET
        var hasRange = false
        var fromSeg = false
        var openEndedRange = false
        val seg = query(session, "seg")
        if (seg != null && '-' in seg) {
            val parts = seg.split('-', limit = 2)
            // A non-numeric start is malformed, not an implicit 0.
            rangeStart = parts[0].toLongOrNull()
                ?: return text(Response.Status.BAD_REQUEST, "Bad segment")
            rangeEnd = parts.getOrNull(1)?.toLongOrNull() ?: LENGTH_UNSET
            hasRange = true
            fromSeg = true
        } else {
            val rangeHeader = header(session, "range")
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                hasRange = true
                val parsed = parseRange(rangeHeader, info.contentLength) ?: return text(
                    Response.Status.RANGE_NOT_SATISFIABLE, "Bad range",
                )
                rangeStart = parsed[0]
                openEndedRange = parsed[1] == LENGTH_UNSET
                rangeEnd = if (parsed[1] != LENGTH_UNSET) parsed[1]
                else if (info.contentLength > 0) info.contentLength - 1
                else LENGTH_UNSET
            }
        }
        if (rangeStart < 0 || (rangeEnd != LENGTH_UNSET && rangeEnd < rangeStart)) {
            // A malformed ?seg= is a bad request, not an unsatisfiable byte range.
            return if (fromSeg) text(Response.Status.BAD_REQUEST, "Bad segment")
            else text(Response.Status.RANGE_NOT_SATISFIABLE, "Bad range")
        }
        if (fromSeg) {
            val segLen = if (rangeEnd != LENGTH_UNSET) rangeEnd - rangeStart + 1 else LENGTH_UNSET
            if (segLen == LENGTH_UNSET || segLen <= 0L || segLen > MAX_SEG_BYTES) {
                return text(Response.Status.BAD_REQUEST, "Bad segment")
            }
        }
        if (info.contentLength > 0 && rangeStart >= info.contentLength) {
            return text(Response.Status.RANGE_NOT_SATISFIABLE, "Range beyond end of stream")
        }
        val requestLength = if (rangeEnd != LENGTH_UNSET) {
            val distance = rangeEnd - rangeStart
            if (distance == Long.MAX_VALUE) Long.MAX_VALUE else distance + 1
        } else LENGTH_UNSET
        val chunkStart = rangeStart
        val openEnded = !fromSeg && (openEndedRange || requestLength == LENGTH_UNSET)
        // A known total caps every request at the last byte: a stale index must not promise bytes the upstream will never deliver.
        val servedLength = when {
            fromSeg -> if (info.contentLength > 0) {
                minOf(requestLength, info.contentLength - rangeStart)
            } else {
                requestLength
            }
            else -> {
                // Bare GET / open-ended Range: whole remaining representation — Kodi treats an artificially capped body as EOF.
                if (!hasRange || openEnded) {
                    if (info.contentLength > 0) info.contentLength - rangeStart else LENGTH_UNSET
                } else {
                    minOf(requestLength, chunkMax.toLong(),
                        if (info.contentLength > 0) info.contentLength - chunkStart else Long.MAX_VALUE)
                }
            }
        }
        val totalSize = if (info.contentLength > 0) info.contentLength else LENGTH_UNSET
        if (session.method == Method.HEAD) {
            val partial = hasRange && totalSize > 0
            return StreamHeadResponse(
                if (partial) Response.Status.PARTIAL_CONTENT else Response.Status.OK,
                streamMime(token, info), if (totalSize > 0) servedLength else LENGTH_UNSET,
            ).also { response ->
                if (partial) response.addHeader("Content-Range", "bytes $chunkStart-${chunkStart + servedLength - 1}/$totalSize")
                response.addHeader("Accept-Ranges", "bytes")
                addCors(response, ua)
            }
        }
        return try {
            streamUpstream(token, info, chunkStart, servedLength, hasRange, fromSeg, totalSize, ua, openEnded)
        } catch (e: InvalidResponseCodeException) {
            if (e.responseCode == 403 && token in setOf("v", "a")) {
                val now = SystemClock.elapsedRealtime()
                val last = lastRefreshMs[token] ?: 0L
                if (now - last >= REFRESH_COOLDOWN_MS) {
                    lastRefreshMs[token] = now
                    val fresh = urlRefresher?.refreshUrl(
                        token, info.publishedVideoId, info.itag,
                    )
                    if (fresh != null) {
                        // Re-read + swap under the lock: concurrent content-length backfill must not be lost to this stale snapshot.
                        val refreshed = synchronized(streamInfoLock) {
                            val current = streamInfo[token]
                                ?: return text(Response.Status.FORBIDDEN, "Stale token")
                            // Reconfigure raced this request: the table belongs to another video; don't corrupt it.
                            if (current.configId != info.configId) {
                                return text(Response.Status.FORBIDDEN, "Stale token")
                            }
                            val updated = current.copy(youtubeUrl = fresh)
                            streamInfo = streamInfo + (token to updated)
                            updated
                        }
                        return try {
                            streamUpstream(token, refreshed, chunkStart, servedLength, hasRange, fromSeg, totalSize, ua, openEnded)
                        } catch (t: Throwable) {
                            if (recoverable(t)) {
                                val failedPlan = mediaRequests?.plan(refreshed.youtubeUrl) ?: refreshed.requestPlan
                                val backup = urlRefresher?.backupUrl(token, info.publishedVideoId, info.itag, failedPlan?.client?.name)
                                if (backup != null) {
                                    val alternate = synchronized(streamInfoLock) {
                                        val latest = streamInfo[token]?.takeIf { it.configId == info.configId }
                                            ?: return text(Response.Status.FORBIDDEN, "Stale token")
                                        latest.copy(youtubeUrl = backup, requestPlan = mediaRequests?.plan(backup) ?: latest.requestPlan).also { streamInfo = streamInfo + (token to it) }
                                    }
                                    return try { streamUpstream(token, alternate, chunkStart, servedLength, hasRange, fromSeg, totalSize, ua, openEnded) }
                                    catch (_: Throwable) { text(Response.Status.FORBIDDEN, "Recovery exhausted") }
                                }
                            }
                            AppLog.event(AppLog.Category.CAST, "proxy_retry_failed", mapOf("itag" to info.itag, "range_start" to chunkStart), t, context = info.diagnostic)
                            text(Response.Status.INTERNAL_ERROR, "Proxy error")
                        }
                    }
                }
            }
            // Only a real upstream 403 answers 403; other codes map to the closest HTTP semantic so the receiver can calibrate (416) or retry (5xx).
            if (e.responseCode == 429) {
                val limited = newFixedLengthResponse(object : Response.IStatus {
                    override fun getRequestStatus() = 429
                    override fun getDescription() = "429 Too Many Requests"
                }, MIME_PLAINTEXT, "Upstream rate limit")
                e.headerFields.entries.firstOrNull { it.key.equals("Retry-After", true) }?.value?.firstOrNull()
                    ?.let { limited.addHeader("Retry-After", it) }
                return limited
            }
            val status = when (e.responseCode) {
                416 -> Response.Status.RANGE_NOT_SATISFIABLE
                in 500..599 -> Response.Status.SERVICE_UNAVAILABLE
                else -> Response.Status.FORBIDDEN
            }
            text(status, "Upstream ${e.responseCode}")
        } catch (t: Throwable) {
            if (recoverable(t)) {
                val fresh = urlRefresher?.refreshUrl(token, info.publishedVideoId, info.itag)
                if (fresh != null) {
                    val updated = synchronized(streamInfoLock) {
                        val latest = streamInfo[token]?.takeIf { it.configId == info.configId }
                            ?: return text(Response.Status.FORBIDDEN, "Stale token")
                        latest.copy(youtubeUrl = fresh, requestPlan = mediaRequests?.plan(fresh) ?: latest.requestPlan).also { streamInfo = streamInfo + (token to it) }
                    }
                    return try { streamUpstream(token, updated, chunkStart, servedLength, hasRange, fromSeg, totalSize, ua, openEnded) }
                    catch (_: Throwable) { text(Response.Status.FORBIDDEN, "Recovery exhausted") }
                }
            }
            AppLog.event(AppLog.Category.CAST, "proxy_fetch_failed", mapOf("itag" to info.itag, "range_start" to chunkStart), t, context = info.diagnostic)
            text(Response.Status.INTERNAL_ERROR, "Proxy error")
        }
    }

    private fun recoverable(failure: Throwable): Boolean = generateSequence(failure) { it.cause }.any {
        it is InvalidResponseCodeException && it.responseCode == 403
            || it.message in setOf("MEDIA_SESSION_CHANGED", "MEDIA_OBJECT_CHANGED", "MEDIA_URL_EXPIRED")
    }

    private fun streamUpstream(
        token: String,
        info: StreamInfo,
        chunkStart: Long,
        servedLength: Long,
        hasRange: Boolean,
        fromSeg: Boolean,
        totalSize: Long,
        ua: String?,
        openEnded: Boolean,
    ): Response {
        // Keep an unknown total unbounded; a query-cropped response is only one window.
        val upstreamUnbounded = openEnded && info.contentLength <= 0
        val specBuilder = DataSpec.Builder()
            .setUri(info.youtubeUrl.toUri())
            .setPosition(chunkStart)
        if (!upstreamUnbounded) specBuilder.setLength(servedLength)
        val upstream = (info.requestPlan?.let { plan ->
            YoutubeHttpDataSource.Factory(httpClient, plan.userAgent)
                .setMediaRequests(mediaRequests, mediaRequests?.plan(info.youtubeUrl) ?: plan)
                .setRangeParameterEnabled(true)
        } ?: dataSourceFactory).createDataSource()
        val source = DiagnosticDataSource(upstream, info.diagnostic, category = AppLog.Category.CAST)
        val resolved = try { source.open(specBuilder.build()) } catch (failure: Throwable) {
            runCatching { source.close() }
            throw failure
        }
        val rangeTotal = upstream.resourceLength.takeIf { it > chunkStart }
        if (info.contentLength <= 0 && rangeTotal != null) {
            maybeBackfillContentLength(token, info, 0, rangeTotal)
        }
        if (resolved == 0L) {
            runCatching { source.close() }
            return text(Response.Status.RANGE_NOT_SATISFIABLE, "Range beyond end of stream")
        }
        // Never claim more bytes than upstream delivers; a bare GET with no total uses the resolved length.
        var bodyLength = when {
            upstreamUnbounded && servedLength == LENGTH_UNSET -> rangeTotal?.minus(chunkStart) ?: resolved
            resolved in 0 until servedLength -> resolved
            else -> servedLength
        }
        if (rangeTotal != null && bodyLength >= 0) bodyLength = minOf(bodyLength, rangeTotal - chunkStart)
        val total = when {
            totalSize > 0 -> totalSize
            rangeTotal != null -> rangeTotal
            else -> LENGTH_UNSET
        }
        // A 206 needs an actual last-byte position; ignore a zero-start range with unknown end so playback streams immediately as a full 200.
        val partial = hasRange && !(chunkStart == 0L && bodyLength == LENGTH_UNSET)
        val input = if (partial && bodyLength == LENGTH_UNSET) {
            try {
                // One available block establishes the end without waiting to fill a large buffer on a slow origin.
                val bytes = ByteArray(64 * 1024)
                val count = source.read(bytes, 0, bytes.size)
                if (count <= 0) return text(Response.Status.RANGE_NOT_SATISFIABLE, "Range beyond end of stream")
                bodyLength = count.toLong()
                ByteArrayInputStream(bytes, 0, count)
            } finally { runCatching { source.close() } }
        } else DataSourceStream(source, bodyLength)
        val mime = streamMime(token, info)
        val response: Response
        if (fromSeg) {
            // ?seg= URLs are standalone SegmentList resources: 200 OK — 206 + Content-Range confuses the receiver.
            response = newFixedLengthResponse(Response.Status.OK, mime, input, bodyLength)
        } else if (partial) {
            response = newFixedLengthResponse(
                Response.Status.PARTIAL_CONTENT, mime, input, bodyLength,
            )
            response.addHeader(
                "Content-Range",
                "bytes $chunkStart-${chunkStart + (bodyLength - 1)}/${if (total > 0) total.toString() else "*"}",
            )
        } else {
            response = if (bodyLength == LENGTH_UNSET) newChunkedResponse(Response.Status.OK, mime, input)
                else newFixedLengthResponse(Response.Status.OK, mime, input, bodyLength)
        }
        response.addHeader("Accept-Ranges", "bytes")
        addCors(response, ua)
        return response
    }

    private fun streamMime(token: String, info: StreamInfo): String =
        info.mimeType.ifBlank { if (token == "a") "audio/mp4" else "video/mp4" }

    private class StreamHeadResponse(status: Response.Status, mime: String, private val size: Long) :
        Response(status, mime, ByteArrayInputStream(ByteArray(0)), size) {
        override fun sendContentLengthHeaderIfNotAlreadyPresent(writer: PrintWriter, defaultSize: Long): Long =
            if (size < 0) 0L else super.sendContentLengthHeaderIfNotAlreadyPresent(writer, defaultSize)
    }

    /** Backfill only a verified representation size, keeping reconfigured streams isolated. */
    private fun maybeBackfillContentLength(token: String, info: StreamInfo, chunkStart: Long, resolved: Long) {
        if (resolved <= 0L) return
        synchronized(streamInfoLock) {
            val current = streamInfo[token] ?: return
            // Raced a reconfigure: this length belongs to the previous video's URL.
            if (current.configId != info.configId) return
            if (current.contentLength > 0) return
            streamInfo = streamInfo + (token to current.copy(contentLength = chunkStart + resolved))
        }
    }

    private fun header(session: IHTTPSession, name: String): String? =
        // NanoHTTPD lowercases header keys on decode.
        session.headers?.get(name.lowercase())

    private fun query(session: IHTTPSession, name: String): String? =
        session.parameters[name]?.firstOrNull()

    private fun corsPreflight(ua: String?): Response =
        newFixedLengthResponse(Response.Status.OK, "text/plain", "").also { addCors(it, ua) }

    /** Cross-origin receiver needs CORS, but never `*` for arbitrary browser UAs — a leaked proxy URL must not be readable via fetch(). */
    private fun addCors(response: Response, ua: String?) {
        if (!isReceiverUa(ua)) return
        response.addHeader("Access-Control-Allow-Origin", "*")
        response.addHeader("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS")
        response.addHeader("Access-Control-Allow-Headers", "Range, Content-Type")
    }

    private fun text(status: Response.Status, body: String): Response =
        newFixedLengthResponse(status, "text/plain", body)

    private fun readFully(source: DataSource, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (total < max) {
            val n = source.read(buf, 0, minOf(buf.size, max - total))
            // A 0 return (media3 non-blocking sources) would spin forever, neither progress nor EOF.
            if (n == 0) break
            if (n == C.RESULT_END_OF_INPUT || n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private class DataSourceStream(
        private val source: DataSource,
        private val length: Long,
    ) : InputStream() {
        private var remaining = length

        override fun read(): Int {
            val one = ByteArray(1)
            val n = read(one, 0, 1)
            return if (n <= 0) -1 else one[0].toInt() and 0xFF
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining == 0L) return -1
            val n = source.read(b, off, if (remaining < 0) len else minOf(len.toLong(), remaining).toInt())
            if (n == C.RESULT_END_OF_INPUT || n < 0) {
                remaining = 0
                return -1
            }
            if (remaining >= 0) remaining -= n
            return n
        }
        override fun close() {
            closeSource()
        }

        /** Last-resort cleanup if the response is abandoned before its socket writer starts. */
        @Suppress("deprecation")
        fun finalize() {
            closeSource()
        }

        private fun closeSource() {
            runCatching { source.close() }
        }
    }

    companion object {
        private const val LOOPBACK = "127.0.0.1"
        // media3's C.LENGTH_UNSET is int -1; DataSpec lengths use the long form.
        private const val LENGTH_UNSET: Long = C.LENGTH_UNSET.toLong()
        private const val DEFAULT_CHUNK = 256 * 1024
        private const val LINK_PEER_CHUNK = 2 * 1024 * 1024
        /** DASH media-segment span, not the whole file. */
        private const val MAX_SEG_BYTES = 16L * 1024 * 1024
        private const val SIDX_READ_CAP_BYTES = 512L * 1024
        private const val REFRESH_COOLDOWN_MS = 30_000L
        private const val LINK_PEER_TIMEOUT_MS = 30_000L
        private val RECEIVER_UAS = arrayOf("chromecast", "crkey", "castsdk")

        private fun isReceiverUa(ua: String?): Boolean {
            if (ua == null) return false
            val lower = ua.lowercase()
            return RECEIVER_UAS.any { lower.contains(it) }
        }

        /** Loose browser check: dash.js link-cast receivers always send one. */
        private fun isLinkPeerUa(ua: String?): Boolean =
            ua?.lowercase()?.contains("mozilla") == true

        /** Stream URLs stamp `g=` with the config id; a mismatch is an old manifest and must not be served. */
        internal fun acceptsGeneration(requestGeneration: Long?, configId: Long): Boolean =
            requestGeneration != null && requestGeneration == configId

        /** Cast receivers stall on large 200 OK bodies; browser link-cast needs larger slices (256 KiB underruns). */
        internal fun chunkMaxBytes(ua: String?): Int =
            if (isReceiverUa(ua)) DEFAULT_CHUNK else LINK_PEER_CHUNK

        /** HEAD: empty body, same status/mime/length/headers — GET's Content-Length is the resource size, not the empty body. */
        internal fun asHeadResponse(get: Response): Response {
            if (get is StreamHeadResponse) return get
            val length = nanoContentLength(get)
            val head = newFixedLengthResponse(
                get.status,
                get.mimeType,
                ByteArrayInputStream(ByteArray(0)),
                length,
            )
            @Suppress("UNCHECKED_CAST")
            val headers = nanoField(get, "header") as? Map<*, *> ?: emptyMap<Any, Any>()
            headers.forEach { (name, value) ->
                if (name is String && value is String &&
                    !name.equals("content-length", ignoreCase = true)
                ) {
                    head.addHeader(name, value)
                }
            }
            return head
        }

        internal fun nanoContentLength(response: Response): Long {
            val raw = nanoField(response, "contentLength") as? Number ?: return 0L
            return raw.toLong()
        }

        private fun nanoField(target: Any, name: String): Any? {
            val field = target.javaClass.getDeclaredField(name).apply { isAccessible = true }
            return field.get(target)
        }

        /** RFC 7233 `bytes=start-end`; suffix ranges need a known content length (else unsatisfiable, not `0-N`), open-ended end is [LENGTH_UNSET]. */
        internal fun parseRange(header: String, contentLength: Long): LongArray? {
            val spec = header.removePrefix("bytes=").trim()
            // Multi-range specs are rejected outright (caller answers 416); taking the first dash would fake an open-ended 206.
            if (spec.isEmpty() || spec.contains(',')) return null
            val dash = spec.indexOf('-')
            if (dash < 0) return null
            val startRaw = spec.substring(0, dash)
            val endRaw = spec.substring(dash + 1)
            if (startRaw.any { it !in '0'..'9' } || endRaw.any { it !in '0'..'9' }) return null
            if (startRaw.isEmpty()) {
                val suffix = endRaw.toLongOrNull() ?: return null
                if (suffix <= 0L || contentLength <= 0L) return null
                val start = (contentLength - suffix).coerceAtLeast(0L)
                return longArrayOf(start, contentLength - 1)
            }
            val start = startRaw.toLongOrNull() ?: return null
            val end = if (endRaw.isEmpty()) LENGTH_UNSET else endRaw.toLongOrNull() ?: return null
            return longArrayOf(start, end)
        }

        /** LAN IPv4 to bind, or null; loopback is not a fallback because a 127.0.0.1 URL is unreachable from the receiver. */
        fun resolveBindHost(context: Context, receiverHost: String? = null): String? =
            detectLanIp(context, receiverHost).takeIf { it != LOOPBACK }

        private fun detectLanIp(context: Context, receiverHost: String?): String {
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val localNetwork = LocalCastNetwork.select(cm, receiverHost)
                cm?.getLinkProperties(localNetwork)?.linkAddresses?.firstOrNull {
                    it.address is Inet4Address && !it.address.isLoopbackAddress
                }?.address?.hostAddress?.let { return it }
                val ifaceName = cm?.getLinkProperties(cm.activeNetwork)?.interfaceName
                if (ifaceName != null && !isTunnel(ifaceName)) {
                    ipv4Of(ifaceName)?.let { return it }
                }
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return LOOPBACK
                var fallback: String? = null
                while (ifaces.hasMoreElements()) {
                    val network = ifaces.nextElement()
                    if (!network.isUp || network.isLoopback) continue
                    val name = network.displayName ?: continue
                    if (isTunnel(name)) continue
                    val addrs = network.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (name.contains("wlan", true) || name.contains("eth", true) ||
                                name.startsWith("ap") || name.startsWith("en")
                            ) {
                                return ip
                            }
                            if (fallback == null) fallback = ip
                        }
                    }
                }
                return fallback ?: LOOPBACK
            } catch (_: Exception) {
                return LOOPBACK
            }
        }

        private fun ipv4Of(ifaceName: String): String? {
            val network = NetworkInterface.getByName(ifaceName) ?: return null
            val addrs = network.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress) return addr.hostAddress
            }
            return null
        }

        private fun isTunnel(name: String): Boolean {
            val n = name.lowercase()
            // "tap" too: TAP interfaces are virtual (VPN bridges), not LAN adapters.
            return n.startsWith("tun") || n.startsWith("tap") || n.startsWith("ppp") ||
                n.startsWith("wg") || n.contains("vpn") || n.startsWith("rmnet")
        }
    }
}
