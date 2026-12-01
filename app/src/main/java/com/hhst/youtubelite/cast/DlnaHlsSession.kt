package com.hhst.youtubelite.cast

import com.hhst.youtubelite.core.readCancellable
import com.hhst.youtubelite.extractor.MediaRange
import com.hhst.youtubelite.extractor.MediaRequestPlan
import com.hhst.youtubelite.extractor.YoutubeMediaRequests
import java.io.Closeable
import java.io.IOException
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** One finite HLS presentation. The LAN never receives remote URLs or an arbitrary URL parameter. */
internal class DlnaHlsSession(
    http: OkHttpClient,
    private val mediaRequests: YoutubeMediaRequests?,
    private val plan: MediaRequestPlan?,
    private val masterUrl: String,
    private val userAgent: String,
    private val localUrl: (String) -> String,
    private val current: () -> Boolean,
) : Closeable {
    init { require(plan == null || mediaRequests != null) }
    data class Resource(val token: String, val url: String, val playlist: Boolean)
    private val client = http.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(10, TimeUnit.SECONDS).apply {
            if (mediaRequests != null) addInterceptor(mediaRequests.interceptor())
        }.build()
    private val lock = Any()
    private var open = true
    private val calls = mutableSetOf<Call>()
    private val resources = linkedMapOf<String, Resource>()
    private val tokens = mutableMapOf<Pair<String, Boolean>, String>()
    private val cache = LinkedHashMap<String, String>(16, .75f, true)
    private var cacheBytes = 0
    @Volatile private var master: String? = null

    suspend fun prepare(quality: String?): DlnaHlsPlaylist.Variant = try {
        val parsed = DlnaHlsPlaylist.parse(masterUrl, readAsync(masterUrl))
        val requested = quality?.let { QUALITY.matchEntire(it) }
        val variant = requested?.let { parsed.select(it.groupValues[1].toInt(), it.groupValues[2].toDoubleOrNull()) }
            ?: parsed.select(automaticCap = requested?.groupValues?.get(1)?.toInt() ?: 1080)
            ?: throw IOException("HLS_NO_COMPATIBLE_VIDEO")
        val selected = parsed.selectedMaster(variant, ::register)
        // Validate finite video + default audio; other renditions stay demand-loaded.
        val primary = (listOf(variant.url) + listOfNotNull(parsed.defaultAudioUrl(variant))).distinct()
        coroutineScope {
            primary.map { url -> async {
                val token = synchronized(lock) { tokens[url to true] } ?: throw IOException("HLS_RENDITION_MISSING")
                remember(token, rewriteLeaf(url, readAsync(url)))
            } }.forEach { it.await() }
        }
        ensureCurrent()
        synchronized(lock) {
            if (!open || !current()) throw IOException("HLS_SESSION_RETIRED")
            master = selected
        }
        variant
    } catch (error: Throwable) {
        close()
        if (error !is CancellationException && error !is IOException && error !is Error)
            throw IOException("HLS_INVALID_PRESENTATION", error)
        throw error
    }

    fun resource(token: String): Resource? {
        ensureCurrent()
        return synchronized(lock) { resources[token] }
    }

    /** Called on a bounded proxy worker. Only previously declared playlist tokens can fetch a document. */
    fun playlist(token: String): String? {
        ensureCurrent()
        if (token == MASTER) return master
        val resource = resource(token)?.takeIf { it.playlist } ?: return null
        synchronized(lock) { cache[token] }?.let { return it }
        val call = call(resource.url)
        return try {
            call.execute().use { response ->
                rewriteLeaf(resource.url, readDocument(response)).also { remember(token, it) }
            }
        } finally { synchronized(lock) { calls.remove(call) } }
    }

    private fun rewriteLeaf(url: String, body: String): String {
        val lines = body.lineSequence().map(String::trim).toList()
        if (lines.none { it == "#EXT-X-ENDLIST" } || lines.any { it.startsWith("#EXT-X-STREAM-INF:") })
            throw IOException("HLS_FINITE_RENDITION_REQUIRED")
        return DlnaHlsPlaylist.relayMedia(url, body, ::register)
    }

    private fun register(url: String, playlist: Boolean): String {
        ensureCurrent()
        val base = URI(masterUrl)
        val target = URI(url)
        val sameOrigin = base.scheme.equals(target.scheme, true) && base.host.equals(target.host, true) && base.port == target.port
        val youtubeCdn = base.scheme == "https" && base.host?.endsWith(".googlevideo.com", true) == true &&
            target.scheme == "https" && target.host?.endsWith(".googlevideo.com", true) == true && target.port in setOf(-1, 443)
        if ((!sameOrigin && !youtubeCdn) || target.userInfo != null || target.fragment != null || url.length > 8192)
            throw IOException("HLS_RESOURCE_ORIGIN")
        val token = synchronized(lock) {
            if (!open || !current()) throw IOException("HLS_SESSION_RETIRED")
            tokens[url to playlist] ?: run {
                if (resources.size >= RESOURCE_LIMIT) throw IOException("HLS_RESOURCE_LIMIT")
                val token = UUID.randomUUID().toString().replace("-", "") + if (playlist) ".m3u8" else ""
                resources[token] = Resource(token, url, playlist)
                tokens[url to playlist] = token
                token
            }
        }
        return localUrl(token)
    }

    private fun remember(token: String, body: String) {
        ensureCurrent()
        val size = body.toByteArray(Charsets.UTF_8).size
        if (size > DOCUMENT_LIMIT) throw IOException("HLS_DOCUMENT_LIMIT")
        synchronized(lock) {
            if (!open || !current()) throw IOException("HLS_SESSION_RETIRED")
            cache.remove(token)?.let { cacheBytes -= it.toByteArray(Charsets.UTF_8).size }
            while (cacheBytes + size > CACHE_LIMIT && cache.isNotEmpty()) {
                val entry = cache.entries.iterator()
                cacheBytes -= entry.next().value.toByteArray(Charsets.UTF_8).size
                entry.remove()
            }
            cache[token] = body
            cacheBytes += size
        }
    }

    private fun call(url: String): Call {
        ensureCurrent()
        val request = if (mediaRequests != null && plan != null)
            mediaRequests.build(url, plan, range = MediaRange.NONE)
        else Request.Builder().url(url).header("User-Agent", userAgent).get().build()
        val call = client.newCall(request)
        synchronized(lock) {
            if (!open || !current()) { call.cancel(); throw IOException("HLS_SESSION_RETIRED") }
            calls += call
        }
        return call
    }

    private suspend fun readAsync(url: String): String {
        val call = call(url)
        return try { call.readCancellable(::readDocument) }
        finally { synchronized(lock) { calls.remove(call) } }
    }

    private fun readDocument(response: Response): String {
        ensureCurrent()
        if (!response.isSuccessful) throw IOException("HLS_HTTP_${response.code}")
        val source = response.body?.source() ?: throw IOException("HLS_EMPTY_DOCUMENT")
        if (source.request(DOCUMENT_LIMIT + 1L)) throw IOException("HLS_DOCUMENT_LIMIT")
        return source.readUtf8().also { ensureCurrent() }
    }

    private fun ensureCurrent() {
        if (!synchronized(lock) { open } || !current() || plan != null && mediaRequests?.isCurrent(plan) == false)
            throw IOException("HLS_SESSION_RETIRED")
    }

    override fun close() {
        val pending = synchronized(lock) {
            open = false
            master = null
            cache.clear()
            cacheBytes = 0
            calls.toList().also { calls.clear(); resources.clear(); tokens.clear() }
        }
        pending.forEach(Call::cancel)
    }

    companion object {
        const val MASTER = "master.m3u8"
        const val MIME = "application/vnd.apple.mpegurl"
        private const val DOCUMENT_LIMIT = 1024 * 1024
        private const val CACHE_LIMIT = 4 * DOCUMENT_LIMIT
        private const val RESOURCE_LIMIT = 4096
        private val QUALITY = Regex("(\\d+)p(\\d*)")
    }
}
