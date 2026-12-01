package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.comments.domain.CommentSort
import com.hhst.youtubelite.comments.domain.CommentTarget
import com.hhst.youtubelite.post.domain.PostIdentity
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MediaPostCommentsRepositoryTest {
    @Test fun openingSortingPagingAndRepliesAllFollowThePostBrowseLane() = runBlocking {
        val calls = mutableListOf<Pair<String, String>>()
        val account = AccountSession(RequestContext(webSession = WebSession("SAPISID=fixture"), generation = 7))
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            calls += request.url.encodedPath to body
            val text = when {
                request.method == "GET" -> """<script>var ytInitialData = {"contents":[{"backstagePostRenderer":{"postId":"Ugkx_post","contentText":{"simpleText":"Post"}}},{"itemSectionRenderer":{"sectionIdentifier":"comment-item-section",
                    "contents":[{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"top"}}}} ]}}]};</script>"""
                body.contains("\"continuation\":\"top\"") -> postPage(DiscussionFixture.comment("sort-seed"), sorts = true)
                    .replace("\"token\":\"root\"", "\"token\":\"top\"")
                    .replace("\"token\":\"sorted\"", "\"token\":\"newest\"")
                    .replaceFirst("\"contents\":[", "\"contents\":[{\"commentsHeaderRenderer\":{\"countText\":{\"simpleText\":\"42 Comments\"}}},")
                body.contains("\"continuation\":\"newest\"") -> postPage(DiscussionFixture.comment("thread"), next = "more")
                body.contains("\"continuation\":\"replies\"") -> postPage(DiscussionFixture.comment("reply"))
                body.contains("\"continuation\":\"more\"") -> postPage(DiscussionFixture.comment("second"))
                else -> error("Unexpected post read: ${request.url}")
            }
            if (request.method == "POST") {
                assertEquals("/youtubei/v1/browse", request.url.encodedPath)
                assertTrue(body.contains("\"clientName\":\"WEB\""))
                assertTrue(request.header("Authorization")!!.startsWith("SAPISIDHASH "))
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(text.toResponseBody()).build()
        }.build(), account::snapshot)
        val repository = MediaCommentsRepository(client)
        val target = CommentTarget.Post(PostIdentity("", "Ugkx_post"))
        val page = repository.comments(target, CommentSort.Newest, null)
        assertEquals("42 Comments", page.total)
        assertEquals("thread", page.threads.single().id)
        assertNotEquals("more", page.nextCursor)
        assertFalse(page.sortFallback)
        val openedCalls = calls.size
        assertTrue(runCatching { repository.comments(CommentTarget.Post(PostIdentity("", "Ugkx_other")), CommentSort.Top, page.nextCursor) }.isFailure)
        assertEquals(openedCalls, calls.size)
        val replies = repository.repliesPage(target, page.threads.single(), null)
        assertEquals("reply", replies.replies.single().id)
        val next = repository.comments(target, CommentSort.Newest, page.nextCursor)
        assertEquals("second", next.threads.single().id)
        assertEquals(5, calls.size)
        account.invalidate()
        assertTrue(runCatching { repository.comments(target, CommentSort.Newest, page.nextCursor) }.isFailure)
        assertEquals(5, calls.size)
    }

    private fun postPage(comment: String, next: String? = null, sorts: Boolean = false) =
        DiscussionFixture.page(comment, next, sorts).replace("/youtubei/v1/next", "/youtubei/v1/browse")
}
