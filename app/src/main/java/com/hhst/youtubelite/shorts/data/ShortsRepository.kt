package com.hhst.youtubelite.shorts.data

import com.hhst.youtubelite.shorts.domain.ShortDetail
import com.hhst.youtubelite.shorts.domain.ShortsPage

interface ShortsRepository {
    suspend fun shorts(): ShortsPage

    suspend fun shortsNext(cursor: String): ShortsPage = ShortsPage(emptyList())

    /** Full metadata for one item; feeds with complete rows (fixtures) return null. */
    suspend fun hydrate(itemId: String): ShortDetail? = null
}

enum class ShortsScenario(val argument: String) {
    Content("content"), Loading("loading"), Empty("empty"), Error("error");

    companion object { fun parse(value: String?) = entries.firstOrNull { it.argument == value } ?: Content }
}
