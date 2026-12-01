package com.hhst.youtubelite.comments.domain

import com.hhst.youtubelite.post.domain.PostIdentity
import com.hhst.youtubelite.watch.domain.VideoRating

data class CommentThread(
    val id: String,
    val author: CommentAuthor,
    val age: String,
    val body: String,
    val likes: String,
    val replyCount: Int,
    val replies: List<CommentReply> = emptyList(),
    val authorChannelId: String = "",
    val ownedByViewer: Boolean = false,
    val replyKey: String? = null,
    val repliesNextCursor: String? = null,
    val repliesLoading: Boolean = false,
    val repliesFailed: Boolean = false,
    val runs: List<CommentTextRun> = emptyList(),
    val rating: VideoRating = VideoRating.None,
    val canLoadReplies: Boolean = replyKey != null,
    val translation: CommentTranslation? = null,
)

data class CommentAuthor(val displayName: String, val handle: String, val artwork: String)

data class CommentReply(
    val id: String,
    val author: CommentAuthor,
    val age: String,
    val body: String,
    val likes: String,
    val authorChannelId: String = "",
    val ownedByViewer: Boolean = false,
    val runs: List<CommentTextRun> = emptyList(),
    val rating: VideoRating = VideoRating.None,
    val translation: CommentTranslation? = null,
)

data class CommentTranslation(
    val language: String,
    val text: String? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val showing: Boolean = false,
)

data class CommentsPage(
    val total: String,
    val threads: List<CommentThread>,
    val nextCursor: String?,
    val turnedOff: Boolean = false,
    /** True when Newest was requested but the server offered no such lane, so Top is served instead. */
    val sortFallback: Boolean = false,
)

data class RepliesPage(val replies: List<CommentReply>, val nextCursor: String?)

sealed interface CommentTarget {
    data class Video(val id: String) : CommentTarget
    data class Post(val identity: PostIdentity) : CommentTarget
}

interface CommentsRepository {
    val supportsTranslation: Boolean get() = false
    suspend fun translate(target: CommentTarget, commentId: String, body: String, language: String): String =
        throw UnsupportedOperationException("comment_translation_unavailable")
    /** One replies page for [thread]; [cursor] is null for the first page, the thread's `repliesNextCursor` afterwards. */
    suspend fun repliesPage(target: CommentTarget, thread: CommentThread, cursor: String?): RepliesPage =
        RepliesPage(if (cursor == null) thread.replies else emptyList(), null)
    suspend fun comments(target: CommentTarget, sort: CommentSort, cursor: String?): CommentsPage
    suspend fun comments(videoId: String, sort: CommentSort, cursor: String?): CommentsPage =
        comments(CommentTarget.Video(videoId), sort, cursor)
}

enum class CommentSort { Top, Newest }

sealed interface CommentsContent {
    data object Loading : CommentsContent
    data class Ready(
        val threads: List<CommentThread>,
        val nextCursor: String? = null,
        val loadingMore: Boolean = false,
        val loadMoreFailed: Boolean = false,
    ) : CommentsContent
    data object Empty : CommentsContent
    data object Disabled : CommentsContent
    data object Failed : CommentsContent
}

data class CommentsUiState(
    val videoId: String = "",
    val sort: CommentSort = CommentSort.Top,
    val content: CommentsContent = CommentsContent.Loading,
    val expanded: Set<String> = emptySet(),
    val total: String = "",
    val overlay: CommentsOverlay = CommentsOverlay.None,
    val draft: String = "",
    val actionPending: Boolean = false,
    val refreshing: Boolean = false,
    val pendingAction: CommentNavigationRequest? = null,
    val target: CommentTarget = CommentTarget.Video(videoId),
    val supportedMenuActions: Set<CommentMenuAction> = CommentMenuAction.entries.toSet(),
    val translationAvailable: Boolean = false,
)

/** One overlay at a time; menus keep the panel, its expansion set and its scroll position alive underneath. */
sealed interface CommentsOverlay {
    data object None : CommentsOverlay
    data object SortMenu : CommentsOverlay
    data class ThreadMenu(val threadId: String) : CommentsOverlay
    data class ReplyMenu(val threadId: String, val replyId: String) : CommentsOverlay

