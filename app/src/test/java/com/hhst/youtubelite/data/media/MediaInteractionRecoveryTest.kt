package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.comments.domain.CommentNavigationRequest
import com.hhst.youtubelite.comments.domain.CommentSort
import com.hhst.youtubelite.comments.domain.CommentTarget
import com.hhst.youtubelite.post.domain.PostIdentity
import com.hhst.youtubelite.watch.domain.UnconfirmedActionException
import com.hhst.youtubelite.watch.domain.VideoRating
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaInteractionRecoveryTest {
    private val identity = PostIdentity("UCauthor", "Ugkx_post")
    private val context = RequestContext(accountId = "account", webSession = WebSession("SAPISID=" + "oauth"), generation = 7)
    private val target = CommentTarget.Video("abcdefghijk")

    private fun client(respond: (String, String) -> String) = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
            .body(respond(request.url.encodedPath, body).toResponseBody()).build()
    }.build()) { context }

    private fun post(status: String = "INDIFFERENT", token: String = "old", selected: Boolean = false) =
        """<script>var ytInitialData = {"backstagePostRenderer":{"postId":"${identity.postId}",
          "voteStatus":"$status","voteCount":{"simpleText":"10"},"actionButtons":{"commentActionButtonsRenderer":{
            "likeButton":{"toggleButtonRenderer":{"defaultServiceEndpoint":{"performCommentActionEndpoint":{"action":"$token-like"}},
              "toggledServiceEndpoint":{"performCommentActionEndpoint":{"action":"$token-unlike"}}}},
            "dislikeButton":{"toggleButtonRenderer":{"defaultServiceEndpoint":{"performCommentActionEndpoint":{"action":"$token-dislike"}},
              "toggledServiceEndpoint":{"performCommentActionEndpoint":{"action":"$token-undislike"}}}}}},
          "backstageAttachment":{"pollRenderer":{"choices":[{"text":{"simpleText":"First"},"selected":$selected,
            "selectServiceEndpoint":{"feedbackEndpoint":{"feedbackToken":"$token-select"}},
            "deselectServiceEndpoint":{"feedbackEndpoint":{"feedbackToken":"$token-deselect"}}}]}}}};</script>"""

    @Test fun anUnacknowledgedPostRatingReadsNewCapabilitiesBeforeOneRetry() = runBlocking {
        val writes = mutableListOf<String>()
        val repository = MediaPostRepository(client { path, body ->
            if (path.startsWith("/post/")) post(token = if (writes.isEmpty()) "old" else "fresh")
            else { writes += body; if (writes.size == 1) "{}" else """{"status":"STATUS_SUCCEEDED"}""" }
        }) { AccountSession(context) }
        repository.post(identity)
        assertEquals(VideoRating.Like, repository.rate(identity, VideoRating.Like, VideoRating.None).rating)
        assertEquals(2, writes.size)
        assertTrue(writes.first().contains("old-like"))
        assertTrue(writes.last().contains("fresh-like"))
    }

    @Test fun anAlreadyCommittedPostRatingIsNotWrittenTwice() = runBlocking {
        var writes = 0
        val repository = MediaPostRepository(client { path, _ ->
            if (path.startsWith("/post/")) post(status = if (writes == 0) "INDIFFERENT" else "LIKE")
            else { writes++; "{}" }
        }) { AccountSession(context) }
        assertEquals(VideoRating.Like, repository.rate(identity, VideoRating.Like, VideoRating.None).rating)
        assertEquals(1, writes)
    }

    @Test fun anUnacknowledgedPollVoteReacquiresTheCurrentSelectedCommand() = runBlocking {
        val writes = mutableListOf<String>()
        val repository = MediaPostRepository(client { path, body ->
            if (path.startsWith("/post/")) post(token = if (writes.isEmpty()) "old" else "fresh")
            else { writes += body; if (writes.size == 1) "{}" else """{"status":"STATUS_SUCCEEDED"}""" }
        }) { AccountSession(context) }
        repository.post(identity)
        assertTrue(repository.vote(identity, 0, true).poll!!.options.single().selected)
        assertEquals(2, writes.size)
        assertTrue(writes.first().contains("old-select"))
        assertTrue(writes.last().contains("fresh-select"))
        assertFalse(writes.last().contains("old-select"))
    }

    @Test fun anUnacknowledgedCommentWriteIsNotAutomaticallyReadBackOrReplayed() = runBlocking {
        val f = DiscussionFixture()
        f.repository.comments(f.target, CommentSort.Top, null)
        f.action = "{}"
        assertTrue(runCatching { f.repository.perform(CommentNavigationRequest.LikeComment(
            f.target, "parent", VideoRating.Like, VideoRating.None)) }.exceptionOrNull() is UnconfirmedActionException)
        assertEquals(3, f.paths.size)
        assertEquals(1, f.paths.count { it == "perform_comment_action" })
    }

    @Test fun anExplicitUnlikeIsNeverReinterpretedFromAnotherRead() = runBlocking {
        val f = DiscussionFixture()
        f.pages["root"] = DiscussionFixture.page(DiscussionFixture.comment(liked = true))
        f.repository.comments(f.target, CommentSort.Top, null)
        f.repository.perform(CommentNavigationRequest.LikeComment(f.target, "parent", VideoRating.None, VideoRating.Like))
        assertTrue(f.bodies.last().contains("UNLIKE"))
        assertFalse(f.bodies.last().contains("UNDISLIKE"))
        assertEquals(3, f.paths.size)
    }

    @Test fun unknownCommentIdsCannotReuseAnotherCommentsPermissions() = runBlocking {
        val f = DiscussionFixture()
        f.repository.comments(f.target, CommentSort.Top, null)
        assertTrue(runCatching { f.repository.perform(CommentNavigationRequest.LikeComment(
            f.target, "unknown", VideoRating.Like, VideoRating.None)) }.exceptionOrNull() is UnconfirmedActionException)
        assertEquals(2, f.paths.size)
    }

    @Test fun removingAPostRatingUsesTheFreshDislikeRemovalCapability() = runBlocking {
        val writes = mutableListOf<String>()
        val repository = MediaPostRepository(client { path, body ->
            if (path.startsWith("/post/")) post(status = if (writes.isEmpty()) "LIKE" else "DISLIKE", token = if (writes.isEmpty()) "old" else "fresh")
            else { writes += body; if (writes.size == 1) "{}" else """{"status":"STATUS_SUCCEEDED"}""" }
        }) { AccountSession(context) }
        repository.post(identity)
        assertEquals(VideoRating.None, repository.rate(identity, VideoRating.None, VideoRating.Like).rating)
        assertEquals(2, writes.size)
        assertTrue(writes.first().contains("old-unlike"))
        assertTrue(writes.last().contains("fresh-undislike"))
    }

    @Test fun absentPollSelectionFlagsCannotConfirmARemovalOrReplayFeedback() = runBlocking {
        var writes = 0
        val repository = MediaPostRepository(client { path, _ ->
            if (path.startsWith("/post/")) {
                if (writes == 0) post(selected = true) else post().replace("\"selected\":false,", "")
            } else { writes++; "{}" }
        }) { AccountSession(context) }
        repository.post(identity)
        assertTrue(runCatching { repository.vote(identity, 0, false) }.exceptionOrNull() is UnconfirmedActionException)
        assertEquals(1, writes)
    }
}
