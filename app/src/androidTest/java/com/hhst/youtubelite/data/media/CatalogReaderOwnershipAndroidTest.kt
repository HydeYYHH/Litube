package com.hhst.youtubelite.data.media

import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.PreferenceStore
import com.hhst.youtubelite.search.domain.SearchFilters
import java.io.Closeable
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext

/** The app factory, MSC handles and cancellable loopback HTTP all participate. */
class CatalogReaderOwnershipAndroidTest {
    @Test fun aPreparedShortsPageKeepsItsProducerWhileAnotherEntryWarms() = runBlocking {
        val openings = AtomicInteger()
        val sequences = mutableListOf<String>()
        Fixture { request ->
            when {
                request.path.orEmpty().startsWith("/shorts") -> {
                    val number = openings.incrementAndGet()
                    """<script>var ytInitialData=${reels("aaaaaaaaaaa", "short-next-$number")};</script>"""
                }
                request.path.orEmpty().endsWith("reel_watch_sequence") -> {
                    val token = JSONObject(request.body.readUtf8()).getString("sequenceParams")
                    sequences += token
                    reels(if (token == "short-next-1") "bbbbbbbbbbb" else "ccccccccccc")
                }
                else -> error("Unexpected endpoint")
            }
        }.use { fixture ->
            val prepared = requireNotNull(fixture.sources.shortsEntry.prepare())
            val firstReader = fixture.sources.shorts(null, null)
            val first = firstReader.shorts()
            assertSame(prepared.readReference, first.readReference)
            assertEquals(1, openings.get())

            val secondPrepared = requireNotNull(fixture.sources.shortsEntry.prepare())
            val secondReader = fixture.sources.shorts(null, null)
            val second = secondReader.shorts()
            assertSame(secondPrepared.readReference, second.readReference)
            assertNotSame(first.readReference, second.readReference)
            assertEquals(listOf("bbbbbbbbbbb"), firstReader.shortsNext(requireNotNull(first.nextKey)).items.map { it.id })
            assertEquals(listOf("ccccccccccc"), secondReader.shortsNext(requireNotNull(second.nextKey)).items.map { it.id })
            assertEquals(listOf("short-next-1", "short-next-2"), sequences)
            assertEquals(2, openings.get())
        }
    }

    @Test fun anotherSearchScreenAndItsRefreshCannotExpireTheFirstScreensCursor() = runBlocking {
        Fixture { request ->
            val body = JSONObject(request.body.readUtf8())
            if (body.has("continuation")) continuedVideo(body.getString("continuation"))
            else catalogSearchFixture(videoPage(body.getString("query"), "tail-${body.getString("query")}"))
        }.use { fixture ->
            val firstReader = fixture.sources.search()
            val secondReader = fixture.sources.search()
            val first = firstReader.search("first")
            val second = secondReader.search("second")
            secondReader.search("second")
            assertEquals("tail-first", firstReader.next("first", SearchFilters(), requireNotNull(first.nextCursor)).results.single().id)
            assertTrue(runCatching { secondReader.next("second", SearchFilters(), requireNotNull(second.nextCursor)) }
                .exceptionOrNull() is CancellationException)
            assertEquals(4, fixture.server.requestCount)
        }
    }

    @Test fun twoVisitsToTheSameChannelKeepIndependentTabCursors() = runBlocking {
        Fixture { request ->
            val body = JSONObject(request.body.readUtf8())
            when {
                body.has("continuation") -> continuedVideo("bbbbbbbbbbb")
                body.has("params") -> videoPage("aaaaaaaaaaa", "channel-next")
                else -> channelLanding()
            }
        }.use { fixture ->
            val firstReader = fixture.sources.channel()
            val firstOpening = firstReader.channel(CHANNEL_ID)
            val first = firstReader.videos(CHANNEL_ID, firstOpening)
            val secondReader = fixture.sources.channel()
            val secondOpening = secondReader.channel(CHANNEL_ID)
            val second = secondReader.videos(CHANNEL_ID, secondOpening)
            assertEquals("bbbbbbbbbbb", firstReader.videos(CHANNEL_ID, requireNotNull(first.nextKey)).videos.single().id)
            assertEquals("bbbbbbbbbbb", secondReader.videos(CHANNEL_ID, requireNotNull(second.nextKey)).videos.single().id)
            assertEquals(6, fixture.server.requestCount)
        }
    }

