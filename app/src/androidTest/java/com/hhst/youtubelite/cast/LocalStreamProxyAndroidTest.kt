@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.cast

import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalStreamProxyAndroidTest {
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .callTimeout(5, TimeUnit.SECONDS).build()

    @Test fun knownLengthHeadNeverContactsAnUnresponsiveUpstream() {
        MockWebServer().use { upstream ->
            upstream.start()
            upstream.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            withProxy(upstream, contentLength = 64, mime = "video/webm") { proxy ->
                val originalUrl = streamUrl(proxy)
                fun head(range: String?, length: Long, contentRange: String?) {
                    val request = Request.Builder().url(originalUrl).head().apply {
                        range?.let { header("Range", it) }
                    }.build()
                    client.newCall(request).execute().use { response ->
                        assertEquals(if (range == null) 200 else 206, response.code)
                        assertEquals(length.toString(), response.header("Content-Length"))
                        assertEquals("video/webm", response.header("Content-Type"))
                        assertEquals("bytes", response.header("Accept-Ranges"))
                        assertEquals(contentRange, response.header("Content-Range"))
                        assertEquals(0, requireNotNull(response.body).bytes().size)
                    }
                }
                client.newCall(Request.Builder().url(originalUrl).head().header("Host", "127.0.0.1:1").build())
                    .execute().use { response ->
                        assertEquals(403, response.code)
                        assertNull(response.header("Content-Encoding"))
                    }
                // Reuse the connection after a validation error as a real receiver does.
                head(null, 64, null)
                head("bytes=5-12", 8, "bytes 5-12/64")
                head("bytes=60-", 4, "bytes 60-63/64")
                head("bytes=-5", 5, "bytes 59-63/64")
                head("bytes=0-${Long.MAX_VALUE}", 64, "bytes 0-63/64")
                for (end in listOf("abc", "9223372036854775808", "-1", "+12")) {
                    val range = "bytes=5-$end"
                    client.newCall(Request.Builder().url(originalUrl).head().header("Range", range).build())
                        .execute().use { assertEquals("An invalid end must not become an open range: $range", 416, it.code) }
                }
                client.newCall(Request.Builder().url(originalUrl).head().header("Range", "bytes=64-").build())
                    .execute().use { assertEquals(416, it.code) }
                configure(proxy, upstream, contentLength = 128, mime = "video/webm")
                client.newCall(Request.Builder().url(originalUrl).head().build()).execute().use {
                    assertEquals("Reconfiguration must retire the old stream URL", 403, it.code)
                }
                client.newCall(Request.Builder().url(streamUrl(proxy)).head().build()).execute().use {
                    assertEquals(200, it.code)
                    assertEquals("128", it.header("Content-Length"))
                }
                assertEquals("HEAD must not open even a nonresponding media origin", 0, upstream.requestCount)
            }
        }
    }

    @Test fun unknownLengthChunkedBodyIsForwardedUntilItsRealEof() {
        val bytes = ByteArray(32_791) { (it * 31).toByte() }
        MockWebServer().use { upstream ->
            upstream.start()
            upstream.enqueue(chunked(bytes))
            withProxy(upstream, contentLength = -1) { proxy ->
                client.newCall(Request.Builder().url(streamUrl(proxy)).build()).execute().use { response ->
                    assertEquals(200, response.code)
                    assertEquals("video/mp4", response.header("Content-Type"))
                    assertEquals("chunked", response.header("Transfer-Encoding"))
                    assertNull("Unknown length must not be advertised as zero", response.header("Content-Length"))
                    assertNull(response.header("Content-Range"))
                    assertArrayEquals(bytes, requireNotNull(response.body).bytes())
                }
                assertEquals(1, upstream.requestCount)
                assertEquals("GET", upstream.takeRequest().method)
            }

            val bodyReadStarted = CountDownLatch(1)
            val releaseBody = CountDownLatch(1)
            val slowOrigin = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                val body = requireNotNull(response.body)
                val gatedSource = object : ForwardingSource(body.source()) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        bodyReadStarted.countDown()
                        if (!releaseBody.await(10, TimeUnit.SECONDS)) throw IOException("Fixture body was not released")
                        return super.read(sink, byteCount)
                    }
                }.buffer()
                response.newBuilder().body(object : ResponseBody() {
                    override fun contentType() = body.contentType()
                    override fun contentLength() = body.contentLength()
                    override fun source() = gatedSource
                }).build()
            }.build()
            upstream.enqueue(chunked(bytes))
            try {
                withProxy(upstream, contentLength = -1, upstreamHttp = slowOrigin) { proxy ->
                    client.newCall(Request.Builder().url(streamUrl(proxy)).header("Range", "bytes=0-").build())
                        .execute().use { response ->
                            assertEquals(200, response.code)
                            assertNull(response.header("Content-Range"))
                            assertNull(response.header("Content-Length"))
                            assertEquals("chunked", response.header("Transfer-Encoding"))
                            assertTrue("The origin body must be held while the receiver already has headers",
                                bodyReadStarted.await(5, TimeUnit.SECONDS))
                            assertEquals(1L, releaseBody.count)
                            releaseBody.countDown()
                            assertArrayEquals(bytes, requireNotNull(response.body).bytes())
                        }
                    assertEquals(2, upstream.requestCount)
                    assertEquals("GET", upstream.takeRequest().method)
                }
            } finally {
                releaseBody.countDown()
            }
        }
    }

    @Test fun aFiniteRangeWithUnknownTotalDoesNotInventTheRepresentationLength() {
        val bytes = ByteArray(64) { it.toByte() }
        val rangeBytes = bytes.copyOfRange(5, 13)
        val tail = ByteArray(10) { (490 + it).toByte() }
        MockWebServer().use { upstream ->
            upstream.start()
            upstream.enqueue(chunked(rangeBytes).setResponseCode(206).setHeader("Content-Range", "bytes 5-12/*"))
            upstream.enqueue(chunked(bytes))
            upstream.enqueue(chunked(tail).setResponseCode(206).setHeader("Content-Range", "bytes 490-499/500"))
            withProxy(upstream, contentLength = -1) { proxy ->
                client.newCall(Request.Builder().url(streamUrl(proxy)).header("Range", "bytes=5-12").build())
                    .execute().use { response ->
                        assertEquals(206, response.code)
                        assertEquals("bytes 5-12/*", response.header("Content-Range"))
                        assertEquals("8", response.header("Content-Length"))
                        assertArrayEquals(rangeBytes, requireNotNull(response.body).bytes())
                    }
                client.newCall(Request.Builder().url(streamUrl(proxy)).build()).execute().use { response ->
                    assertEquals(200, response.code)
                    assertNull("A range window must not become the full object's length", response.header("Content-Length"))
                    assertEquals("chunked", response.header("Transfer-Encoding"))
                    assertArrayEquals(bytes, requireNotNull(response.body).bytes())
                }
                configure(proxy, upstream, contentLength = -1, mime = "video/mp4")
                client.newCall(Request.Builder().url(streamUrl(proxy)).header("Range", "bytes=490-999").build())
                    .execute().use { response ->
                        assertEquals(206, response.code)
                        assertEquals("A newly discovered EOF must shorten the advertised body", "10", response.header("Content-Length"))
                        assertEquals("bytes 490-499/500", response.header("Content-Range"))
                        assertArrayEquals(tail, requireNotNull(response.body).bytes())
                    }
                client.newCall(Request.Builder().url(streamUrl(proxy)).head().build()).execute().use { response ->
                    assertEquals(200, response.code)
                    assertEquals("The validated full size should serve subsequent HEAD locally", "500", response.header("Content-Length"))
                }
                assertEquals(3, upstream.requestCount)
                assertEquals("bytes=5-12", upstream.takeRequest().getHeader("Range"))
                assertEquals("GET", upstream.takeRequest().method)
                assertEquals("bytes=490-999", upstream.takeRequest().getHeader("Range"))
            }
        }
    }

    private fun chunked(bytes: ByteArray) = MockResponse().setHeader("Content-Type", "video/mp4")
        .setChunkedBody(Buffer().write(bytes), 997)

    private fun withProxy(upstream: MockWebServer, contentLength: Long, mime: String = "video/mp4",
        upstreamHttp: OkHttpClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build(),
        block: (LocalStreamProxy) -> Unit) {
        val proxy = LocalStreamProxy(InstrumentationRegistry.getInstrumentation().targetContext,
            upstreamHttp, advertisedHost = "127.0.0.1")
        try {
            configure(proxy, upstream, contentLength, mime)
            proxy.start()
            block(proxy)
        } finally {
            proxy.stop()
        }
    }

    private fun configure(proxy: LocalStreamProxy, upstream: MockWebServer, contentLength: Long, mime: String) {
        proxy.configure(null, "Proxy fixture", "local-proxy-fixture", upstream.url("/media").toString(), mime,
            null, null, LocalStreamProxy.StreamRanges(-1, -1, contentLength), null)
    }

    private fun streamUrl(proxy: LocalStreamProxy) = proxy.proxyUrl("/stream/v?g=${proxy.currentConfigId()}")
}
