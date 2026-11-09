package com.hhst.youtubelite.playlist.data

enum class PlaylistScenario(val argument: String) {
    Content("content"), Empty("empty"), Loading("loading"), Error("error"), Unavailable("unavailable"),
    /** First page plus one server continuation for append/enumeration tests. */
    Paged("paged");

    companion object { fun parse(value: String?) = entries.firstOrNull { it.argument == value } ?: Content }
}
