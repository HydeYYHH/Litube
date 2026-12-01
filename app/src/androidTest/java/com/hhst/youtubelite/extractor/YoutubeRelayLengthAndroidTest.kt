package com.hhst.youtubelite.extractor

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.cast.LocalStreamProxy
import com.hhst.youtubelite.player.datasource.YoutubeHttpDataSource
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.Socket
import java.net.URI
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

/** Real HTTP range windows through the production data source and phone relay; no account required. */
@UnstableApi
class YoutubeRelayLengthAndroidTest {
    @Test fun croppedQueryWindowsKeepTheKnownWholeObjectLengthAcrossReopens() {
        exerciseCroppedSource(knownLength = true)
    }

    @Test fun croppedQueryWindowsDoNotInventAnUnknownWholeObjectLength() {
        exerciseCroppedSource(knownLength = false)
    }

    private fun exerciseCroppedSource(knownLength: Boolean) {
        val bytes = mediaBytes(WINDOW_BYTES + 131_071)
        CroppedOrigin(bytes).use { origin ->
            val http = OkHttpClient()
            val plan = plan(if (knownLength) bytes.size.toLong() else -1L)
            val source = source(http, plan)
            try {
                val resolved = source.open(DataSpec.Builder().setUri(origin.url).build())
                assertEquals(if (knownLength) bytes.size.toLong() else -1L, resolved)
                assertEquals(if (knownLength) bytes.size.toLong() else -1L, source.resourceLength)
                assertArrayEquals(bytes, readAll(source))
                assertEquals("The second native range must continue the same object", listOf(
                    "0-${WINDOW_BYTES - 1}",
                    "$WINDOW_BYTES-${if (knownLength) bytes.lastIndex else 2 * WINDOW_BYTES - 1}",
                ), origin.ranges.toList())
                assertEquals("A cropped response cannot replace the object length",
                    if (knownLength) bytes.size.toLong() else -1L, source.resourceLength)
            } finally {
                source.close()
                close(http)
            }
        }
    }

    @Test fun boundedCroppedReadSeparatesDeliveredBytesFromWholeObjectLength() {
        val bytes = mediaBytes(65_539)
        for (knownLength in listOf(true, false)) CroppedOrigin(bytes).use { origin ->
            val http = OkHttpClient()
            val source = source(http, plan(if (knownLength) bytes.size.toLong() else -1L))
            try {
                val start = 4_096
                val count = 8_192
                assertEquals(count.toLong(), source.open(DataSpec.Builder().setUri(origin.url)
                    .setPosition(start.toLong()).setLength(count.toLong()).build()))
                assertEquals(if (knownLength) bytes.size.toLong() else -1L, source.resourceLength)
                assertArrayEquals(bytes.copyOfRange(start, start + count), readAll(source))
                assertEquals(listOf("$start-${start + count - 1}"), origin.ranges.toList())
            } finally {
                source.close()
                close(http)
            }
        }
    }