    /** `replyId` is null for a new thread and for the thread's own reply action target. */
    data class Composer(
        val threadId: String? = null,
        val replyId: String? = null,
        val editing: Boolean = false,
    ) : CommentsOverlay

    data class DeleteConfirm(val threadId: String, val replyId: String? = null) : CommentsOverlay
}

enum class CommentMenuAction(val label: String, val ownerOnly: Boolean = false) {
    Reply("Reply"),
    Report("Report"),
    Edit("Edit", ownerOnly = true),
    Delete("Delete", ownerOnly = true);

    companion object {
        fun forComment(ownedByViewer: Boolean): List<CommentMenuAction> =
            entries.filter { !it.ownerOnly || ownedByViewer }
    }
}

/**
 * Typed boundaries for interactions this screen does not implement; the host records them, nothing is simulated as a successful write.
 */
sealed interface CommentNavigationRequest {
    val target: CommentTarget? get() = null
    val videoId: String get() = (target as? CommentTarget.Video)?.id.orEmpty()
    data class SubmitComment(override val target: CommentTarget, val body: String) : CommentNavigationRequest {
        constructor(videoId: String, body: String) : this(CommentTarget.Video(videoId), body)
    }
    data class SubmitReply(override val target: CommentTarget, val threadId: String, val commentId: String, val body: String) : CommentNavigationRequest {
        constructor(videoId: String, threadId: String, commentId: String, body: String) : this(CommentTarget.Video(videoId), threadId, commentId, body)
    }
    data class EditComment(override val target: CommentTarget, val threadId: String, val commentId: String, val body: String) : CommentNavigationRequest {
        constructor(videoId: String, threadId: String, commentId: String, body: String) : this(CommentTarget.Video(videoId), threadId, commentId, body)
    }
    data class DeleteComment(override val target: CommentTarget, val threadId: String, val commentId: String) : CommentNavigationRequest {
        constructor(videoId: String, threadId: String, commentId: String) : this(CommentTarget.Video(videoId), threadId, commentId)
    }
    data class LikeComment(override val target: CommentTarget, val commentId: String,
        val rating: VideoRating, val previous: VideoRating) : CommentNavigationRequest {
        constructor(videoId: String, commentId: String, rating: VideoRating, previous: VideoRating) :
            this(CommentTarget.Video(videoId), commentId, rating, previous)
    }
    data class DislikeComment(override val target: CommentTarget, val commentId: String,
        val rating: VideoRating, val previous: VideoRating) : CommentNavigationRequest {
        constructor(videoId: String, commentId: String, rating: VideoRating, previous: VideoRating) :
            this(CommentTarget.Video(videoId), commentId, rating, previous)
    }
    data class ReportComment(override val target: CommentTarget, val threadId: String, val commentId: String) : CommentNavigationRequest {
        constructor(videoId: String, threadId: String, commentId: String) : this(CommentTarget.Video(videoId), threadId, commentId)
    }
    data class OpenCommentMenu(override val target: CommentTarget, val threadId: String) : CommentNavigationRequest {
        constructor(videoId: String, threadId: String) : this(CommentTarget.Video(videoId), threadId)
    }
    data class OpenReplyMenu(override val target: CommentTarget, val threadId: String, val replyId: String) : CommentNavigationRequest {
        constructor(videoId: String, threadId: String, replyId: String) : this(CommentTarget.Video(videoId), threadId, replyId)
    }
    data class OpenAuthor(val channelId: String) : CommentNavigationRequest
    data class OpenLink(val link: CommentLink) : CommentNavigationRequest
}

