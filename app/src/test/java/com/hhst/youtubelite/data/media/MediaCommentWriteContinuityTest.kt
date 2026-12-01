package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.comments.domain.*
import com.hhst.youtubelite.watch.domain.VideoRating
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MediaCommentWriteContinuityTest {
    @Test fun invalidatedCoreHandlesCancelBeforeWritingEvenIfTheHostSnapshotIsStale() = runBlocking {
        val f = DiscussionFixture()
        f.repository.comments(f.target, CommentSort.Top, null)
        val stale = f.account.snapshot()
        f.snapshot = { stale }
        f.account.invalidate()
        val failure = runCatching {
            f.repository.perform(CommentNavigationRequest.LikeComment(f.target, "parent", VideoRating.Like, VideoRating.None))
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(listOf("next", "browse"), f.paths)
    }

    @Test fun aGenerationChangeDuringMutationRejectsTheLateResponseWithoutReplay() = runBlocking {
        val f = DiscussionFixture()
        f.repository.comments(f.target, CommentSort.Top, null)
        f.onRequest = { request, _ ->
            if (request.url.encodedPath.endsWith("perform_comment_action")) f.account.invalidate()
        }
        assertTrue(runCatching { f.repository.perform(CommentNavigationRequest.LikeComment(f.target, "parent", VideoRating.Like, VideoRating.None)) }.isFailure)
        assertEquals(3, f.paths.size)
        assertEquals(1, f.paths.count { it == "perform_comment_action" })
    }
}