    @Test fun ordinaryWholeResponsesDistinguishContentLengthFromChunkedUnknownLength() {
        val bytes = mediaBytes(65_539)
        val shorterBytes = mediaBytes(8_193)
        val origin = MockWebServer().apply {
            enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody(Buffer().write(bytes)))
            enqueue(MockResponse().setHeader("Content-Type", "video/mp4")
                .setChunkedBody(Buffer().write(shorterBytes), 4_096))
            this.start()
        }
        val http = OkHttpClient()
        val wholeUrl = origin.url("/whole").toString()
        val wholePlan = plan(bytes.size.toLong(), MediaRange.NONE)
        val source = YoutubeHttpDataSource.Factory(http, "relay-length-fixture")
            .setMediaRequests(YoutubeMediaRequests({ true }, ExtractionDiagnostics()))
            .setPlanResolver { url -> wholePlan.takeIf { url == wholeUrl } }
            .createDataSource()
        try {
            assertEquals(bytes.size.toLong(), source.open(DataSpec.Builder().setUri(wholeUrl).build()))
            assertEquals(bytes.size.toLong(), source.resourceLength)
            assertArrayEquals(bytes, readAll(source))
            source.close()
            assertEquals(C.LENGTH_UNSET.toLong(), source.open(DataSpec.Builder().setUri(origin.url("/chunked").toString()).build()))
            assertEquals("The previous open's total must not leak into a chunked object", -1L, source.resourceLength)
            assertArrayEquals("A shorter unplanned object must reach real EOF without the preceding planned window's budget",
                shorterBytes, readAll(source))
            assertEquals(2, origin.requestCount)
        } finally {
            source.close()
            close(http)
            origin.shutdown()
        }
    }

    @Test fun ordinaryPartialResponseReportsTheWholeObjectRatherThanTheRangeLength() {
        val bytes = mediaBytes(65_539)
        val start = 4_096
        val count = 8_192
        val origin = MockWebServer().apply {
            enqueue(MockResponse().setResponseCode(206).setHeader("Content-Type", "video/mp4")
                .setHeader("Content-Range", "bytes $start-${start + count - 1}/${bytes.size}")
                .setBody(Buffer().write(bytes, start, count)))
            this.start()
        }
        val http = OkHttpClient()
        val source = YoutubeHttpDataSource.Factory(http, "relay-length-fixture").createDataSource()
        try {
            assertEquals(count.toLong(), source.open(DataSpec.Builder().setUri(origin.url("/partial").toString())
                .setPosition(start.toLong()).setLength(count.toLong()).build()))
            assertEquals(bytes.size.toLong(), source.resourceLength)
            assertArrayEquals(bytes.copyOfRange(start, start + count), readAll(source))
            assertEquals("bytes=$start-${start + count - 1}", origin.takeRequest(1, TimeUnit.SECONDS)?.getHeader("Range"))
        } finally {
            source.close()
            close(http)
            origin.shutdown()
        }
    }

    @Test fun unplannedFiniteRangePastEofUsesTheActualResponseBytesWithoutInventingATotal() {
        val bytes = mediaBytes(12_288)
        val start = 4_096
        val available = bytes.size - start
        val requested = 16_384
        val requestedRange = "bytes=$start-${start + requested - 1}"
        val origin = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.getHeader("Range") != requestedRange) return MockResponse().setResponseCode(400)
                    return MockResponse().setResponseCode(206).setHeader("Content-Type", "video/mp4")
                        .setHeader("Content-Range", "bytes $start-${bytes.lastIndex}/*")
                        .setBody(Buffer().write(bytes, start, available))
                }
            }
            this.start()
        }
        val http = OkHttpClient()
        val source = YoutubeHttpDataSource.Factory(http, "relay-length-fixture").createDataSource()
        try {
            val url = origin.url("/finite-unknown-total").toString()
            assertEquals("A finite request is an upper bound, not proof of bytes remaining", available.toLong(),
                source.open(DataSpec.Builder().setUri(url).setPosition(start.toLong())
                    .setLength(requested.toLong()).build()))
            assertEquals("A partial response's byte count is not an object total", -1L, source.resourceLength)
            assertArrayEquals(bytes.copyOfRange(start, bytes.size), readAll(source))
            source.close()
            withProxy(url, null) { proxy ->
                val reply = relayGet(proxy, requestedRange)
                assertEquals(206, reply.status)
                assertEquals(available.toString(), reply.headers["content-length"])
                assertEquals("bytes $start-${bytes.lastIndex}/*", reply.headers["content-range"])
                assertArrayEquals("The receiver must read all declared bytes through actual EOF",
                    bytes.copyOfRange(start, bytes.size), reply.body)
            }
            assertEquals(2, origin.requestCount)
        } finally {
            source.close()
            close(http)
            origin.shutdown()
        }
    }

    @Test fun relayLearnsOnlyTheKnownObjectLengthAndCanServeItsTail() {
        val bytes = mediaBytes(WINDOW_BYTES + 131_071)
        CroppedOrigin(bytes).use { origin ->
            withProxy(origin.url, plan(bytes.size.toLong())) { proxy ->
                val first = relayGet(proxy, "bytes=0-8191")
                assertEquals(206, first.status)
                assertEquals("bytes 0-8191/${bytes.size}", first.headers["content-range"])
                assertArrayEquals(bytes.copyOfRange(0, 8_192), first.body)
                // Publication intentionally had no total; this suffix requires a verified backfill.
                val tail = relayGet(proxy, "bytes=-97")
                assertEquals(206, tail.status)
                assertEquals("bytes ${bytes.size - 97}-${bytes.lastIndex}/${bytes.size}", tail.headers["content-range"])
                assertArrayEquals(bytes.takeLast(97).toByteArray(), tail.body)
            }
        }
    }

    @Test fun relayUnknownCroppedWindowDoesNotPoisonLaterRangesOrWholeBody() {
        val bytes = mediaBytes(WINDOW_BYTES + 131_071)
        CroppedOrigin(bytes).use { origin ->
            withProxy(origin.url, plan(-1L)) { proxy ->
                val first = relayGet(proxy, "bytes=0-8191")
                assertEquals(206, first.status)
                assertEquals("bytes 0-8191/*", first.headers["content-range"])
                assertArrayEquals(bytes.copyOfRange(0, 8_192), first.body)
                val start = WINDOW_BYTES + 4_096
                val later = relayGet(proxy, "bytes=$start-${start + 8191}")
                assertEquals("The first crop must not make a later byte position return 416", 206, later.status)
                assertEquals("bytes $start-${start + 8191}/*", later.headers["content-range"])
                assertArrayEquals(bytes.copyOfRange(start, start + 8_192), later.body)
                val whole = relayGet(proxy)
                assertEquals(200, whole.status)
                assertNull("A response window is not a whole-object Content-Length", whole.headers["content-length"])
                assertArrayEquals("An unknown length must stream until real EOF, not immediate EOF", bytes, whole.body)
                assertTrue("The whole response must reopen after its first native window",
                    origin.ranges.count { it.startsWith("$WINDOW_BYTES-") } >= 1)
            }
        }
    }

    @Test fun relayStreamsAnUnplannedChunkedWholeObjectWithoutAnInventedLength() {
        val bytes = mediaBytes(65_539)
        val origin = MockWebServer().apply {
            enqueue(MockResponse().setHeader("Content-Type", "video/mp4")
                .setChunkedBody(Buffer().write(bytes), 4_096))
            this.start()
        }
        try {
            withProxy(origin.url("/chunked").toString(), null) { proxy ->
                val whole = relayGet(proxy)
                assertEquals(200, whole.status)
                assertNull(whole.headers["content-length"])
                assertArrayEquals(bytes, whole.body)
            }
        } finally {
            origin.shutdown()
        }
    }

    private fun source(http: OkHttpClient, plan: MediaRequestPlan): YoutubeHttpDataSource =
        YoutubeHttpDataSource.Factory(http, plan.userAgent)
            .setMediaRequests(YoutubeMediaRequests({ true }, ExtractionDiagnostics()), plan)
            .setRangeParameterEnabled(true).createDataSource()

    private fun plan(length: Long, range: MediaRange = MediaRange.QUERY): MediaRequestPlan {
        val session = YoutubeWebSession("relay-length-fixture", WebAccount.ANONYMOUS, 0, null,
            null, null, "fixture-visitor", "relay-length-fixture", 0, null, "fixture",
            JsonObject(emptyMap()), { "" })
        return MediaRequestPlan(session, StreamClient.VISIONOS, MediaProtocol.HTTPS, range,
            resourceLength = length)
    }

    private fun withProxy(url: String, plan: MediaRequestPlan?, block: (LocalStreamProxy) -> Unit) {
        val http = OkHttpClient()
        val proxy = LocalStreamProxy(InstrumentationRegistry.getInstrumentation().targetContext, http,
            advertisedHost = "127.0.0.1", mediaRequests = YoutubeMediaRequests({ true }, ExtractionDiagnostics()))
        try {
            proxy.configure(null, "Range fixture", "rangefixture", url, "video/mp4", null, null,
                LocalStreamProxy.StreamRanges(-1, -1, -1), null, videoRequestPlan = plan)
            proxy.start()
            block(proxy)
        } finally {
            proxy.stop()
            close(http)
        }
    }

    private class CroppedOrigin(private val bytes: ByteArray) : AutoCloseable {
        val ranges = Collections.synchronizedList(mutableListOf<String>())
        private val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val raw = request.requestUrl?.queryParameter("range")
                        ?: return MockResponse().setResponseCode(400)
                    ranges += raw
                    val bounds = raw.split('-')
                    val start = bounds.getOrNull(0)?.toLongOrNull()
                        ?: return MockResponse().setResponseCode(400)
                    val end = bounds.getOrNull(1)?.toLongOrNull()
                        ?: return MockResponse().setResponseCode(400)
                    if (start !in 0 until bytes.size.toLong() || end < start || end - start + 1 > WINDOW_BYTES) {
                        return MockResponse().setResponseCode(416)
                    }
                    val count = (minOf(end, bytes.lastIndex.toLong()) - start + 1).toInt()
                    // A query range is returned as its own cropped representation, as googlevideo does.
                    return MockResponse().setResponseCode(206).setHeader("Content-Type", "video/mp4")
                        .setHeader("Content-Range", "bytes 0-${count - 1}/$count")
                        .setBody(Buffer().write(bytes, start.toInt(), count))
                }
            }
            this.start()
        }
        val url: String get() = server.url("/videoplayback").toString()
        override fun close() = server.shutdown()
    }

    private data class RelayReply(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    private fun relayGet(proxy: LocalStreamProxy, range: String? = null): RelayReply {
        val uri = URI(proxy.proxyUrl("stream/v?g=${proxy.currentConfigId()}"))
        return Socket("127.0.0.1", uri.port).use { socket ->
            socket.soTimeout = 10_000
            val target = uri.rawPath + "?" + uri.rawQuery
            val request = "GET $target HTTP/1.1\r\nHost: 127.0.0.1:${uri.port}\r\n" +
                (range?.let { "Range: $it\r\n" } ?: "") + "Connection: close\r\n\r\n"
            socket.getOutputStream().write(request.toByteArray(Charsets.US_ASCII))
            val input = DataInputStream(socket.getInputStream().buffered())
            fun line(): String {
                val text = StringBuilder()
                while (true) {
                    val next = input.readUnsignedByte()
                    if (next == 10) return text.toString().removeSuffix("\r")
                    check(text.length < 8_192)
                    text.append(next.toChar())
                }
            }
            val status = line().split(' ')[1].toInt()
            val headers = linkedMapOf<String, String>()
            while (true) {
                val header = line()
                if (header.isEmpty()) break
                headers[header.substringBefore(':').lowercase()] = header.substringAfter(':').trim()
            }
            val body = if (headers["transfer-encoding"].equals("chunked", ignoreCase = true)) {
                val output = ByteArrayOutputStream()
                while (true) {
                    val count = line().substringBefore(';').toInt(16)
                    check(count >= 0 && output.size() + count <= MAX_BODY_BYTES)
                    if (count == 0) {
                        while (line().isNotEmpty()) { /* trailers */ }
                        break
                    }
                    output.write(ByteArray(count).also(input::readFully))
                    check(line().isEmpty())
                }
                output.toByteArray()
            } else {
                val length = headers["content-length"]?.toInt()
                if (length != null) {
                    check(length in 0..MAX_BODY_BYTES)
                    ByteArray(length).also(input::readFully)
                } else {
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8_192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        check(output.size() + count <= MAX_BODY_BYTES)
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
            }
            RelayReply(status, headers, body)
        }
    }

    private fun readAll(source: YoutubeHttpDataSource): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(32_768)
        while (true) {
            val count = source.read(buffer, 0, buffer.size)
            if (count == C.RESULT_END_OF_INPUT) break
            assertTrue("A nonempty read must make progress", count > 0)
            check(output.size() + count <= MAX_BODY_BYTES)
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun close(http: OkHttpClient) {
        http.connectionPool.evictAll()
        http.dispatcher.executorService.shutdown()
    }

    private fun mediaBytes(size: Int) = ByteArray(size) { ((it * 31 + it / 251) and 255).toByte() }

    private companion object {
        const val WINDOW_BYTES = 10 * 1024 * 1024
        const val MAX_BODY_BYTES = 20 * 1024 * 1024
    }
}
