package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.comments.domain.*
import com.hhst.youtubelite.watch.domain.VideoRating
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MediaCommentRepliesTest {
    @Test fun aSelfRepeatingReplyContinuationDoesNotStartAnotherPage() = runBlocking {
        val f = DiscussionFixture()
        f.pages["replies"] = DiscussionFixture.page(DiscussionFixture.comment("child"), "replies")
            .replace("/youtubei/v1/next", "/youtubei/v1/browse")
        val parent = f.repository.comments(f.target, CommentSort.Top, null).threads.single()
        val replies = f.repository.repliesPage(f.target, parent, null)
        assertEquals("child", replies.replies.single().id)
        assertNull(replies.nextCursor)
        assertEquals(3, f.paths.size)
    }

    @Test fun repliesExcludeTheRepeatedParentAndUseTheirOwnOpaqueCursor() = runBlocking {
        val f = DiscussionFixture()
        f.pages["replies"] = DiscussionFixture.page(DiscussionFixture.comment() + "," + DiscussionFixture.comment("child"), "reply-next")
        val parent = f.repository.comments(f.target, CommentSort.Top, null).threads.single()
        assertNull(parent.replyKey)
        assertTrue(parent.canLoadReplies)
        val first = f.repository.repliesPage(f.target, parent, null)
        assertEquals(listOf("child"), first.replies.map { it.id })
        assertNotEquals("reply-next", first.nextCursor)
        val second = f.repository.repliesPage(f.target, parent, first.nextCursor)
        assertEquals(listOf("last-child"), second.replies.map { it.id })
        assertNull(second.nextCursor)
        f.repository.perform(CommentNavigationRequest.LikeComment(f.target, "child", VideoRating.Like, VideoRating.None))
        assertTrue(f.bodies.last().contains("LIKE"))
        assertEquals(listOf("next", "browse", "browse", "next", "perform_comment_action"), f.paths)
    }

    @Test fun replyCursorCannotBeUsedForRootOrAnotherParent() = runBlocking {
        val f = DiscussionFixture()
        f.pages["root"] = DiscussionFixture.page(DiscussionFixture.comment() + "," + DiscussionFixture.comment("other"))
        val rows = f.repository.comments(f.target, CommentSort.Top, null).threads
        val cursor = f.repository.repliesPage(f.target, rows.first(), null).nextCursor!!
        val count = f.paths.size
        assertTrue(runCatching { f.repository.comments(f.target, CommentSort.Top, cursor) }.isFailure)
        assertTrue(runCatching { f.repository.repliesPage(f.target, rows.last(), cursor) }.isFailure)
        assertEquals(count, f.paths.size)
    }
}
