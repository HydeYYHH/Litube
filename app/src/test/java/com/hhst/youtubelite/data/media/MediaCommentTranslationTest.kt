package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.comments.domain.CommentTarget
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class MediaCommentTranslationTest {
    @Test fun translationUsesOnlyYouTubeAndWorksWithoutAnAccount() = runBlocking {
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            assertEquals("www.youtube.com", chain.request().url.host)
            assertEquals("/youtubei/v1/comment/perform_comment_action", chain.request().url.encodedPath)
            assertNull(chain.request().header("Authorization"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"frameworkUpdates":{"entityBatchUpdate":{"mutations":[{"payload":{
                    "commentEntityPayload":{"translatedContent":{"content":"Translated comment"}}
                }}]}}}""".toResponseBody()).build()
        }.build()
        val repository = MediaCommentsRepository(MediaClient(http) { RequestContext() })
        assertTrue(repository.supportsTranslation)
        assertEquals("Translated comment", repository.translate(CommentTarget.Video("abcdefghijk"), "comment", "Original", "en"))
        assertEquals(1, calls)
    }

    @Test fun anUnknownResponseRemainsAFailureAndDoesNotFallBackToAnotherService() = runBlocking {
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{}".toResponseBody()).build()
        }.build()
        val failure = runCatching {
            MediaCommentsRepository(MediaClient(http) { RequestContext() })
                .translate(CommentTarget.Video("abcdefghijk"), "comment", "Original", "en")
        }.exceptionOrNull()
        assertEquals("unknown_comment_translation", (failure as MediaException).failure.code)
        assertEquals(1, calls)
    }
}
