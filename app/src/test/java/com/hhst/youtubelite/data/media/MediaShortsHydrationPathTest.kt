package com.hhst.youtubelite.data.media

import androidx.lifecycle.viewModelScope
import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.shorts.data.ShortsScenario
import com.hhst.youtubelite.shorts.domain.ShortsAction
import com.hhst.youtubelite.shorts.domain.ShortsContent
import com.hhst.youtubelite.shorts.presentation.ShortsViewModel
import com.hhst.youtubelite.watch.domain.VideoRating
import com.liskovsoft.youtubeapi.videoinfo.V2.PlayerTracking
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaShortsHydrationPathTest {
    private val id = "abcdefghijk"

    private fun watch(title: String = "Short", author: String = "Author", channel: String = "UCshort",
        views: String = "12K views") = """{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
        {"videoPrimaryInfoRenderer":{"title":{"simpleText":"$title"},"viewCount":{"videoViewCountRenderer":{
          "viewCount":{"simpleText":"$views"}}}}},
        {"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"title":{"simpleText":"$author"},
          "navigationEndpoint":{"browseEndpoint":{"browseId":"$channel"}},
          "thumbnail":{"thumbnails":[{"url":"https://example.test/avatar"}]}}},
          "description":{"simpleText":"Description"},"subscribeButton":{"subscribeButtonRenderer":{"subscribed":true}}}}
        ]}}}},"likeStatusEntity":{"likeStatus":"LIKE"}}"""

    private val player = """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"abcdefghijk","title":"Fallback title","author":"Fallback author",
        "channelId":"UCfallback","viewCount":"1234","thumbnail":{"thumbnails":[{"url":"https://example.test/player-cover"}]}},
        "playbackTracking":{"videostatsPlaybackUrl":{"baseUrl":"https://www.youtube.com/api/stats/playback?ei=fallback"},
          "videostatsWatchtimeUrl":{"baseUrl":"https://www.youtube.com/api/stats/watchtime?ei=fallback"}}}"""

    private fun client(context: () -> RequestContext = { RequestContext() },
        respond: (Request) -> String): MediaClient = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(respond(chain.request()).toResponseBody()).build()
    }.build(), context)

    @Test fun completeWatchMetadataNeedsOnlyOneNextRequest() = runBlocking {
        val paths = ConcurrentLinkedQueue<String>()
        val client = client { request ->
            paths.add(request.url.encodedPath)
            check(request.url.encodedPath.endsWith("/next"))
            watch()
        }
        val detail = requireNotNull(MediaShortsRepository(client).hydrate(id))
        assertEquals(listOf("/youtubei/v1/next"), paths.toList())
        assertEquals("Short", detail.item.title)
        assertEquals("Author", detail.item.author)
        assertEquals("UCshort", detail.item.channelId)
        assertEquals("12K views", detail.item.views)
        assertEquals("Description", detail.description)
        assertEquals(true, detail.subscribed)
        assertEquals(VideoRating.Like, detail.rating)
        assertEquals("https://example.test/avatar", detail.item.avatar)
        assertNull(detail.tracking)
    }

    @Test fun missingOrBlankWatchMetadataUsesOnePlayerFallback() = runBlocking {
        for (body in listOf(watch(title = " "), watch(author = ""), watch(channel = ""), watch(views = ""))) {
            val paths = ConcurrentLinkedQueue<String>()
            val client = client { request ->
                paths.add(request.url.encodedPath)
                if (request.url.encodedPath.endsWith("/next")) body else player
            }
            val detail = requireNotNull(MediaShortsRepository(client).hydrate(id))
            assertEquals(listOf("/youtubei/v1/next", "/youtubei/v1/player"), paths.toList())
            assertTrue(detail.item.title.isNotBlank())
            assertTrue(detail.item.author.isNotBlank())
            assertTrue(detail.item.channelId.isNotBlank())
            if (body == watch(views = "")) {
                assertEquals("", detail.item.views)
                assertEquals(1234L, detail.item.viewCount)
            } else assertEquals("12K views", detail.item.views)
            assertEquals("https://example.test/player-cover", detail.item.artwork)
            assertNotNull(detail.tracking)
        }
    }

    @Test fun cancellingMetadataDoesNotStartAPlayerFallback() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val paths = ConcurrentLinkedQueue<String>()
        val client = client { request ->
            paths.add(request.url.encodedPath)
            entered.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            watch(title = "")
        }
        val read = async { MediaShortsRepository(client).hydrate(id) }
        try {
            withTimeout(5_000) { entered.await() }
            read.cancelAndJoin()
            assertTrue(read.isCancelled)
            assertEquals(listOf("/youtubei/v1/next"), paths.toList())
        } finally { release.countDown() }
    }

    @Test fun anAccountSwitchRetiresTheOldReadBeforeItsPlayerFallback() = runBlocking {
        val first = RequestContext(accountId = "first", generation = 11, onBehalfOfUser = "brand-first",
            webSession = WebSession("SAPISID=first", 1))
        val second = RequestContext(accountId = "second", generation = 12, onBehalfOfUser = "brand-second",
            webSession = WebSession("SAPISID=second", 2))
        val current = AtomicReference(first)
        val requests = ConcurrentLinkedQueue<Request>()
        val client = client(current::get) { request ->
            requests.add(request)
            if (current.compareAndSet(first, second)) watch(title = "") else watch()
        }
        val repository = MediaShortsRepository(client)
        val failure = runCatching { repository.hydrate(id) }.exceptionOrNull()
        assertTrue(failure is MediaException)
        assertEquals("session_changed", (failure as MediaException).failure.code)
        assertEquals(1, requests.size)
        val detail = requireNotNull(repository.hydrate(id))
        assertEquals(12L, detail.sessionGeneration)
        assertTrue(requests.all { it.url.encodedPath.endsWith("/next") })
        assertEquals(listOf("1", "2"), requests.map { it.header("X-Goog-AuthUser") })
        assertEquals(listOf("brand-first", "brand-second"), requests.map { it.header("X-Goog-PageId") })
    }

    @Test fun metadataWithoutPlayerDetailsKeepsTheCoverInReportingAndLocalHistory() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        MediaSession.initialize(MemoryAuthStore())
        MediaSession.rememberVisitor("shorts-visitor", MediaSession.snapshot().generation)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var model: ShortsViewModel? = null
        try {
            val paths = ConcurrentLinkedQueue<String>()
            val stats = ConcurrentLinkedQueue<Request>()
            val client = client({ MediaSession.snapshot() }) { request ->
                paths.add(request.url.encodedPath)
                if (request.url.encodedPath.startsWith("/api/stats/")) {
                    stats.add(request)
                    ""
                } else {
                    check(request.url.encodedPath.endsWith("/next"))
                    watch()
                }
            }
            val repository = MediaShortsRepository(client, startId = id)
            val currentModel = ShortsViewModel(repository, SavedStateHandle(), ShortsScenario.Content, id)
            model = currentModel
            currentModel.uiState.first { it.content is ShortsContent.Ready }
            val cover = (currentModel.uiState.value.content as ShortsContent.Ready).page.items.single().artwork
            currentModel.onAction(ShortsAction.SelectItem(id))
            currentModel.onPlaybackReady(id)
            val detail = currentModel.uiState.first { id in it.details }.details.getValue(id)
            assertNull(detail.tracking)
            assertEquals(cover, detail.item.artwork)
            assertEquals(cover, detail.toReportingVideo().artwork)

            val library = LocalLibraryStore(MemoryAuthStore())
            val reporter = WatchTimeReporter(client, scope)
            val reporting = PlaybackWatchReporting(client, { library }, scope, reporter)
            val tracking = PlayerTracking("https://www.youtube.com/api/stats/playback?ei=engine",
                "https://www.youtube.com/api/stats/watchtime?ei=engine")
            reporting.armTracking(id, tracking, MediaSession.snapshot().generation)
            reporting.publish(detail.toReportingVideo())
            reporting.tick(PlaybackSample(id, 0, 30_000, true))
            reporter.awaitPendingReport()
            withContext(Dispatchers.IO) {
                withTimeout(5_000) { while (library.history().entries.isEmpty()) delay(10) }
            }
            assertEquals(cover, library.history().entries.single().artwork)
            assertEquals("UCshort", library.history().entries.single().channelId)
            assertEquals("engine", stats.single().url.queryParameter("ei"))
            assertEquals(listOf("/youtubei/v1/next"), paths.filter { it.startsWith("/youtubei/") })
            reporting.detach()
        } finally {
            model?.viewModelScope?.cancel()
            scope.cancel()
            MediaSession.initialize(MemoryAuthStore())
            Dispatchers.resetMain()
        }
    }

    @Test fun onlyActualPlaybackRecoversMissingTrackingAndSignedInUsesItsExistingRecovery() = runBlocking {
        val previousFixtures = ContentSource.fixtures
        ContentSource.fixtures = false
        try {
            for (signedIn in listOf(false, true)) {
                MediaSession.initialize(MemoryAuthStore())
                if (signedIn) signInTestAccount() else
                    MediaSession.rememberVisitor("shorts-visitor", MediaSession.snapshot().generation)
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                try {
                    val paths = ConcurrentLinkedQueue<String>()
                    val client = client({ MediaSession.snapshot() }) { request ->
                        paths.add(request.url.encodedPath)
                        if (request.url.encodedPath.endsWith("/player")) player else ""
                    }
                    val reporting = PlaybackWatchReporting(client, { null }, scope)
                    reporting.armTracking(id, null, MediaSession.snapshot().generation)
                    reporting.publish(ReportingVideo(id, "Short", "Author", "UCshort", "cover", null,
                        MediaSession.snapshot().generation))
                    reporting.tick(PlaybackSample(id, 0, 30_000, false))
                    assertTrue(paths.isEmpty())
                    reporting.tick(PlaybackSample(id, 0, 30_000, true))
                    reporting.awaitContextRefresh()
                    reporting.awaitPendingReports()
                    reporting.tick(PlaybackSample(id, 1_000, 30_000, true))
                    reporting.awaitPendingReports()
                    reporting.tick(PlaybackSample(id, 12_000, 30_000, true))
                    reporting.awaitPendingReports()
                    assertEquals("one on-demand player read, signedIn=$signedIn", 1,
                        paths.count { it.endsWith("/player") })
                    assertTrue(paths.any { it == "/api/stats/playback" })
                    assertTrue(paths.any { it == "/api/stats/watchtime" })
                    reporting.detach()
                } finally { scope.cancel() }
            }
        } finally {
            MediaSession.initialize(MemoryAuthStore())
            ContentSource.fixtures = previousFixtures
        }
    }
}
