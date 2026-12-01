package com.hhst.youtubelite.data.media

import androidx.activity.ComponentActivity
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.TestJson
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Cache
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Test-only copy of the draft cache owner; installed app/main sources are unchanged. */
class ActionInterpreterProtocolAndroidTest {
    @get:Rule val foreground = ActivityScenarioRule(ComponentActivity::class.java)
    private val script = "https://www.google.com/js/th/abcdefghijklmnop.js"
    private val actual = "https://www.google.com/js/th/fNEcmtENESnIjy2AD1K5nOvWjmOOVLlCMb5QAaKlXs0.js"
    private val body = "function example(){return '" + "a".repeat(64 * 1024) + "';}"
    private class Fixture : NanoHTTPD("127.0.0.1", 0), AutoCloseable {
        val requests = CopyOnWriteArrayList<Map<String, String>>()
        var answer: (Map<String, String>) -> Triple<Int, Map<String, String>, ByteArray> =
            { Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "public,max-age=60"), "ok".toByteArray()) }
        init { start(SOCKET_READ_TIMEOUT, true) }
        override fun serve(session: IHTTPSession): Response {
            val request = session.headers + mapOf("path" to session.uri, "method" to session.method.name)
            requests += request
            val (status, headers, bytes) = answer(request)
            val mime = headers["Content-Type"] ?: "text/javascript"
            val response = if (headers["Fixture-Chunked"] == "1")
                newChunkedResponse(Response.Status.OK, mime, ByteArrayInputStream(bytes))
            else newFixedLengthResponse(if (status == 304) Response.Status.NOT_MODIFIED else Response.Status.OK,
                mime, ByteArrayInputStream(if (status == 304) byteArrayOf() else bytes), if (status == 304) 0 else bytes.size.toLong())
            headers.filterKeys { it !in setOf("Content-Type", "Fixture-Chunked") }.forEach(response::addHeader)
            return response
        }
        val rewrite = Interceptor { chain ->
            val request = chain.request()
            chain.proceed(request.newBuilder().url("http://127.0.0.1:$listeningPort" + request.url.encodedPath).build())
        }
        override fun close() = stop()
    }
    @Test fun androidCacheContractsAndActualPublicHttpsGet(): Unit = runBlocking(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("network") == "1" && args.getString("interpreterCacheProtocol") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val run = args.getString("evidenceRun", "protocol")!!.also { require(it.matches(Regex("[A-Za-z0-9_-]+"))) }
        val out = File(context.filesDir, "action-interpreter-protocol/$run").apply { mkdirs() }
        check(!File(out, "result.json").exists()) { "Use a fresh evidence identity" }
        val cacheRoot = File(context.cacheDir, "action-interpreter-protocol-$run").apply { mkdirs() }
        val rows = mutableListOf<Map<String, Any?>>()
        fun save(complete: Boolean) = File(out, "result.json").writeText(TestJson.any(mapOf(
            "complete" to complete, "rows" to rows, "businessMutations" to 0,
            "helperLocation" to "app-main", "candidateRetained" to false, "performanceAccepted" to false,
            "accountDataCleared" to false, "televisionContacted" to false)))
        fun base() = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        fun read(http: OkHttpClient, url: String = script): String = http.newCall(
            Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()).execute().use {
            check(it.code == 200); requireNotNull(it.body).string()
        }
        fun owner(name: String, private: () -> Boolean = { false }) = ActionInterpreterHttp(base(), File(cacheRoot, name), private)
        fun row(name: String, details: Map<String, Any?> = emptyMap()) {
            rows += mapOf("name" to name, "passed" to true) + details; save(false)
        }
        save(false)
        Fixture().use { fixture ->
            fixture.answer = { Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "public,max-age=60"), body.toByteArray()) }
            val owner = owner("fresh"); val http = owner.client.newBuilder().addInterceptor(fixture.rewrite).build()
            check(read(http) == body && read(http) == body); check(fixture.requests.size == 1)
            owner.clear(); check(read(http) == body); check(fixture.requests.size == 2)
            row("freshReuseAndClear", mapOf("networkRequests" to 2)); owner.client.cache?.close()
        }
        for (variant in listOf("stock", "candidate")) Fixture().use { fixture ->
            fixture.answer = { request -> if (request["if-none-match"] == "\"v1\"")
                Triple(304, mapOf("ETag" to "\"v1\"", "Cache-Control" to "max-age=60"), byteArrayOf())
                else Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "max-age=0", "ETag" to "\"v1\""), body.toByteArray()) }
            val cache = if (variant == "stock") Cache(File(cacheRoot, "stock-304"), 1024 * 1024) else null
            val http = if (cache != null) base().newBuilder().cache(cache).addInterceptor(fixture.rewrite).build()
                else owner("candidate-304").client.newBuilder().addInterceptor(fixture.rewrite).build()
            repeat(3) { check(read(http) == body) }
            check(fixture.requests.size == 2) { "$variant: 304 refreshed lifetime was not reused" }
            row("$variant-304Refresh", mapOf("reads" to 3, "networkRequests" to fixture.requests.size))
            http.cache?.close()
        }
        for ((name, mime, control) in listOf(Triple("noStore", "text/javascript", "no-store"), Triple("html", "text/html", "max-age=60")))
            Fixture().use { fixture ->
                fixture.answer = { Triple(200, mapOf("Content-Type" to mime, "Cache-Control" to control), body.toByteArray()) }
                val owner = owner(name); val http = owner.client.newBuilder().addInterceptor(fixture.rewrite).build()
                check(read(http) == body && read(http) == body); check(fixture.requests.size == 2)
                row(name, mapOf("networkRequests" to 2)); owner.client.cache?.close()
            }
        Fixture().use { fixture ->
            val private = AtomicBoolean(false)
            fixture.answer = { request -> Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "max-age=60"),
                (if (request["cache-control"]?.contains("no-store") == true) "private" else "public").toByteArray()) }
            val owner = owner("private", private::get); val http = owner.client.newBuilder().addInterceptor(fixture.rewrite).build()
            check(read(http) == "public"); private.set(true)
            check(read(http) == "private" && read(http) == "private"); private.set(false)
            check(read(http) == "public" && fixture.requests.size == 3)
            row("privateBypass", mapOf("networkRequests" to 3)); owner.client.cache?.close()
        }
        Fixture().use { fixture ->
            fixture.answer = { Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "max-age=60",
                "Fixture-Chunked" to "1"), ByteArray(4 * 1024 * 1024 + 1024)) }
            val owner = owner("oversize"); val http = owner.client.newBuilder().addInterceptor(fixture.rewrite).build()
            repeat(2) { check(runCatching { read(http) }.exceptionOrNull() is IOException) }
            check(fixture.requests.size == 2)
            fixture.answer = { Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "max-age=60"), body.toByteArray()) }
            check(read(http) == body && read(http) == body); check(fixture.requests.size == 3)
            row("oversizeAbort", mapOf("invalidFetches" to 2, "recoveryFetches" to 1, "goodResponseReused" to true)); owner.client.cache?.close()
        }
        val owner = owner("actual-https")
        val calls = mutableListOf<Map<String, Any?>>()
        var first: String? = null
        repeat(2) { index ->
            owner.client.newCall(Request.Builder().url(actual).header("User-Agent", "Mozilla/5.0").build()).execute().use { response ->
                check(response.code == 200)
                val source = requireNotNull(response.body).string()
                check(source.isNotBlank() && source.length <= 4 * 1024 * 1024)
                val hash = MessageDigest.getInstance("SHA-256").digest(source.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
                if (index == 0) first = hash else check(first == hash)
                calls += mapOf("read" to index + 1, "cacheHit" to (response.cacheResponse != null),
                    "network" to (response.networkResponse != null), "bodyBytes" to source.toByteArray().size,
                    "sha256" to hash, "cacheControl" to response.header("Cache-Control"), "contentType" to response.header("Content-Type"))
            }
        }
        check(calls[0]["network"] == true && calls[1]["network"] == false)
        row("actualPublicHttps", mapOf("calls" to calls)); owner.client.cache?.close()
        save(true)
    }
}
