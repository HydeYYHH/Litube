package com.hhst.youtubelite.comments.presentation

import com.hhst.youtubelite.comments.domain.CommentSort
import com.hhst.youtubelite.data.media.MediaException
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.diagnostics.DiagnosticLevel

internal enum class CommentsReadStage { INITIAL, CONTINUATION, INITIAL_REPLIES, CONTINUATION_REPLIES, AUTHORIZATION_REFRESH }

/** Never attach response bodies, headers, continuations or exception messages to read diagnostics. */
internal fun commentsReadFailureFields(stage: CommentsReadStage, sort: CommentSort, error: Exception): Map<String, Any?> {
    val failure = (error as? MediaException)?.failure
    val knownCodes = setOf(
        "unknown_comment_opening", "unknown_comment_page", "unknown_watch_page", "missing_response", "invalid_json",
        "response_too_large", "session_changed", "foreign_discussion_opening", "comment_video_mismatch",
        "unsupported_comment_root_route", "unsupported_comment_sort_route", "unsupported_comment_continuation_route",
        "discussion_page_changed", "foreign_comment_cursor", "unissued_comment_cursor",
        "transport_dns", "transport_connect", "transport_tls", "transport_timeout", "transport_socket", "transport_io",
        "transport_unreachable", "transport_failed", "transport_protocol", "PERMISSION_DENIED", "UNAUTHENTICATED",
        "RESOURCE_EXHAUSTED", "FAILED_PRECONDITION", "traffic_verification_required",
    )
    val status = failure?.status?.takeIf { it in 100..599 }
    val code = failure?.code?.let { raw ->
        when {
            raw in knownCodes -> raw
            status != null && raw == "http_$status" -> raw
            else -> "other"
        }
    }
    return mapOf("stage" to stage.name, "sort" to sort.name, "failure_kind" to failure?.kind?.name,
        "failure_code" to code, "http_status" to status,
        "exception_type" to error.javaClass.simpleName.take(64).takeIf { it.matches(Regex("[A-Za-z0-9_$]+")) })
}

internal fun recordCommentsReadFailure(stage: CommentsReadStage, sort: CommentSort, error: Exception) {
    AppLog.event(AppLog.Category.NETWORK, "comments.read_failed", commentsReadFailureFields(stage, sort, error),
        level = DiagnosticLevel.WARN)
}
