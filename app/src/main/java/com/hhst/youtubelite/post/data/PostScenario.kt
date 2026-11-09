package com.hhst.youtubelite.post.data

enum class PostScenario(val argument: String) {
    Content("content"), Loading("loading"), Empty("empty"), Error("error");

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.argument == value } ?: Content
    }
}
