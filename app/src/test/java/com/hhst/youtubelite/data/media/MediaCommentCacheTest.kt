package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.comments.domain.*
import com.hhst.youtubelite.watch.domain.VideoRating
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MediaCommentCacheTest {
    @Test fun forgedContinuationsNeverReachTheNetwork() = runBlocking {
        val f = DiscussionFixture()
        assertTrue(runCatching { f.repository.comments(f.target, CommentSort.Top, "forged") }.exceptionOrNull() is CancellationException)
        assertTrue(f.paths.isEmpty())
    }

    @Test fun cursorsBelongToTheirVideoAndTheirRepository() = runBlocking {
        val f = DiscussionFixture()
        val cursor = f.repository.comments(f.target, CommentSort.Top, null).nextCursor!!
        val count = f.paths.size
        assertTrue(runCatching { f.repository.comments(CommentTarget.Video("01234567890"), CommentSort.Top, cursor) }.isFailure)
        val other = MediaCommentsRepository(f.client, coreSession = { f.account })
        assertTrue(runCatching { other.comments(f.target, CommentSort.Top, cursor) }.isFailure)
        assertEquals(count, f.paths.size)
    }

    @Test fun rootRefreshExpiresEarlierCursorsAndRevokesOmittedActions() = runBlocking {
        val f = DiscussionFixture()
        val first = f.repository.comments(f.target, CommentSort.Top, null)
        f.pages["root"] = DiscussionFixture.page(DiscussionFixture.comment(writable = false))
        val fresh = f.repository.comments(f.target, CommentSort.Top, null)
        assertFalse(fresh.threads.single().ownedByViewer)
        val count = f.paths.size
        assertTrue(runCatching { f.repository.comments(f.target, CommentSort.Top, first.nextCursor) }.isFailure)
        assertTrue(runCatching { f.repository.perform(CommentNavigationRequest.DeleteComment(f.target, "parent", "parent")) }.isFailure)
        assertEquals(count, f.paths.size)
    }

    @Test fun accountGenerationChangeRejectsEarlierCapabilitiesBeforeWriting() = runBlocking {
        val f = DiscussionFixture()
        val first = f.repository.comments(f.target, CommentSort.Top, null)
        f.account.invalidate()
        val count = f.paths.size
        assertTrue(runCatching { f.repository.comments(f.target, CommentSort.Top, first.nextCursor) }.isFailure)
        assertTrue(runCatching { f.repository.perform(CommentNavigationRequest.LikeComment(f.target, "parent", VideoRating.Like, VideoRating.None)) }.isFailure)
        assertEquals(count, f.paths.size)
        f.repository.comments(f.target, CommentSort.Top, null)
        f.repository.perform(CommentNavigationRequest.LikeComment(f.target, "parent", VideoRating.Like, VideoRating.None))
        assertEquals(count + 3, f.paths.size)
    }

    @Test fun allVisibleCommentHandlesRemainUsableBeyondThePostCacheLimit() = runBlocking {
        val f = DiscussionFixture()
        f.pages["root"] = DiscussionFixture.page((0..39).joinToString(",") { DiscussionFixture.comment("comment-$it", prefix = "$it-") })
        assertEquals(40, f.repository.comments(f.target, CommentSort.Top, null).threads.size)
        f.repository.perform(CommentNavigationRequest.LikeComment(f.target, "comment-0", VideoRating.Like, VideoRating.None))
        assertTrue(f.bodies.last().contains("0-LIKE"))
        assertEquals(3, f.paths.size)
    }
}
