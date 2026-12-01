package com.hhst.youtubelite.data.media

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

class SharedWatchPrefetchTest {

    private val nextBody = """{
      "currentVideoEndpoint":{"watchEndpoint":{"videoId":"Ra5IErty6Ng"}},
      "contents":{"singleColumnWatchNextResults":{"results":{"results":{"contents":[
        {"slimVideoMetadataSectionRenderer":{"contents":[
          {"videoMetadataViewModel":{"title":{"content":"Asking my friends who I really am"}}},
          {"slimOwnerRenderer":{"channelName":"Hyoyoung Park"}}
        ]}},
        {"itemSectionRenderer":{"targetId":"watch-next-feed","contents":[
          {"videoWithContextRenderer":{"videoId":"relvid00001","headline":{"runs":[{"text":"Next Vlog"}]}}}
        ]}}
      ]}}}}
    }"""

    private val playerBody = """{
      "videoDetails":{"videoId":"Ra5IErty6Ng","title":"Asking my friends who I really am","author":"Hyoyoung Park","channelId":"UC1234567890123456789012","lengthSeconds":"1609","viewCount":"25000"}
    }"""

    @Test fun prefetchWatchCoalescesWithWatchAndSkipsPrivateBrowsing() = runBlocking {
        val nextCalls = AtomicInteger()
        val http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                val body = when {
                    url.contains("/youtubei/v1/next") -> {
                        nextCalls.incrementAndGet()
                        nextBody
                    }
                    url.contains("/youtubei/v1/player") -> playerBody
                    else -> "{}"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        var privateMode = true
        val shared = SharedWatchReads()
        val repo = MediaWatchRepository(
            client = MediaClient(http),
            shared = shared,
            privateBrowsing = { privateMode },
        )

        repo.prefetchWatch("Ra5IErty6Ng")
        repo.awaitPrefetch()
        assertEquals(0, nextCalls.get())

        privateMode = false
        repo.prefetchWatch("Ra5IErty6Ng")
        repo.prefetchWatch("Ra5IErty6Ng")
        repo.awaitPrefetch()
        assertEquals(1, nextCalls.get())

        val page = repo.watch("Ra5IErty6Ng")
        assertEquals("Asking my friends who I really am", page.video.title)
        assertEquals(listOf("relvid00001"), page.related.map { it.id })
        assertEquals(1, nextCalls.get())
    }
}
