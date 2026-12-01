package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.comments.domain.*
import com.hhst.youtubelite.watch.domain.SignInRequiredException
import com.hhst.youtubelite.watch.domain.UnconfirmedActionException
import com.hhst.youtubelite.watch.domain.VideoRating
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.CommentCursor
import com.liskovsoft.youtubeapi.videoinfo.V2.CommentHandle
import com.liskovsoft.youtubeapi.videoinfo.V2.CommentThreadPage
import com.liskovsoft.youtubeapi.videoinfo.V2.CommentVote
import com.liskovsoft.youtubeapi.videoinfo.V2.DiscussionComment
import com.liskovsoft.youtubeapi.videoinfo.V2.DiscussionSession
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import com.liskovsoft.youtubeapi.videoinfo.V2.execute
import com.liskovsoft.youtubeapi.videoinfo.V2.loadWatch
import com.liskovsoft.youtubeapi.videoinfo.V2.CommentThread as CoreThread
import kotlinx.coroutines.CancellationException
import java.util.UUID

/** Keeps MSC capabilities behind the application's comment IDs and paging cursors. */
internal class MediaVideoCommentsRepository(
    private val client: MediaClient,
    private val shared: SharedWatchReads?,
    private val session: () -> AccountSession,
) : CommentsRepository, CommentActions {
    private class Discussion {
        var thread: CoreThread? = null
        val handles = mutableMapOf<String, CommentHandle>()
        val cursors = mutableMapOf<String, Cursor>()
    }
    private class Cursor(val value: CommentCursor, val parentId: String?)
    private val lock = Any()
    private var generation = Long.MIN_VALUE
    private val discussions = LinkedHashMap<String, Discussion>(8, .75f, true)

    private fun discussion(videoId: String, current: Long): Discussion = synchronized(lock) {
        if (current < generation) throw CancellationException("Session changed")
        if (current != generation) {
            generation = current
            discussions.clear()
        }
        discussions.getOrPut(videoId) { Discussion() }.also {
            while (discussions.size > 16) discussions.remove(discussions.keys.first())
        }
    }

    override suspend fun comments(target: CommentTarget, sort: CommentSort, cursor: String?): CommentsPage {
        require(target is CommentTarget.Video)
        return client.read { context, http ->
            val discussion = discussion(target.id, context.generation)
            if (cursor != null) {
                val (thread, issued) = synchronized(discussion) {
                    val active = discussion.thread ?: throw CancellationException("Discussion changed")
                    val found = discussion.cursors[cursor]?.takeIf { it.parentId == null }
                        ?: throw CancellationException("Discussion changed")
                    active to found
                }
                val page = thread.next(issued.value, http).requireValue()
                synchronized(discussion) {
                    if (discussion.thread !== thread) throw CancellationException("Discussion changed")
                    discussion.remember(page)
                    CommentsPage(page.total.orEmpty(), page.comments.mapNotNull { it.thread() },
                        discussion.cursor(page.next), turnedOff = page.turnedOff, sortFallback = false)
                }
            } else {
                val account = session()
                if (account.snapshot().generation != context.generation) throw CancellationException("Session changed")
                val opened = shared?.let { reads ->
                    account.execute { current ->
                        reads.read(target.id, current, http, fresh = false) { id, ctx, transport ->
                            loadWatch(id, ctx, http = transport)
                        }
                    }.requireValue()
                }
                val thread = DiscussionSession(account, http, preferLightReads = true).openVideo(target.id, opened, http).requireValue()
                val initial = thread.load(if (sort == CommentSort.Newest) 1 else 0, http).requireValue()
                // The two app choices follow the service's ordered sort menu.
                val order = initial.sortOrders.getOrNull(if (sort == CommentSort.Newest) 1 else 0)
                val fallback = sort == CommentSort.Newest && order == null
                synchronized(discussion) {
                    discussion.thread = thread
                    discussion.handles.clear()
                    discussion.cursors.clear()
                    discussion.remember(initial)
                    CommentsPage(initial.total.orEmpty(), initial.comments.mapNotNull { it.thread() },
                        discussion.cursor(initial.next), turnedOff = initial.turnedOff, sortFallback = fallback)
                }
            }
        }
    }

    override suspend fun repliesPage(target: CommentTarget, thread: CommentThread, cursor: String?): RepliesPage {
        require(target is CommentTarget.Video)
        return client.read { context, http ->
            val discussion = discussion(target.id, context.generation)
            val core = synchronized(discussion) { discussion.thread ?: throw CancellationException("Discussion changed") }
            val page = if (cursor == null) {
                val handle = synchronized(discussion) {
                    if (discussion.thread !== core) throw CancellationException("Discussion changed")
                    discussion.handles[thread.id] ?: throw CancellationException("Discussion changed")
                }
                if (!handle.permissions.canLoadReplies) return@read RepliesPage(emptyList(), null)
                core.replies(handle, http).requireValue()
            } else {
                val issued = synchronized(discussion) {
                    if (discussion.thread !== core) throw CancellationException("Discussion changed")
                    discussion.cursors[cursor]?.takeIf { it.parentId == thread.id }
                        ?: throw CancellationException("Discussion changed")
                }
                core.next(issued.value, http).requireValue()
            }
            synchronized(discussion) {
                if (discussion.thread !== core) throw CancellationException("Discussion changed")
                discussion.remember(page)
                RepliesPage(page.comments.filter { it.content.id != thread.id }.mapNotNull { it.reply() },
                    discussion.cursor(page.next, thread.id))
            }
        }
    }

    override suspend fun perform(request: CommentNavigationRequest): CommentMutation {
        val target = request.target as? CommentTarget.Video ?: throw UnsupportedOperationException()
        try {
            return client.write(invalidateKeys = null) { context, http ->
                if (!context.signedIn) throw SignInRequiredException()
                val discussion = discussion(target.id, context.generation)
                val (core, handle) = synchronized(discussion) {
                    val active = discussion.thread ?: throw UnconfirmedActionException()
                    val requiredHandle = when (request) {
                        is CommentNavigationRequest.SubmitComment -> null
                        is CommentNavigationRequest.SubmitReply -> discussion.handles[request.threadId] ?: throw UnconfirmedActionException()
                        is CommentNavigationRequest.DeleteComment -> discussion.handles[request.commentId] ?: throw UnconfirmedActionException()
                        is CommentNavigationRequest.LikeComment -> discussion.handles[request.commentId] ?: throw UnconfirmedActionException()
                        is CommentNavigationRequest.DislikeComment -> discussion.handles[request.commentId] ?: throw UnconfirmedActionException()
                        else -> throw UnsupportedOperationException()
                    }
                    active to requiredHandle
                }
                val result = when (request) {
                    is CommentNavigationRequest.SubmitComment -> core.create(request.body, http)
                    is CommentNavigationRequest.SubmitReply -> core.reply(handle!!, request.body, http)
                    is CommentNavigationRequest.DeleteComment -> core.delete(handle!!, http)
                    is CommentNavigationRequest.LikeComment -> core.rate(handle!!, vote(request.rating, request.previous), http)
                    is CommentNavigationRequest.DislikeComment -> core.rate(handle!!, vote(request.rating, request.previous), http)
                    else -> throw UnsupportedOperationException()
                }.requireValue()
                if (!result.confirmed) throw UnconfirmedActionException()
                shared?.evictVideo(target.id)
                synchronized(discussion) {
                    if (discussion.thread === core) {
                        if (request is CommentNavigationRequest.DeleteComment) discussion.handles.remove(request.commentId)
                        result.comment?.let { updated -> updated.content.id?.let { discussion.handles[it] = updated } }
                    }
                }
                CommentMutation(result.comment?.thread())
            }
        } catch (error: MediaException) {
            if (error.failure.code == "session_changed") throw CancellationException("Session changed")
            if (error.failure.kind == RequestFailure.AUTH) {
                throw SignInRequiredException()
            }
            throw error
        }
    }

    private fun Discussion.remember(page: CommentThreadPage) {
        page.comments.forEach { handle -> handle.content.id?.let { handles[it] = handle } }
    }

    private fun Discussion.cursor(value: CommentCursor?, parentId: String? = null): String? = value?.let {
        cursors.entries.firstOrNull { entry -> entry.value.value === value && entry.value.parentId == parentId }?.key
            ?: UUID.randomUUID().toString().also { token -> cursors[token] = Cursor(it, parentId) }
    }

    private fun CommentHandle.thread(): CommentThread? {
        val row = content
        val id = row.id ?: return null
        return CommentThread(id, row.author(), row.published.orEmpty(), row.text.orEmpty(), row.likeCount.orEmpty(),
            row.replyCount?.filter(Char::isDigit)?.toIntOrNull() ?: 0, authorChannelId = row.authorId.orEmpty(),
            ownedByViewer = permissions.canDelete, runs = row.textRuns(), rating = row.rating(),
            canLoadReplies = permissions.canLoadReplies)
    }

    private fun CommentHandle.reply(): CommentReply? {
        val row = content
        val id = row.id ?: return null
        return CommentReply(id, row.author(), row.published.orEmpty(), row.text.orEmpty(), row.likeCount.orEmpty(),
            row.authorId.orEmpty(), permissions.canDelete, runs = row.textRuns(), rating = row.rating())
    }

    private fun DiscussionComment.author() = CommentAuthor(author.orEmpty(), "", authorPhoto.orEmpty())
    private fun DiscussionComment.rating() = when (viewerRating) {
        "LIKE" -> VideoRating.Like
        "DISLIKE" -> VideoRating.Dislike
        else -> VideoRating.None
    }
    private fun vote(rating: VideoRating, previous: VideoRating) = when (rating) {
        VideoRating.Like -> CommentVote.LIKE
        VideoRating.Dislike -> CommentVote.DISLIKE
        VideoRating.None -> if (previous == VideoRating.Dislike) CommentVote.UNDISLIKE else CommentVote.UNLIKE
    }
    private fun DiscussionComment.textRuns() = runs.map { run ->
        val link = when {
            run.videoId?.matches(Regex("[A-Za-z0-9_-]{11}")) == true -> CommentLink.Video(run.videoId.orEmpty(), run.seconds?.toLong()?.takeIf { it >= 0 })
            run.channelId?.matches(Regex("UC[A-Za-z0-9_-]{22}")) == true -> CommentLink.Channel(run.channelId.orEmpty())
            else -> run.url?.let(::safeCommentUrl)?.let(CommentLink::External)
        }
        CommentTextRun(run.text, link, run.bold, run.italic, run.strikethrough)
    }
}
