package com.hhst.youtubelite.cast

import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class DlnaHlsSessionTest {
    @Test fun hlsNeedsAnExplicitHttpCapabilityAndCannotBeInferredFromMp4OrAvTransport() {
        assertTrue(DlnaProtocolInfo.supportsHls("http-get:*:application/vnd.apple.mpegurl:*"))
        assertTrue(DlnaProtocolInfo.supportsHls("http-get:*:application/x-mpegurl:*"))
        assertTrue(DlnaProtocolInfo.supportsHls("http-get:*:*:*"))
        assertFalse(DlnaProtocolInfo.supportsHls("http-get:*:video/mp4:*"))
        assertFalse(DlnaProtocolInfo.supportsHls("rtsp-rtp-udp:*:application/vnd.apple.mpegurl:*"))
        assertFalse(DlnaProtocolInfo.supportsHls("http-get::application/vnd.apple.mpegurl:*"))
        assertFalse(DlnaProtocolInfo.supportsHls("http-get:*:audio/mpeg:*"))
    }
    private fun master(codec: String = "avc1.42e01e,mp4a.40.2") = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="English",DEFAULT=YES,URI="audio.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=640x360,CODECS="$codec",AUDIO="audio"
        low.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,CODECS="$codec",AUDIO="audio"
        high.m3u8
    """.trimIndent()
    private fun leaf(name: String = "segment.ts") = "#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,\n$name\n#EXT-X-ENDLIST\n"
    private fun server(master: String = master(), high: String = leaf()): MockWebServer = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse()
                .setHeader("Content-Type", "application/vnd.apple.mpegurl")
                .setBody(when (request.path) { "/master.m3u8" -> master; "/high.m3u8" -> high; else -> leaf() })
        }
        start()
    }
    private fun session(server: MockWebServer, http: OkHttpClient = OkHttpClient(), current: () -> Boolean = { true }) =
        DlnaHlsSession(http, null, null, server.url("/master.m3u8").toString(), "test", { "http://phone/$it" }, current)

    @Test fun selectsActual720AndKeepsTheAudioGroupWithOnlyOpaqueLocalResources() = runBlocking {
        server().use { server -> session(server).use { session ->
            val selected = session.prepare(null)
            assertEquals(720, selected.height)
            val body = requireNotNull(session.playlist(DlnaHlsSession.MASTER))
            assertTrue(body.contains("TYPE=AUDIO"))
            assertTrue(body.contains("mp4a.40.2"))
            assertFalse(body.contains(server.hostName))
            assertFalse(body.contains("high.m3u8"))
            val urls = Regex("http://phone/([a-f0-9]{32}\\.m3u8)").findAll(body).map { it.groupValues[1] }.toList()
            assertEquals(2, urls.size)
            urls.forEach { key -> assertTrue(requireNotNull(session.playlist(key)).contains("#EXT-X-ENDLIST")) }
            assertEquals("Only master/video/default audio metadata before receiver media reads", 3, server.requestCount)
        } }
    }

    @Test fun aManual360SelectionDoesNotFetchThe720Playlist() = runBlocking {
        server().use { server -> session(server).use { session ->
            assertEquals(360, session.prepare("360p").height)
            val paths = (0 until 3).map { server.takeRequest(2, TimeUnit.SECONDS)!!.path }
            assertTrue("/low.m3u8" in paths)
            assertFalse("/high.m3u8" in paths)
        } }
    }

    @Test fun aVideoWithoutAnAacCompatibleRenditionIsRejectedBeforeMediaReads() = runBlocking {
        server(master("avc1.42e01e,ec-3")).use { server -> session(server).use { session ->
            assertTrue(runCatching { session.prepare(null) }.exceptionOrNull() is IOException)
            assertEquals(1, server.requestCount)
        } }
    }

    @Test fun anUnrelatedKeyOriginCannotBecomeAPhoneProxyCapability() = runBlocking {
        val high = leaf().replace("#EXTINF:", "#EXT-X-KEY:METHOD=AES-128,URI=\"https://unrelated.example/key\"\n#EXTINF:")
        server(high = high).use { server -> session(server).use { session ->
            val error = runCatching { session.prepare(null) }.exceptionOrNull()
            assertTrue(error is IOException)
            assertTrue(generateSequence(error) { it.cause }.any { it.message == "HLS_RESOURCE_ORIGIN" })
            assertTrue(server.requestCount <= 3)
        } }
    }

    @Test fun unfinishedLiveRenditionsAreNotPublishedAsFiniteVod() = runBlocking {
        server(high = leaf().replace("#EXT-X-ENDLIST\n", "")).use { server -> session(server).use { session ->
            assertTrue(runCatching { session.prepare(null) }.exceptionOrNull() is IOException)
            assertTrue(runCatching { session.playlist(DlnaHlsSession.MASTER) }.isFailure)
        } }
    }

    @Test fun cancellingAHeaderWaitCancelsTheActualCall() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.start()
            val http = OkHttpClient()
            val session = session(server, http)
            try {
                val pending = async { session.prepare(null) }
                withTimeout(2_000) { while (server.requestCount == 0) delay(10) }
                pending.cancel()
                withTimeout(2_000) { pending.join() }
                withTimeout(2_000) { while (http.dispatcher.runningCallsCount() != 0) delay(10) }
                assertTrue(pending.isCancelled)
            } finally { session.close() }
        }
    }

    @Test fun aRetiredPresentationCannotServeAPreviouslyIssuedToken() = runBlocking {
        server().use { server ->
            val active = AtomicBoolean(true)
            session(server, current = active::get).use { session ->
                session.prepare(null)
                val body = requireNotNull(session.playlist(DlnaHlsSession.MASTER))
                val token = Regex("http://phone/([a-f0-9]{32}\\.m3u8)").find(body)!!.groupValues[1]
                active.set(false)
                assertTrue(runCatching { session.playlist(token) }.isFailure)
            }
        }
    }

    @Test fun anOversizedDocumentCannotBeParsedOrPublished() = runBlocking {
        server("#EXTM3U\n" + "x".repeat(1024 * 1024)).use { server -> session(server).use { session ->
            assertTrue(runCatching { session.prepare(null) }.exceptionOrNull() is IOException)
            assertEquals(1, server.requestCount)
        } }
    }
}
