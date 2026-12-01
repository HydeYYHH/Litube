package com.hhst.youtubelite.extractor

import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import com.hhst.youtubelite.data.media.SharedWatchReads
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpReply
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.loadWatch

import com.liskovsoft.youtubeapi.videoinfo.V2.ClientQueueKey
import com.liskovsoft.youtubeapi.videoinfo.V2.PlaybackForm
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerClientQueues
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.SignIn
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackIdentityTest {
    private val id = "abcdefghijk"

    @Test fun anUnsupportedTransportContinuesTheQueueBeforeReturningAStream() {
        val clients = mutableListOf<String>()
        val playback = MscPlayback(solver, tokens, { RequestContext(visitor = "persistent-visitor") })
        val task = context("persistent-visitor", respond = { _, body ->
            clients += Regex("\"clientName\"\\s*:\\s*\"([^\"]+)\"").find(body.toString(Charsets.UTF_8))!!.groupValues[1]
            if (clients.size == 1) """{"streamingData":{"serverAbrStreamingUrl":"https://media.example.test/sabr"},
                "playerConfig":{"mediaCommonConfig":{"mediaUstreamerRequestConfig":{"videoPlaybackUstreamerConfig":"config"}}}}"""
            else """{"streamingData":{"formats":[{"itag":18,"mimeType":"video/mp4","url":"https://media.example.test/muxed"}]}}"""
        })
        val resolved = playback.resolve(id, task, null, false, emptySet())
        assertEquals(listOf("VISIONOS", "WEB"), clients)
        assertTrue(resolved.stream.formats.any { it.url.contains("/muxed") })
    }

    @Test fun playbackDoesNotWaitForACatalogSupplement() {
        val urls = mutableListOf<String>()
        val playback = MscPlayback(solver, tokens, { RequestContext(visitor = "persistent-visitor") })
        val adaptive = """{"videoDetails":{"videoId":"$id"},"streamingData":{"adaptiveFormats":[
            {"itag":137,"mimeType":"video/mp4","url":"https://media.example.test/video","height":1080},
            {"itag":140,"mimeType":"audio/mp4","url":"https://media.example.test/audio"}]}}"""
        fun task(catalog: Boolean) = context("persistent-visitor", catalog = catalog, respond = { url, _ ->
            urls += url
            if (url.contains("reel_item_watch")) """{"playerResponse":{"videoDetails":{"videoId":"$id"},
                "streamingData":{"formats":[{"itag":18,"mimeType":"video/mp4","url":"https://media.example.test/muxed"}]}}}"""
            else adaptive
        })
        val fast = playback.resolve(id, task(false), null, false, emptySet())
        assertTrue(fast.stream.formats.isNotEmpty())
        assertEquals(1, urls.size)
        val catalog = playback.resolve(id, task(true), null, false, emptySet())
        assertEquals(1, urls.count { it.contains("reel_item_watch") })
        assertTrue(catalog.stream.formats.any { it.url.endsWith("/muxed") })
    }

    @Test fun deferredFallbackDoesNotReplayClientsThatAlreadyRefusedTheVideo() {
        val clients = mutableListOf<String>()
        val playback = MscPlayback(solver, tokens, { RequestContext(visitor = "persistent-visitor") })
        val task = context("persistent-visitor", respond = { _, body ->
            val client = Regex("\"clientName\"\\s*:\\s*\"([^\"]+)\"").find(body.toString(Charsets.UTF_8))!!.groupValues[1]
            clients += client
            if (client == "TVHTML5") """{"streamingData":{"formats":[{"itag":18,"mimeType":"video/mp4","url":"https://media.example.test/muxed"}]}}"""
            else """{"playabilityStatus":{"status":"UNPLAYABLE"}}"""
        })
        playback.resolve(id, task, null, false, setOf(StreamClient.TV))
        assertEquals("TVHTML5", clients.last())
        assertEquals(PlayerClientQueues.defaultOrder(ClientQueueKey(SignIn.SIGNED_OUT, PlaybackForm.VOD)).size, clients.size)
        assertEquals(2, clients.count { it == "WEB" })
        assertEquals(1, clients.count { it == "VISIONOS" })
    }

    @Test fun catalogDiscoversDubsAfterPlaybackLearnedAnUnnamedHlsFallback() {
        val clients = mutableListOf<String>()
        var visionRequests = 0
        val playback = MscPlayback(solver, tokens, { RequestContext(visitor = "persistent-visitor") })
        fun task(catalog: Boolean) = context("persistent-visitor", catalog = catalog, respond = { url, body ->
            if (url.contains("reel_item_watch")) "{}" else {
                val client = Regex("\"clientName\"\\s*:\\s*\"([^\"]+)\"").find(body.toString(Charsets.UTF_8))!!.groupValues[1]
                clients += client
                if (client == "VISIONOS" && ++visionRequests == 1) {
                    """{"playabilityStatus":{"status":"OK"}}"""
                } else if (client == "VISIONOS") {
                    """{"videoDetails":{"videoId":"$id"},"streamingData":{"adaptiveFormats":[
                        {"itag":140,"mimeType":"audio/mp4","url":"https://media.example.test/ko","audioTrack":{"id":"ko.4","displayName":"Korean original","audioIsDefault":true}},
                        {"itag":140,"mimeType":"audio/mp4","url":"https://media.example.test/en","audioTrack":{"id":"en-US.10","displayName":"English (US)","isAutoDubbed":true}},
                        {"itag":137,"mimeType":"video/mp4","url":"https://media.example.test/video","height":1080}]}}"""
                } else {
                    """{"videoDetails":{"videoId":"$id"},"streamingData":{"hlsManifestUrl":"https://media.example.test/master.m3u8"}}"""
                }
            }
        })
        val fast = playback.resolve(id, task(false), null, false, emptySet())
        assertTrue(fast.stream.formats.isEmpty())
        assertEquals(listOf("VISIONOS", "WEB"), clients)
        clients.clear()
        val catalog = playback.resolve(id, task(true), null, false, emptySet())
        assertEquals(listOf("WEB", "VISIONOS"), clients)
        assertEquals(setOf("ko.4", "en-US.10"), catalog.stream.formats.filter { it.audioOnly }.map { it.audioTrackId }.toSet())
        assertTrue(catalog.stream.formats.all { it.requestPlan?.client == StreamClient.VISIONOS })
        assertEquals(fast.stream.hlsUrl, catalog.stream.hlsUrl)
    }
    @Test fun signedInVodStartsWithDirectFormatsBeforeTheWebTokenPath() {
        val clients = mutableListOf<String>()
        val playback = MscPlayback(solver, tokens, {
            RequestContext(webSession = WebSession("SAPISID=" + "test-token"), visitor = "persistent-visitor")
        })
        val task = context("page-visitor", respond = { _, body ->
            clients += Regex("\"clientName\"\\s*:\\s*\"([^\"]+)\"").find(String(body))!!.groupValues[1]
            """{"videoDetails":{"videoId":"$id","lengthSeconds":"10"},"streamingData":{
                "adaptiveFormats":[
                  {"itag":137,"mimeType":"video/mp4; codecs=\"avc1.640028\"","height":1080,"url":"https://media.example.test/video"},
                  {"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","url":"https://media.example.test/audio"}]}}"""
        })
        val result = playback.resolve(id, task, null, false, emptySet())
        assertEquals(listOf("VISIONOS"), clients)
        assertEquals(2, result.stream.formats.size)
        assertTrue(minted.isEmpty())
    }

    @Test fun webPlayerAndMediaUseTheSameCapturedBrowserUserAgent() {
        val agents = mutableListOf<String>()
        val playback = MscPlayback(solver, tokens, { RequestContext(visitor = "persistent-visitor") })
        val task = context("page-visitor", captureHeaders = { headers ->
            agents += headers["User-Agent"].orEmpty()
        })
        val result = playback.resolve(id, task, null, false, StreamClient.entries.filter { it != StreamClient.WEB }.toSet())
        assertEquals(listOf("test-agent"), agents)
        assertTrue(result.stream.formats.isNotEmpty())
        assertTrue(result.stream.formats.all { it.requestPlan?.userAgent == agents.single() })
    }

    @Test fun directFormatsPreserveTheAnswersMediaReadinessWindow() {
        val playback = MscPlayback(solver, tokens, { RequestContext(visitor = "persistent-visitor") })
        val task = context("page-visitor", response = """{
            "playabilityStatus":{"status":"OK"},
            "videoDetails":{"videoId":"$id","lengthSeconds":"10"},
            "adPlacements":[{"adPlacementRenderer":{"config":{"adPlacementConfig":{"kind":"AD_PLACEMENT_KIND_START"}},
              "renderer":{"instreamVideoAdRenderer":{"skipOffsetMilliseconds":15000}}}}],
            "streamingData":{"adaptiveFormats":[
              {"itag":137,"mimeType":"video/mp4","url":"https://media.example.test/video","height":1080},
              {"itag":140,"mimeType":"audio/mp4","url":"https://media.example.test/audio"}]}}
        """)
        val result = playback.resolve(id, task, null, false, emptySet())
        assertEquals(2, result.stream.formats.size)
        assertTrue(result.stream.formats.all { requireNotNull(it.requestPlan).availableAtNanos > System.nanoTime() })
    }

    @Test fun aTransientPlayerDisconnectRetriesTheSameClientAndRequest() {
        val playback = MscPlayback(solver, tokens, { RequestContext(visitor = "persistent-visitor") })
        val requests = mutableListOf<String>()
        val task = context("page-visitor", respond = { _, body ->
            requests += body.toString(Charsets.UTF_8)
            if (requests.size == 1) throw EOFException("unexpected end of stream")
            """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[
                {"itag":137,"mimeType":"video/mp4","height":1080,"url":"https://media.example.test/video"},
                {"itag":140,"mimeType":"audio/mp4","url":"https://media.example.test/audio"}]}}"""
        })
        val result = playback.resolve(id, task, null, false, emptySet())
        assertEquals(2, requests.size)
        assertEquals(requests[0], requests[1])
        assertEquals(setOf(StreamClient.VISIONOS), result.stream.formats.map { it.requestPlan?.client }.toSet())
        assertTrue(minted.isEmpty())
    }

    @Test fun scriptTransportFailuresRetainTheirClassificationAndSafeCause() {
        val failingSolver = object : SignatureSolver by solver {
            override fun playerScript(playerUrl: String, context: ExtractionContext): String =
                throw SSLHandshakeException("connection closed at https://secret.test/?token=secret")
        }
        val playback = MscPlayback(failingSolver, tokens, { RequestContext(visitor = "persistent-visitor") })
        val task = context("page-visitor", response = """{
            "playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[
                {"itag":137,"mimeType":"video/mp4","height":1080,
                 "signatureCipher":"url=https%3A%2F%2Fmedia.example.test%2Fvideo&s=encrypted&sp=sig"}]}}""")
        val failure = runCatching { playback.resolve(id, task, null, false, emptySet()) }.exceptionOrNull()
            as PlaybackResolutionException
        assertEquals("transport_tls", failure.error.code)
        assertEquals("SSLHandshakeException", failure.error.cause)
        assertTrue(failure.diagnostics!!.attempts.any { it.error?.code == "transport_tls" })
        assertFalse(failure.error.cause.orEmpty().contains("secret"))
    }

    private val solver = object : SignatureSolver {
        override fun signatureTimestamp(playerUrl: String, context: ExtractionContext) = 1
        override fun playerScript(playerUrl: String, context: ExtractionContext) = "var config = {signatureTimestamp:1};"
        override fun solve(playerUrl: String, signatures: Set<String>, throttles: Set<String>, context: ExtractionContext) =
            SignatureSolver.Solutions(emptyMap(), emptyMap())
    }
    private val minted = mutableListOf<PoTokenMinter.TokenRequest>()
    private val tokens = object : PoTokenMinter {
        override fun mint(request: PoTokenMinter.TokenRequest, context: ExtractionContext): PoTokenMinter.Token {
            minted += request
            return PoTokenMinter.Token("token-${request.purpose}", Long.MAX_VALUE)
        }
        override fun invalidate(scope: String) = Unit
    }

    @Test fun playbackWithoutAHomeVisitUsesTheCapturedAnonymousVisitor() {
        val original = RequestContext(generation = 7)
        val playback = MscPlayback(solver, tokens, { original })
        val request = playback.requestContext(context("page-visitor"))
        assertEquals("page-visitor", request.visitor)
        assertEquals(7L, request.generation)
        assertNull(original.visitor)
    }

    @Test fun anExistingIdentityBindsBothThePlayerRequestAndMediaToken() {
        val playback = MscPlayback(solver, tokens, { RequestContext(visitor = "persistent-visitor") })
        val resolved = playback.resolve(id, context("page-visitor"), null, false,
            StreamClient.entries.filter { it != StreamClient.WEB }.toSet())
        assertEquals(listOf("persistent-visitor"), minted.filter { it.binding == PoTokenMinter.Binding.VISITOR }.map { it.identifier }.distinct())
        assertTrue(resolved.stream.formats.any { it.url.contains("pot=token-GVS") })
        assertTrue(resolved.stream.formats.all { it.requestPlan?.client == StreamClient.WEB })
    }

    @Test fun aBrowserAccountCannotInitializeTheAnonymousProfile() {
        val playback = MscPlayback(solver, tokens, { RequestContext() })
        val request = playback.requestContext(context("account-visitor", WebAccount.AUTHENTICATED))
        assertFalse(request.signedIn)
        assertNull(request.visitor)
    }

    @Test fun playbackPreservesVerifiedCookiesAccountIndexAndBrand() {
        val account = RequestContext(accountId = "channel", onBehalfOfUser = "brand", generation = 9,
            webSession = WebSession("SAPISID=verified", 1))
        val playback = MscPlayback(solver, tokens, { account })
        val request = playback.requestContext(context("page-visitor", WebAccount.AUTHENTICATED))
        assertEquals(account.webSession, request.webSession)
        assertEquals("brand", request.onBehalfOfUser)
        assertEquals(1, request.webSession!!.accountIndex)
        assertEquals(9L, request.generation)
    }

    @Test fun chaptersReuseTheCanonicalWatchReadDespiteThePlayersSupplementalVisitor() {
        val account = RequestContext(accountId = "channel", onBehalfOfUser = "brand", generation = 9,
            webSession = WebSession("SAPISID=verified", 1))
        val shared = SharedWatchReads()
        var requests = 0
        val response = """{"videoDetails":{"videoId":"$id","title":"Film"},
            "chapterRenderer":{"title":{"simpleText":"Opening"},"timeRangeStartMillis":5000}}"""
        val http = object : HttpClient {
            override fun execute(request: HttpRequest): HttpReply {
                requests++
                assertTrue(request.url.contains("/next"))
                assertEquals("SAPISID=verified", request.headers["Cookie"])
                assertEquals("1", request.headers["X-Goog-AuthUser"])
                assertEquals("brand", request.headers["X-Goog-PageId"])
                return HttpReply(200, response)
            }
        }
        val opened = shared.read(id, account, http, fresh = false) { video, captured, transport ->
            loadWatch(video, captured, http = transport)
        }
        assertEquals(1, opened.value!!.chapters.size)
        val snapshot = YoutubeWebSession("session", WebAccount.AUTHENTICATED, 1, "brand", null, null,
            "page-visitor", "test-agent", 0, null, "test", JsonObject(emptyMap()), account,
            SessionCredentials { account.webSession!!.cookies })
        val transport = object : ExtractionTransport {
            override fun get(context: ExtractionContext, url: String, headers: Map<String, List<String>>): PageResponse =
                throw IOException("Unexpected GET")
            override fun post(context: ExtractionContext, url: String, headers: Map<String, List<String>>, body: ByteArray): PageResponse {
                requests++
                return PageResponse(200, emptyMap(), response, url)
            }
        }
        val task = ExtractionContext(snapshot, transport, false, false, true, "",
            System.nanoTime() + TimeUnit.SECONDS.toNanos(30), { true }, object : EngineDiagnostics {
                override fun event(stage: String, profile: String, detail: String, elapsedMillis: Long, httpStatus: Int) = Unit
            })
        val playback = MscPlayback(solver, tokens, { error("Use the captured account") }, shared)
        val chapters = playback.chapters(id, task)
        assertEquals(listOf(Chapter("Opening", 5, null)), chapters)
        assertEquals(1, requests)
    }

    @Test fun resolutionFailureRetainsIdentityAndEveryClientOutcome() {
        val playback = MscPlayback(solver, tokens, { RequestContext(visitor = "persistent-visitor") })
        val context = context("page-visitor", response = """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}""")
        val failure = runCatching { playback.resolve(id, context, null, false, emptySet()) }
            .exceptionOrNull() as? PlaybackResolutionException
        assertNotNull(failure)
        assertEquals("playability_bot_check", failure?.error?.code)
        assertEquals("ANONYMOUS", failure?.diagnostics?.accountState)
        assertEquals("test", failure?.diagnostics?.configurationSource)
        assertEquals(0L, failure?.diagnostics?.networkGeneration)
        val attempts = requireNotNull(failure?.diagnostics).attempts
        assertEquals(PlayerClientQueues.defaultOrder(ClientQueueKey(SignIn.SIGNED_OUT, PlaybackForm.VOD)).size, attempts.size)
        assertTrue(attempts.all { it.status == "LOGIN_REQUIRED" && it.error?.code == "playability_bot_check" })
    }

    private fun context(visitor: String, account: WebAccount = WebAccount.ANONYMOUS, response: String? = null,
        catalog: Boolean = false, respond: ((String, ByteArray) -> String)? = null,
        captureHeaders: ((Map<String, List<String>>) -> Unit)? = null): ExtractionContext {
        val session = YoutubeWebSession("session", account, 0, null, null, null, visitor,
            "test-agent", 0, "https://www.youtube.com/s/player/test/base.js", "test", JsonObject(emptyMap())) { "" }
        val transport = object : ExtractionTransport {
            override fun get(context: ExtractionContext, url: String, headers: Map<String, List<String>>) =
                throw IOException("Unexpected GET")
            override fun post(context: ExtractionContext, url: String, headers: Map<String, List<String>>, body: ByteArray): PageResponse {
                assertEquals(listOf("persistent-visitor"), headers["X-Goog-Visitor-Id"])
                captureHeaders?.invoke(headers)
                return PageResponse(200, emptyMap(), respond?.invoke(url, body) ?: response ?: """{
                  "playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$id","title":"Film","lengthSeconds":"10"},
                  "streamingData":{"formats":[{"itag":18,"mimeType":"video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                    "width":640,"height":360,"bitrate":1000000,"url":"https://media.example.test/movie.mp4"}]}
                }""", url)
            }
        }
        return ExtractionContext(session, transport, false, catalog, true, "",
            System.nanoTime() + TimeUnit.SECONDS.toNanos(30), { true }, object : EngineDiagnostics {
                override fun event(stage: String, profile: String, detail: String, elapsedMillis: Long, httpStatus: Int) = Unit
            })
    }
}