    @Test fun reopeningAPlaylistCannotExpireTheBackStacksContinuation() = runBlocking {
        Fixture { request ->
            val body = JSONObject(request.body.readUtf8())
            val row = """{"playlistVideoRenderer":{"videoId":"bbbbbbbbbbb","setVideoId":"entry-two","title":{"simpleText":"Second"}}}"""
            if (body.has("continuation")) """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[$row]}}]}"""
            else """{"metadata":{"playlistMetadataRenderer":{"title":"Lessons"}},"contents":{"playlistVideoListRenderer":{"contents":[
                {"playlistVideoRenderer":{"videoId":"aaaaaaaaaaa","setVideoId":"entry-one","title":{"simpleText":"First"}}},
                {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"playlist-next"}}}}
            ]}}}"""
        }.use { fixture ->
            val firstReader = fixture.sources.playlist()
            val first = requireNotNull(firstReader.playlist("PLlessons"))
            val secondReader = fixture.sources.playlist()
            val second = requireNotNull(secondReader.playlist("PLlessons"))
            assertEquals("bbbbbbbbbbb", firstReader.playlistNext("PLlessons", requireNotNull(first.nextKey))!!.entries.single().videoId)
            assertEquals("bbbbbbbbbbb", secondReader.playlistNext("PLlessons", requireNotNull(second.nextKey))!!.entries.single().videoId)
            assertEquals(4, fixture.server.requestCount)
        }
    }

    private class Fixture(response: (RecordedRequest) -> String) : Closeable {
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setBody(response(request))
            }
            start()
        }
        private val store = PreferenceStore.of(InstrumentationRegistry.getInstrumentation().targetContext,
            "catalog-reader-ownership-${System.nanoTime()}")
        private val context = RequestContext(visitor = "fixture", generation = 71)
        private val session = CatalogTestSession { context }
        private val http = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).addInterceptor { chain ->
            val request = chain.request()
            chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
        }.build()
        val sources = ContentRepositories(MediaClient(http) { context }, store, coreSession = session)
        override fun close() {
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
            server.close()
            store.clearAll()
        }
    }

    private companion object {
        const val CHANNEL_ID = "UC_x5XG1OV2P6uZZ5FSM9Ttw"
        fun reels(id: String, cursor: String? = null) = """{"entries":[{"command":{"reelWatchEndpoint":{"videoId":"$id"}}}]
            ${cursor?.let { ",\"continuation\":\"$it\"" }.orEmpty()}}"""
        fun videoPage(id: String, cursor: String) = """{"contents":{"richGridRenderer":{"contents":[
            {"videoRenderer":{"videoId":"$id","title":{"simpleText":"Video"}}},
            {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$cursor"}}}}
        ]}}}"""
        fun continuedVideo(id: String) = """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
            {"videoRenderer":{"videoId":"$id","title":{"simpleText":"Next"}}}
        ]}}]}"""
        fun channelLanding() = """{"metadata":{"channelMetadataRenderer":{"externalId":"$CHANNEL_ID","title":"Lessons"}},
            "contents":{"twoColumnBrowseResultsRenderer":{"tabs":[
                {"tabRenderer":{"tabIdentifier":"home","selected":true,"content":{"richGridRenderer":{"contents":[]}}}},
                {"tabRenderer":{"tabIdentifier":"videos","endpoint":{"browseEndpoint":{"browseId":"$CHANNEL_ID","params":"server-videos"}}}}
            ]}}}"""
    }
}
