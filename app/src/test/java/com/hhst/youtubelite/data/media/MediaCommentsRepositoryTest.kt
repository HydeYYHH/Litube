package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.comments.domain.*
import com.hhst.youtubelite.watch.domain.SignInRequiredException
import com.hhst.youtubelite.watch.domain.UnconfirmedActionException
import com.hhst.youtubelite.watch.domain.VideoRating
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MediaCommentsRepositoryTest {
    @Test fun aSortAlreadyDeclaredByTheOpeningSkipsTheDefaultPage() = runBlocking {
        val f = DiscussionFixture()
        f.opening = DiscussionFixture.watch().dropLast(1) + """, "sortFilterSubMenuRenderer":{"subMenuItems":[
            {"title":"Principal","selected":true,"serviceEndpoint":${DiscussionFixture.command("root", "browse")}},
            {"title":"Más recientes","selected":false,"serviceEndpoint":${DiscussionFixture.command("sorted")}}]}}"""
        val page = f.repository.comments(f.target, CommentSort.Newest, null)
        assertEquals("newest", page.threads.single().id)
        assertFalse(page.sortFallback)
        assertEquals(listOf("next", "next"), f.paths)
        assertTrue(f.bodies.last().contains("sorted"))
    }

    @Test fun webDiscussionMapsPresentationAndUsesItsIssuedRoute() = runBlocking {
        val f = DiscussionFixture()
        val page = f.repository.comments(f.target, CommentSort.Top, null)
        val row = page.threads.single()
        assertEquals("45", page.total)
        assertEquals("Author", row.author.displayName)
        assertEquals("https://image.test/avatar", row.author.artwork)
        assertEquals("Hello", row.body)
        assertEquals("UCauthor", row.authorChannelId)
        assertTrue(row.runs.single().bold)
        assertTrue(row.ownedByViewer)
        assertEquals(listOf("next", "browse"), f.paths)
        val next = f.repository.comments(f.target, CommentSort.Top, page.nextCursor)
        assertEquals("second", next.threads.single().id)
        assertNull(next.nextCursor)
    }

    @Test fun newestFollowsTheServerSortOrderWithoutEnglishLabelMatching() = runBlocking {
        val f = DiscussionFixture()
        val page = f.repository.comments(f.target, CommentSort.Newest, null)
        assertEquals("newest", page.threads.single().id)
        assertFalse(page.sortFallback)
        assertEquals(3, f.paths.size)
        assertTrue(f.bodies.last().contains("sorted"))
    }

    @Test fun unavailableNewestReturnsTheServicePageWithAnExplicitFallback() = runBlocking {
        val f = DiscussionFixture()
        f.pages["root"] = DiscussionFixture.page(DiscussionFixture.comment())
        val page = f.repository.comments(f.target, CommentSort.Newest, null)
        assertTrue(page.sortFallback)
        assertEquals("parent", page.threads.single().id)
        assertEquals(2, f.paths.size)
    }

    @Test fun creationRequiresTheObservedServerCapabilityAndPreservesUnknownOutcomes() = runBlocking {
        val f = DiscussionFixture()
        f.repository.comments(f.target, CommentSort.Top, null)
        f.action = "{}"
        val request = CommentNavigationRequest.SubmitComment(f.target, "Message")
        assertTrue(runCatching { f.repository.perform(request) }.exceptionOrNull() is UnconfirmedActionException)
        assertEquals(3, f.paths.size)
        assertTrue(f.bodies.last().contains("create-root"))
        f.action = """{"commentRenderer":{"commentId":"created","contentText":{"simpleText":"Message"}}}"""
        assertEquals("created", f.repository.perform(request).comment!!.id)
        assertEquals(4, f.paths.size)
    }

    @Test fun ratingAndDeleteUseOnlyTheObservedCommentCapabilities() = runBlocking {
        val f = DiscussionFixture()
        f.repository.comments(f.target, CommentSort.Top, null)
        f.repository.perform(CommentNavigationRequest.LikeComment(f.target, "parent", VideoRating.Like, VideoRating.None))
        assertTrue(f.bodies.last().contains("\"actions\":[\"LIKE\"]"))
        f.repository.perform(CommentNavigationRequest.LikeComment(f.target, "parent", VideoRating.None, VideoRating.Like))
        assertTrue(f.bodies.last().contains("\"actions\":[\"UNLIKE\"]"))
        f.repository.perform(CommentNavigationRequest.DeleteComment(f.target, "parent", "parent"))
        val count = f.paths.size
        assertTrue(runCatching { f.repository.perform(CommentNavigationRequest.SubmitReply(f.target, "parent", "parent", "Reply")) }.isFailure)
        assertEquals(count, f.paths.size)
    }

    @Test fun guestCanReadButCannotCreateOrRate() = runBlocking {
        val f = DiscussionFixture(signedIn = false)
        assertEquals(1, f.repository.comments(f.target, CommentSort.Top, null).threads.size)
        assertTrue(runCatching { f.repository.perform(CommentNavigationRequest.SubmitComment(f.target, "Message")) }.exceptionOrNull() is SignInRequiredException)
        assertEquals(2, f.paths.size)
    }
}
