package com.hhst.youtubelite.data.media
import java.util.zip.GZIPOutputStream

import com.liskovsoft.youtubeapi.videoinfo.V2.HttpReply
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream

/** Cache revalidation uses Android's cache implementation in the instrumentation suite. */
class ActionInterpreterHttpTest {
    @get:Rule val temporary = TemporaryFolder()
    private val script = "https://www.google.com/js/th/abcdefghijklmnop.js"
    private val body = "function example(){return '" + "a".repeat(64 * 1024) + "';}"
    private class Fixture : AutoCloseable {
        val requests = CopyOnWriteArrayList<Map<String, String>>()
        val server = MockWebServer()
        var respond: (Map<String, String>) -> Triple<Int, Map<String, String>, ByteArray> =
            { Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "public,max-age=60"), "ok".toByteArray()) }
        init {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val headers = request.headers.toMultimap().mapKeys { it.key.lowercase() }.mapValues { it.value.joinToString() } +
                        mapOf("path" to request.path.orEmpty(), "method" to request.method.orEmpty())
                    requests += headers
                    val (status, values, bytes) = respond(headers)
                    return MockResponse().setResponseCode(status).apply {
                        if (values["Fixture-Chunked"] == "1") setChunkedBody(Buffer().write(bytes), 2048)
                        else setBody(Buffer().write(if (status == 304) byteArrayOf() else bytes))
                        values.filterKeys { it != "Fixture-Chunked" }.forEach { (key, value) -> setHeader(key, value) }
                    }
                }
            }
            server.start()
        }
        val address get() = server.url("/").toString().trimEnd('/')
        val rewrite = Interceptor { chain ->
            val original = chain.request()
            chain.proceed(original.newBuilder().url(address + original.url.encodedPath).build())
        }
        override fun close() = server.shutdown()
    }
    private fun base() = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
    private suspend fun script(client: MediaClient, url: String = script): HttpReply =
        client.write { _, http -> http.execute(HttpRequest("GET", url, mapOf("User-Agent" to "fixture"))) }

    @Test fun onlyPublicVersionedHttpsInterpreterGetsAreEligible() {
        assertTrue(ActionInterpreterHttp.eligible(HttpRequest("GET", script)))
        for (url in listOf(script.replace("https:", "http:"), script + "?account=1", script + "#fragment",
                script.replace("www.google.com", "evil.example"), script.replace("www.google.com", "www.google.com:8443"),
                script.replace("/js/th/", "/personal/"), script.replace("abcdefghijklmnop.js", "short.js"),
                script.replace("www.google.com", "user:password@www.google.com")))
            assertFalse(url, ActionInterpreterHttp.eligible(HttpRequest("GET", url)))
        for (header in listOf("Cookie", "AUTHORIZATION", "range"))
            assertFalse(ActionInterpreterHttp.eligible(HttpRequest("GET", script, mapOf(header to "fixture"))))
        assertFalse(ActionInterpreterHttp.eligible(HttpRequest("POST", script)))
    }

    @Test fun writesReuseTheExactPublicScriptAndClearForcesAFreshDownload(): Unit = runBlocking {
        Fixture().use { fixture ->
            fixture.respond = { Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "public,max-age=60"), body.toByteArray()) }
            val owner = ActionInterpreterHttp(base(), temporary.newFolder(), { false })
            val client = MediaClient(base(), owner.client.newBuilder().addInterceptor(fixture.rewrite).build())
            assertEquals(body, script(client).body); assertEquals(body, script(client).body)
            assertEquals(1, fixture.requests.size)
            owner.clear(); assertEquals(body, script(client).body); assertEquals(2, fixture.requests.size)
            owner.client.cache?.close()
        }
    }

    @Test fun privateBrowsingBypassesThePublicCacheAndNeverStoresItsResponse(): Unit = runBlocking {
        Fixture().use { fixture ->
            val private = AtomicBoolean(false)
            fixture.respond = { request -> Triple(200,
                mapOf("Content-Type" to "text/javascript", "Cache-Control" to "public,max-age=60"),
                (if (request["cache-control"]?.contains("no-store") == true) "private-response" else "public-response").toByteArray()) }
            val owner = ActionInterpreterHttp(base(), temporary.newFolder(), private::get)
            val client = MediaClient(base(), owner.client.newBuilder().addInterceptor(fixture.rewrite).build())
            assertEquals("public-response", script(client).body)
            private.set(true)
            assertEquals("private-response", script(client).body); assertEquals("private-response", script(client).body)
            private.set(false); assertEquals("public-response", script(client).body)
            assertEquals(3, fixture.requests.size); owner.client.cache?.close()
        }
    }

    @Test fun serverNoStoreAndRejectedHtmlAreNotReused(): Unit = runBlocking {
        for ((type, control) in listOf("text/javascript" to "no-store", "text/html" to "public,max-age=60")) {
            Fixture().use { fixture ->
                fixture.respond = { Triple(200, mapOf("Content-Type" to type, "Cache-Control" to control), body.toByteArray()) }
                val owner = ActionInterpreterHttp(base(), temporary.newFolder(), { false })
                val client = MediaClient(base(), owner.client.newBuilder().addInterceptor(fixture.rewrite).build())
                assertEquals(body, script(client).body); assertEquals(body, script(client).body)
                assertEquals(2, fixture.requests.size); owner.client.cache?.close()
            }
        }
    }

    @Test fun unknownLengthOversizeResponseAbortsTheCacheWrite(): Unit = runBlocking {
        Fixture().use { fixture ->
            fixture.respond = { Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "max-age=60",
                "Fixture-Chunked" to "1"), ByteArray(4 * 1024 * 1024 + 1024)) }
            val owner = ActionInterpreterHttp(base(), temporary.newFolder(), { false })
            val client = MediaClient(base(), owner.client.newBuilder().addInterceptor(fixture.rewrite).build())
            repeat(2) { assertTrue(runCatching { script(client) }.exceptionOrNull() is MediaException) }
            assertEquals(2, fixture.requests.size); owner.client.cache?.close()
        }
    }

    @Test fun decodedGzipOversizeIsRejectedAndDoesNotPoisonTheNextResponse(): Unit = runBlocking {
        Fixture().use { fixture ->
            val compressed = ByteArrayOutputStream().also { output ->
                GZIPOutputStream(output).use { it.write(ByteArray(4 * 1024 * 1024 + 1024)) }
            }.toByteArray()
            fixture.respond = { Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "max-age=60",
                "Content-Encoding" to "gzip"), compressed) }
            val owner = ActionInterpreterHttp(base(), temporary.newFolder(), { false })
            val client = MediaClient(base(), owner.client.newBuilder().addInterceptor(fixture.rewrite).build())
            repeat(2) { assertTrue("Decoded gzip must be bounded", runCatching { script(client) }.exceptionOrNull() is MediaException) }
            assertEquals(2, fixture.requests.size)
            fixture.respond = { Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "max-age=60"), body.toByteArray()) }
            assertEquals(body, script(client).body); assertEquals(body, script(client).body)
            assertEquals(3, fixture.requests.size); owner.client.cache?.close()
        }
    }

    @Test fun changingTheVersionUrlNeverReusesAnotherScriptBody(): Unit = runBlocking {
        Fixture().use { fixture ->
            fixture.respond = { request -> Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "max-age=60"),
                (if (request["path"]!!.contains("abcdefghijklmnop")) "version-one" else "version-two").toByteArray()) }
            val owner = ActionInterpreterHttp(base(), temporary.newFolder(), { false })
            val client = MediaClient(base(), owner.client.newBuilder().addInterceptor(fixture.rewrite).build())
            val second = script.replace("abcdefghijklmnop", "bcdefghijklmnopq")
            assertEquals("version-one", script(client).body); assertEquals("version-two", script(client, second).body)
            assertEquals("version-one", script(client).body); assertEquals("version-two", script(client, second).body)
            assertEquals(2, fixture.requests.size); owner.client.cache?.close()
        }
    }

    @Test fun corruptGzipIsNotPublishedAndTheNextGoodScriptRecovers(): Unit = runBlocking {
        Fixture().use { fixture ->
            val compressed = ByteArrayOutputStream().also { output ->
                GZIPOutputStream(output).use { it.write(body.toByteArray()) }
            }.toByteArray()
            compressed[compressed.size - 8] = (compressed[compressed.size - 8].toInt() xor 1).toByte()
            fixture.respond = { Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "max-age=60",
                "Content-Encoding" to "gzip"), compressed) }
            val owner = ActionInterpreterHttp(base(), temporary.newFolder(), { false })
            val client = MediaClient(base(), owner.client.newBuilder().addInterceptor(fixture.rewrite).build())
            assertTrue(runCatching { script(client) }.exceptionOrNull() is MediaException)
            fixture.respond = { Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "max-age=60"), body.toByteArray()) }
            assertEquals(body, script(client).body); assertEquals(body, script(client).body)
            assertEquals(2, fixture.requests.size); owner.client.cache?.close()
        }
    }

    private fun brotliUncompressed(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(raw.size + 5)
        val lenMinus1 = raw.size - 1
        // RFC 7932 Section 9.2: WBITS=16 (0), ISLAST=0 (0), canonical MNIBBLES, MLEN-1, ISUNCOMPRESSED=1, zero-pad.
        if (lenMinus1 <= 0xFFFF) {
            val header = (lenMinus1 shl 4) or (1 shl 20)
            out.write(header and 0xFF)
            out.write((header ushr 8) and 0xFF)
            out.write((header ushr 16) and 0xFF)
        } else if (lenMinus1 <= 0xFFFFF) {
            val header = (0b01 shl 2) or (lenMinus1 shl 4) or (1 shl 24)
            out.write(header and 0xFF)
            out.write((header ushr 8) and 0xFF)
            out.write((header ushr 16) and 0xFF)
            out.write((header ushr 24) and 0xFF)
        } else {
            val header = (0b10 shl 2) or (lenMinus1 shl 4) or (1 shl 28)
            out.write(header and 0xFF)
            out.write((header ushr 8) and 0xFF)
            out.write((header ushr 16) and 0xFF)
            out.write((header ushr 24) and 0xFF)
        }
        out.write(raw)
        out.write(0x03) // ISLAST=1, ISLASTEMPTY=1
        return out.toByteArray()
    }

    @Test fun brotliEncodedScriptIsDecodedCachedAndOversizeBounded(): Unit = runBlocking {
        Fixture().use { fixture ->
            val compressed = brotliUncompressed(body.toByteArray())
            fixture.respond = {
                Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "public,max-age=60",
                    "Content-Encoding" to "br"), compressed)
            }
            val owner = ActionInterpreterHttp(base(), temporary.newFolder(), { false })
            val client = MediaClient(base(), owner.client.newBuilder().addInterceptor(fixture.rewrite).build())
            assertEquals(body, script(client).body)
            assertEquals(body, script(client).body)
            assertEquals("Brotli response must be cached and reused", 1, fixture.requests.size)

            val oversize = brotliUncompressed(ByteArray(4 * 1024 * 1024 + 1024) { 'x'.code.toByte() })
            val second = script.replace("abcdefghijklmnop", "bcdefghijklmnopq")
            fixture.respond = {
                Triple(200, mapOf("Content-Type" to "text/javascript", "Cache-Control" to "public,max-age=60",
                    "Content-Encoding" to "br"), oversize)
            }
            assertTrue(runCatching { script(client, second) }.exceptionOrNull() is MediaException)
            owner.client.cache?.close()
        }
    }
}
