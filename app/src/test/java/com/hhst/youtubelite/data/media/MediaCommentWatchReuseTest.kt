package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.comments.domain.*
import com.liskovsoft.youtubeapi.videoinfo.V2.loadWatch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MediaCommentWatchReuseTest {
    @Test fun watchAndCommentsShareOneNetworkOpening() = runBlocking {
        val f = DiscussionFixture(shared = SharedWatchReads())
        f.client.read { context, http ->
            f.shared!!.read(f.target.id, context, http, fresh = false) { id, ctx, transport ->
                loadWatch(id, ctx, http = transport)
            }.requireValue()
        }
        assertEquals(listOf("next"), f.paths)
        val page = f.repository.comments(f.target, CommentSort.Top, null)
        assertEquals(1, page.threads.size)
        assertEquals(listOf("next", "browse"), f.paths)
    }

    @Test fun commentRefreshReusesTheWarmWatchOpeningAndReadsFreshPermissions() = runBlocking {
        val f = DiscussionFixture(shared = SharedWatchReads())
        f.repository.comments(f.target, CommentSort.Top, null)
        f.repository.comments(f.target, CommentSort.Top, null)
        assertEquals(listOf("next", "browse", "browse"), f.paths)
    }

    @Test fun clearingTheWatchCacheReadsOneNewOpeningSharedWithTheNextCommentRefresh() = runBlocking {
        val f = DiscussionFixture(shared = SharedWatchReads())
        f.repository.comments(f.target, CommentSort.Top, null)
        val shared = requireNotNull(f.shared)
        shared.clear()
        f.client.read { context, http ->
            shared.read(f.target.id, context, http, fresh = false) { id, ctx, transport ->
                loadWatch(id, ctx, http = transport)
            }.requireValue()
        }
        f.repository.comments(f.target, CommentSort.Top, null)
        assertEquals(listOf("next", "browse", "next", "browse"), f.paths)
    }

    @Test fun aDifferentGenerationCannotReuseThePreviousAccountsWatchOpening() = runBlocking {
        val f = DiscussionFixture(shared = SharedWatchReads())
        f.client.read { context, http ->
            f.shared!!.read(f.target.id, context, http, fresh = false) { id, ctx, transport ->
                loadWatch(id, ctx, http = transport)
            }.requireValue()
        }
        f.account.invalidate()
        f.repository.comments(f.target, CommentSort.Top, null)
        assertEquals(listOf("next", "next", "browse"), f.paths)
    }

    @Test fun anOpeningWithoutACreationCapabilityCannotInventOneFromTheVideoId() = runBlocking {
        val f = DiscussionFixture()
        f.pages["root"] = DiscussionFixture.page(DiscussionFixture.comment(), canCreate = false)
        f.repository.comments(f.target, CommentSort.Top, null)
        val count = f.paths.size
        assertTrue(runCatching { f.repository.perform(CommentNavigationRequest.SubmitComment(f.target, "Message")) }.isFailure)
        assertEquals(count, f.paths.size)
    }
}
