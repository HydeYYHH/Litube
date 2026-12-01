package com.hhst.youtubelite.data.media

import java.util.Base64

/** Independent WEB protocol fixtures, never used to generate production requests. */
internal fun searchFixtureParams(date: String = "", type: String = "", duration: Int = 0,
    features: Set<Int> = emptySet(), order: Int = 0): String {
    val filters = ArrayList<Byte>()
    fun field(number: Int, value: Int) {
        var tag = number shl 3
        while (tag >= 128) { filters += ((tag and 127) or 128).toByte(); tag = tag ushr 7 }
        filters += tag.toByte(); filters += value.toByte()
    }
    when (date) { "Today" -> field(1, 2); "This week" -> field(1, 3); "This month" -> field(1, 4); "This year" -> field(1, 5) }
    when (type) { "Video" -> field(2, 1); "Channel" -> field(2, 2); "Playlist" -> field(2, 3); "Movie" -> field(2, 4); "Shorts" -> field(2, 9) }
    if (duration != 0) field(3, duration)
    features.sorted().forEach { field(it, 1) }
    val root = ArrayList<Byte>()
    if (order != 0) { root += 8.toByte(); root += order.toByte() }
    root += 18.toByte(); root += filters.size.toByte(); root += filters
    return Base64.getEncoder().encodeToString(root.toByteArray())
}

internal fun readableSearchFixture(params: String?): String? {
    if (params == null) return null
    for (date in listOf("", "Today", "This week", "This month", "This year"))
        for (type in listOf("", "Video", "Channel", "Playlist", "Movie", "Shorts"))
            if (searchFixtureParams(date, type) == params) return "$date|$type"
    error("Unexpected search fixture params")
}
