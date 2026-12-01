package com.hhst.youtubelite.home.presentation

/** Stable display-cache owner. Session generations separately fence asynchronous publication. */
data class HomeSnapshotIdentity(val owner: String, val language: String = "en", val region: String = "US") {
    internal fun query(filter: String): String = listOf(language, region, filter)
        .joinToString(separator = "") { "${it.length}:$it" }

    internal companion object {
        // A different kind discards the old video-only captures without misreading their shape.
        const val KIND = "home-feed-v2"
    }
}
