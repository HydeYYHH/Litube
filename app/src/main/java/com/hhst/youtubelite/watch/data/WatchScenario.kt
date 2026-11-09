package com.hhst.youtubelite.watch.data

import com.hhst.youtubelite.watch.domain.WatchContent

/** Debug intent names are stable so previews and instrumentation use the same fixtures. */
enum class WatchScenario(val argument: String) {
    Content("content"), Loading("loading"), Error("error"),
    Description("description");

    fun initialContent(): WatchContent = if (this == Error) WatchContent.Failed else WatchContent.Loading

    /** Only content scenarios load the local fixture; other states are pinned previews. */
    fun loadsContent(): Boolean = this == Content || this == Description

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.argument == value } ?: Content
    }
}