sealed interface CommentAction {
    data object Retry : CommentAction
    data object LoadMore : CommentAction
    data class SelectSort(val sort: CommentSort) : CommentAction
    data object OpenSortMenu : CommentAction
    data object CloseMenu : CommentAction
    data class MenuAction(val action: CommentMenuAction) : CommentAction
    data class ToggleReplies(val commentId: String) : CommentAction
    data class LoadMoreReplies(val commentId: String) : CommentAction
    data object Compose : CommentAction
    data class DraftChanged(val text: String) : CommentAction
    data object SubmitDraft : CommentAction
    data object DismissComposer : CommentAction
    data class RequestDelete(val threadId: String, val commentId: String = threadId) : CommentAction
    data object ConfirmDelete : CommentAction
    data object CancelDelete : CommentAction
    data class LikeThread(val commentId: String) : CommentAction
    data class DislikeThread(val commentId: String) : CommentAction
    data class ReportThread(val commentId: String) : CommentAction
    data class OpenThreadMenu(val commentId: String) : CommentAction
    data class Reply(val threadId: String, val commentId: String = threadId) : CommentAction
    data class OpenAuthor(val channelId: String) : CommentAction
    data class OpenLink(val link: CommentLink) : CommentAction
    data class LikeReply(val commentId: String, val replyId: String) : CommentAction
    data class DislikeReply(val commentId: String, val replyId: String) : CommentAction
    data class ReportReply(val commentId: String, val replyId: String) : CommentAction
    data class OpenReplyMenu(val commentId: String, val replyId: String) : CommentAction
    data class Translate(val threadId: String, val commentId: String = threadId, val language: String) : CommentAction
}

object CommentsLayout {
    const val SHEET_RADIUS = 12f
    const val HANDLE_STRIP_HEIGHT = 12f
    const val HANDLE_WIDTH = 40f
    const val HANDLE_HEIGHT = 4f

    const val HEADER_TOP_GAP = 12f
    const val HEADER_HEIGHT = 65f
    const val HEADER_PADDING_START = 12f

    const val TITLE_SIZE_NARROW = 18f
    const val TITLE_LINE_NARROW = 26f
    const val TITLE_SIZE_WIDE = 20f
    const val TITLE_LINE_WIDE = 28f

    const val CLOSE_TARGET = 48f
    const val CLOSE_END_INSET = 8f

    const val DIVIDER_ALPHA = 0.2f

    const val SIMPLEBOX_HEIGHT = 88f
    const val AVATAR_LARGE = 48f
    const val AVATAR_GAP = 8f
    const val INPUT_HEIGHT = 56f
    const val INPUT_RADIUS = 12f
    const val INPUT_END_INSET = 12f
    const val INPUT_TEXT_INSET = 10f

    const val COMMENT_START_INSET = 12f
    const val THREAD_TOP_PAD = 16f
    const val AUTHOR_TOP_PAD = 4f
    const val AUTHOR_SIZE = 12f
    const val AUTHOR_LINE = 14f
    const val AGE_SIZE = 13f
    const val AGE_LINE = 15f
    const val AUTHOR_BODY_GAP = 5f
    const val BODY_SIZE = 14f
    const val BODY_LINE = 17.5f

    const val ACTION_ROW_HEIGHT = 40f
    const val ACTION_ICON = 16f
    const val ACTION_COUNT_SIZE = 11f
    const val KEBAB_TARGET = 40f
    const val KEBAB_ICON = 24f

    const val REPLY_TOGGLE_HEIGHT = 40f
    const val REPLY_TOGGLE_START = 62f
    const val REPLY_TOGGLE_TOP_GAP = 16f
    const val THREAD_BOTTOM_GAP = 16f
    const val REPLY_AVATAR = 26f
    const val REPLY_ROW_GAP = 8f

    /** Below this panel width the header uses the 18px title; the 500px rail uses 20px. */
    const val WIDE_TITLE_WIDTH = 480f

    const val MIN_PANEL_HEIGHT = 240f

    fun titleSize(panelWidth: Float, docked: Boolean = false): Float =
        if (docked || panelWidth >= WIDE_TITLE_WIDTH) TITLE_SIZE_WIDE else TITLE_SIZE_NARROW

    fun titleLine(panelWidth: Float, docked: Boolean = false): Float =
        if (docked || panelWidth >= WIDE_TITLE_WIDTH) TITLE_LINE_WIDE else TITLE_LINE_NARROW

    fun sheetTop(topBar: Float, playerHeight: Float, windowHeight: Float): Float =
        minOf(topBar + playerHeight, (windowHeight - MIN_PANEL_HEIGHT).coerceAtLeast(0f))
}
