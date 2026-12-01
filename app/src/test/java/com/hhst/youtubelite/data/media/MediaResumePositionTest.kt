package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession

import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class MediaResumePositionTest {
    @Before fun prepare() { MediaSession.initialize(MemoryAuthStore()); ContentSource.fixtures = false }
    @After fun restore() { MediaSession.initialize(MemoryAuthStore()); ContentSource.fixtures = false }

    @Test fun accountProgressUsesAFreshReadAndPreservesZeroAsARealPosition() = runBlocking {
        MockWebServer().use { server ->
            val queries = mutableListOf<String>()
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                queries += chain.request().url.query.orEmpty()
                chain.proceed(chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build())
            }.build()
            val resume = MediaResumePosition(MediaClient(http) { RequestContext(webSession = WebSession("SAPISID=" + "access")) })
            for (position in listOf(42, 0)) {
                server.enqueue(MockResponse().setBody("""{"videoDetails":{"videoId":"abcdefghijk"},"currentVideoEndpoint":{"watchEndpoint":{"startTimeSeconds":$position}}}"""))
                assertEquals(position * 1_000L, resume.load("abcdefghijk"))
            }
            assertEquals(2, server.requestCount)
            assertTrue(queries.all { it.contains("prettyPrint=false") && it.contains("fields=") && it.contains("currentVideoEndpoint") })
        }
    }

    @Test fun recentSharedWatchReadAvoidsDuplicateResumeNetworkRequest() = runBlocking {
        MockWebServer().use { server ->
            val paths = mutableListOf<String>()
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    synchronized(paths) { paths += path }
                    return when {
                        path.endsWith("/next") -> MockResponse().setBody(
                            """{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
                                {"videoPrimaryInfoRenderer":{"title":{"simpleText":"Demo"}}}
                            ]}}}},"currentVideoEndpoint":{"watchEndpoint":{"videoId":"abcdefghijk","startTimeSeconds":91}}}""")
                        path.endsWith("/player") -> MockResponse().setBody(
                            """{"videoDetails":{"videoId":"abcdefghijk","title":"Demo","author":"Channel"}}""")
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build())
            }.build()
            val shared = SharedWatchReads()
            val client = MediaClient(http) { RequestContext(webSession = WebSession("SAPISID=" + "access")) }
            val watch = MediaWatchRepository(client, shared).watch("abcdefghijk")
            assertEquals("abcdefghijk", watch.video.id)
            assertEquals(91_000L, MediaResumePosition(client, shared).load("abcdefghijk"))
            assertEquals(1, paths.count { it.endsWith("/next") })
        }
    }

    @Test fun anonymousAndFixturePlaybackDoNotMakeAccountProgressRequests() = runBlocking {
        MockWebServer().use { server ->
            val http = OkHttpClient.Builder().addInterceptor { error("Unexpected network request") }.build()
            assertNull(MediaResumePosition(MediaClient(http) { RequestContext() }).load("abcdefghijk"))
            ContentSource.fixtures = true
            assertNull(MediaResumePosition(MediaClient(http) { RequestContext(webSession = WebSession("SAPISID=" + "access")) }).load("abcdefghijk"))
            assertEquals(0, server.requestCount)
        }
    }
}
