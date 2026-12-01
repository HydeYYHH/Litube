@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.cast

import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastRelayMinifiedAndroidTest {
    @Test fun metadataHeadStaysLocalAndUnknownMediaStreamsToEof() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        val http = OkHttpClient()
        origin().use { upstream ->
            withProxy(http, originUrl(upstream), 128) { url ->
                val target = URI(url)
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", target.port), 3_000)
                    socket.soTimeout = 5_000
                    val output = socket.getOutputStream()
                    val input = socket.getInputStream()
                    fun head(host: String): Map<String, String> {
                        val path = target.rawPath + target.rawQuery?.let { "?$it" }.orEmpty()
                        output.write(("HEAD $path HTTP/1.1\r\nHost: $host\r\n" +
                            "Accept-Encoding: gzip\r\nConnection: keep-alive\r\n\r\n")
                            .toByteArray(Charsets.US_ASCII))
                        output.flush()
                        return readHeaders(input)
                    }
                    val rejected = head("127.0.0.1:1")
                    assertEquals("403", rejected[":status"])
                    assertNull(rejected["content-encoding"])
                    assertNull(rejected["transfer-encoding"])
                    val accepted = head(target.rawAuthority)
                    assertEquals("200", accepted[":status"])
                    assertEquals("video/mp4", accepted["content-type"])
                    assertEquals("128", accepted["content-length"])
                    assertEquals("bytes", accepted["accept-ranges"])
                    assertNull(accepted["content-encoding"])
                    assertNull(accepted["transfer-encoding"])
                }
                assertNoConnection(upstream)
            }
        }
        val expected = ByteArray(2 * 1024 * 1024 + 37) { (it * 31).toByte() }
        origin().use { upstream ->
            val executor = Executors.newSingleThreadExecutor()
            val stopping = AtomicBoolean(false)
            val active = AtomicReference<Socket?>()
            upstream.soTimeout = 5_000
            val request = executor.submit<String> {
                val socket = upstream.accept()
                active.set(socket)
                try {
                    socket.use {
                        if (stopping.get()) throw IOException("Origin closed")
                        it.soTimeout = 5_000
                        val input = it.getInputStream()
                        val requestLine = readLine(input)
                        readHeaderFields(input)
                        it.getOutputStream().buffered().use { output ->
                            output.write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\n" +
                                "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n")
                                .toByteArray(Charsets.US_ASCII))
                            var offset = 0
                            while (offset < expected.size) {
                                val count = minOf(997, expected.size - offset)
                                output.write((count.toString(16) + "\r\n").toByteArray(Charsets.US_ASCII))
                                output.write(expected, offset, count)
                                output.write("\r\n".toByteArray(Charsets.US_ASCII))
                                offset += count
                            }
                            output.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                            output.flush()
                        }
                        requestLine
                    }
                } finally {
                    active.compareAndSet(socket, null)
                }
            }
            try {
                withProxy(http, originUrl(upstream), -1) { url ->
                    val connection = URI(url).toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
                    try {
                        connection.connectTimeout = 5_000
                        connection.readTimeout = 10_000
                        connection.requestMethod = "GET"
                        assertEquals(200, connection.responseCode)
                        assertEquals("video/mp4", connection.getHeaderField("Content-Type"))
                        assertEquals("chunked", connection.getHeaderField("Transfer-Encoding"))
                        assertNull(connection.getHeaderField("Content-Length"))
                        assertNull(connection.getHeaderField("Content-Range"))
                        connection.inputStream.use { assertArrayEquals(expected, it.readBytes()) }
                    } finally {
                        connection.disconnect()
                    }
                    assertEquals("GET /media HTTP/1.1", request.get(3, TimeUnit.SECONDS))
                    assertNoConnection(upstream)
                }
            } finally {
                stopping.set(true)
                try {
                    upstream.close()
                } finally {
                    try {
                        active.getAndSet(null)?.close()
                    } finally {
                        request.cancel(true)
                        executor.shutdownNow()
                        check(executor.awaitTermination(3, TimeUnit.SECONDS)) { "Origin worker did not stop" }
                    }
                }
            }
        }
    }

    private fun origin() = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))

    private fun originUrl(origin: ServerSocket) = "http://127.0.0.1:${origin.localPort}/media"

    private fun assertNoConnection(origin: ServerSocket) {
        origin.soTimeout = 250
        try {
            origin.accept().use { throw AssertionError("Unexpected origin connection") }
        } catch (_: SocketTimeoutException) {
            // The accept deadline verifies that no upstream request reached the listener.
        }
    }

    private fun readHeaders(input: InputStream): Map<String, String> {
        val status = readLine(input).split(' ', limit = 3)
        assertEquals("HTTP/1.1", status.firstOrNull())
        assertEquals(3, status.size)
        return readHeaderFields(input) + (":status" to status[1])
    }

    private fun readHeaderFields(input: InputStream): Map<String, String> {
        val headers = linkedMapOf<String, String>()
        repeat(64) {
            val line = readLine(input)
            if (line.isEmpty()) return headers
            val separator = line.indexOf(':')
            if (separator <= 0) throw IOException("Invalid HTTP header")
            headers[line.substring(0, separator).lowercase(Locale.ROOT)] = line.substring(separator + 1).trim()
        }
        throw IOException("Too many HTTP headers")
    }

    private fun readLine(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        repeat(8_192) {
            when (val next = input.read()) {
                -1 -> throw IOException("Unexpected HTTP EOF")
                10 -> return bytes.toString("US-ASCII").removeSuffix("\r")
                else -> bytes.write(next)
            }
        }
        throw IOException("HTTP line too long")
    }

    private fun withProxy(http: OkHttpClient, originUrl: String, length: Long, check: (String) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val proxy = LocalStreamProxy(context, http, 0, "127.0.0.1", null)
        try {
            proxy.configure(
                manifestXml = null,
                videoTitle = "Relay fixture",
                videoId = "relay-r8-fixture",
                videoUrl = originUrl,
                videoMime = "video/mp4",
                audioUrl = null,
                audioMime = null,
                video = LocalStreamProxy.StreamRanges(-1, -1, length),
                audio = null,
                videoItag = null,
                audioItag = null,
                generation = null,
                videoRequestPlan = null,
                audioRequestPlan = null,
            )
            proxy.start()
            check(proxy.proxyUrl("/stream/v?g=${proxy.currentConfigId()}"))
        } finally {
            proxy.stop()
        }
    }
}
