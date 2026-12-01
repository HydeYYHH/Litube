package com.hhst.youtubelite.data.media

import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.comments.domain.CommentAction
import com.hhst.youtubelite.comments.domain.CommentsContent
import com.hhst.youtubelite.comments.presentation.CommentsViewModel
import com.hhst.youtubelite.watch.domain.VideoRating
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaCommentRatingFlowTest {
    @Before fun setup() { Dispatchers.setMain(Dispatchers.Unconfined) }
    @After fun cleanup() { Dispatchers.resetMain() }

    @Test fun acknowledgedLikesUpdateTheDisplayedStateSoTheNextTapSendsUnlike() = runBlocking {
        val fixture = DiscussionFixture()
        fixture.action = """{"status":"STATUS_SUCCEEDED"}"""
        val model = CommentsViewModel(fixture.repository, SavedStateHandle(), fixture.target)
        try {
            withTimeout(5_000) { model.uiState.first { it.content is CommentsContent.Ready } }
            model.onAction(CommentAction.LikeThread("parent"))
            val liked = withTimeout(5_000) {
                model.uiState.first { state ->
                    !state.actionPending && (state.content as? CommentsContent.Ready)
                        ?.threads?.singleOrNull()?.rating == VideoRating.Like
                }
            }
            assertEquals("11", (liked.content as CommentsContent.Ready).threads.single().likes)
            assertTrue(fixture.bodies.last().contains("\"actions\":[\"LIKE\"]"))
            model.onAction(CommentAction.LikeThread("parent"))
            val unliked = withTimeout(5_000) {
                model.uiState.first { state ->
                    !state.actionPending && (state.content as? CommentsContent.Ready)
                        ?.threads?.singleOrNull()?.rating == VideoRating.None
                }
            }
            assertEquals("10", (unliked.content as CommentsContent.Ready).threads.single().likes)
            assertTrue(fixture.bodies.last().contains("\"actions\":[\"UNLIKE\"]"))
            assertEquals(listOf("next", "browse", "perform_comment_action", "perform_comment_action"), fixture.paths)
        } finally {
            model.dispose()
        }
    }

    @Test fun authorizationRefreshShowsOnlyCurrentRepliesAndPagingRestoresTheirActions() = runBlocking {
        val fixture = DiscussionFixture()
        val model = CommentsViewModel(fixture.repository, SavedStateHandle(), fixture.target)
        try {
            withTimeout(5_000) { model.uiState.first { it.content is CommentsContent.Ready } }
            model.onAction(CommentAction.ToggleReplies("parent"))
            withTimeout(5_000) {
                model.uiState.first { state ->
                    (state.content as? CommentsContent.Ready)?.threads?.singleOrNull()
                        ?.let { it.replies.size == 1 && !it.repliesLoading } == true
                }
            }
            model.onAction(CommentAction.LoadMoreReplies("parent"))
            withTimeout(5_000) {
                model.uiState.first { state ->
                    (state.content as? CommentsContent.Ready)?.threads?.singleOrNull()
                        ?.let { it.replies.size == 2 && !it.repliesLoading } == true
                }
            }
            model.refreshAuthorization()
            withTimeout(5_000) {
                model.uiState.first { state ->
                    !state.refreshing && fixture.paths.size >= 7 &&
                        (state.content as? CommentsContent.Ready)?.threads?.singleOrNull()
                            ?.let { it.replies.size == 1 && !it.repliesLoading } == true
                }
            }
            // Refreshing opens just the current replies page, without replaying the older pages.
            assertEquals(7, fixture.paths.size)
            val current = (model.uiState.value.content as CommentsContent.Ready).threads.single()
            assertEquals(listOf("child"), current.replies.map { it.id })
            model.onAction(CommentAction.LoadMoreReplies("parent"))
            withTimeout(5_000) {
                model.uiState.first { state ->
                    (state.content as? CommentsContent.Ready)?.threads?.singleOrNull()
                        ?.let { it.replies.size == 2 && !it.repliesLoading } == true
                }
            }
            model.onAction(CommentAction.LikeReply("parent", "last-child"))
            val rated = withTimeout(5_000) { model.uiState.first { !it.actionPending } }
            val reply = (rated.content as CommentsContent.Ready).threads.single().replies.single { it.id == "last-child" }
            assertEquals(VideoRating.Like, reply.rating)
            assertEquals(1, fixture.paths.count { it == "perform_comment_action" })
        } finally {
            model.dispose()
        }
    }
}
