package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.extractor.YoutubeSessionProvider
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.IOException
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Protocol
import okhttp3.ResponseBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.Buffer
import okio.ForwardingSource
import okio.GzipSource
import okio.buffer
import okio.source
import org.brotli.dec.BrotliInputStream

/** Only versioned, public interpreter GETs use this bounded HTTP cache. */
internal class ActionInterpreterHttp(
    base: OkHttpClient,
    directory: File,
    privateBrowsing: () -> Boolean,
    private val sharedJsDir: File? = null,
) {
    private val storage = Cache(directory, 8L * 1024 * 1024)
    val client: OkHttpClient = base.newBuilder().cache(storage)
        .retryOnConnectionFailure(true).followRedirects(false).followSslRedirects(false)
        .addInterceptor { chain ->
            val original = chain.request()
            val canCache = eligible(original) && !privateBrowsing()
            if (canCache) {
                readSharedScript(original.url.toString())?.let { cachedJs ->
                    return@addInterceptor Response.Builder()
                        .request(original)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "application/javascript; charset=utf-8")
                        .body(cachedJs.toResponseBody(JS_MEDIA_TYPE))
                        .build()
                }
            }
            chain.proceed(if (!canCache)
                original.newBuilder().cacheControl(CacheControl.Builder().noStore().build()).build()
            else original)
        }
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val response = chain.proceed(request)
            val body = response.body
            if (response.code == 304 && response.headers("Set-Cookie").isEmpty()) return@addNetworkInterceptor response
            val encoding = response.header("Content-Encoding").orEmpty().lowercase()
            val javascript = body?.contentType()?.let { "${it.type}/${it.subtype}" } in
                setOf("text/javascript", "application/javascript", "application/x-javascript")
            if (response.code != 200 || !javascript || body == null || response.headers("Set-Cookie").isNotEmpty()
                || encoding !in setOf("", "identity", "gzip", "br"))
                return@addNetworkInterceptor response.newBuilder().header("Cache-Control", "no-store").build()
            val compressed = encoding == "gzip" || encoding == "br"
            if (!compressed && body.contentLength() > MAX_SCRIPT_BYTES) {
                response.close(); throw IOException("Attestation interpreter exceeds size limit")
            }
            val serverCacheControl = response.header("Cache-Control").orEmpty()
            val mirrorToShared = sharedJsDir != null && eligible(request) && !privateBrowsing() &&
                !serverCacheControl.contains("no-store", ignoreCase = true) &&
                !serverCacheControl.contains("private", ignoreCase = true)
            // Bound decoded bytes before CacheWritingSource; its abort contract then rejects oversized or corrupt compressed streams without publishing a completed cache entry.
            val decoded = when (encoding) {
                "gzip" -> GzipSource(body.source()).buffer()
                "br" -> BrotliInputStream(body.source().inputStream()).source().buffer()
                else -> body.source()
            }
            val sharedCopy = if (mirrorToShared) ByteArrayOutputStream() else null
            val source = object : ForwardingSource(decoded) {
                var bytes = 0L
                var failed = false
                override fun read(sink: Buffer, byteCount: Long): Long {
                    val beforeSize = sink.size
                    val count = try { super.read(sink, byteCount) } catch (io: IOException) {
                        failed = true
                        throw io
                    }
                    if (count > 0) {
                        bytes += count
                        if (bytes > MAX_SCRIPT_BYTES) {
                            failed = true
                            throw IOException("Attestation interpreter exceeds size limit")
                        }
                        if (sharedCopy != null) {
                            sink.copyTo(sharedCopy, beforeSize, count)
                        }
                    } else if (count == -1L && !failed && sharedCopy != null && bytes in 1L..MAX_SCRIPT_BYTES) {
                        writeSharedScript(request.url.toString(), sharedCopy.toString(Charsets.UTF_8.name()))
                    }
                    return count
                }
            }.buffer()
            response.newBuilder().apply {
                if (compressed) { removeHeader("Content-Encoding"); removeHeader("Content-Length") }
            }.body(object : ResponseBody() {
                override fun contentType() = body.contentType()
                override fun contentLength() = if (compressed) -1L else body.contentLength()
                override fun source() = source
            }).build()
        }.build()

    fun clear() {
        storage.evictAll()
        runCatching { sharedJsDir?.listFiles()?.forEach { it.delete() } }
    }

    private fun readSharedScript(url: String): String? {
        val dir = sharedJsDir ?: return null
        val file = File(dir, YoutubeSessionProvider.digest(url) + ".js")
        if (!file.isFile || file.length() !in 1L..MAX_SCRIPT_BYTES) return null
        return runCatching {
            file.setLastModified(System.currentTimeMillis())
            file.readText()
        }.getOrNull()
    }

    private fun writeSharedScript(url: String, script: String) {
        val dir = sharedJsDir ?: return
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, YoutubeSessionProvider.digest(url) + ".js")
            if (target.isFile && target.length() == script.length.toLong()) return@runCatching
            val tmp = File(dir, target.name + ".tmp")
            tmp.writeText(script)
            if (!tmp.renameTo(target)) tmp.delete()
        }
    }

    companion object {
        private const val MAX_SCRIPT_BYTES = 4L * 1024 * 1024
        private val JS_MEDIA_TYPE = "application/javascript; charset=utf-8".toMediaType()
        private val VERSIONED_PATH = Regex("/js/th/[A-Za-z0-9_-]{16,128}\\.js")
        fun eligible(request: HttpRequest): Boolean = request.method == "GET" && allowed(request.url, request.headers.keys)
        private fun eligible(request: Request): Boolean = request.method == "GET" && allowed(request.url.toString(), request.headers.names())
        private fun allowed(url: String, headers: Set<String>): Boolean {
            val target = url.toHttpUrlOrNull() ?: return false
            return target.isHttps && target.port == 443 && target.username.isEmpty() && target.password.isEmpty()
                && target.fragment == null && target.query == null
                && target.host in setOf("www.google.com", "www.gstatic.com", "www.youtube.com")
                && VERSIONED_PATH.matches(target.encodedPath)
                && headers.none { it.equals("Cookie", true) || it.equals("Authorization", true) || it.equals("Range", true) }
        }
    }
}
