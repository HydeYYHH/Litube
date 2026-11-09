package com.hhst.youtubelite.comments.data

/** Debug-only entry points for pinned panel states. */
enum class CommentsScenario(val argument: String) {
    Content("content"),
    Empty("empty"),
    Disabled("disabled"),
    Error("error"),
    LoadMoreError("more-error");

    fun loadsComments(): Boolean = this != CommentsScenario.Disabled

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.argument == value } ?: Content
    }
}
