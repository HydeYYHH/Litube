package com.hhst.youtubelite.search

import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.search.domain.SearchRelevance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRelevanceTest {
    @Test
    fun detectsMultilingualRecommendationShelvesAsIrrelevant() {
        assertTrue(SearchRelevance.isIrrelevantShelfTitle("People also watched"))
        assertTrue(SearchRelevance.isIrrelevantShelfTitle("For you"))
        assertTrue(SearchRelevance.isIrrelevantShelfTitle("Channels new to you"))
        assertTrue(SearchRelevance.isIrrelevantShelfTitle("大家还观看了"))
        assertTrue(SearchRelevance.isIrrelevantShelfTitle("为您推荐"))
        assertTrue(SearchRelevance.isIrrelevantShelfTitle("あなたへのおすすめ"))
        assertFalse(SearchRelevance.isIrrelevantShelfTitle("Shorts"))
        assertFalse(SearchRelevance.isIrrelevantShelfTitle("Songs"))
        assertFalse(SearchRelevance.isIrrelevantShelfTitle(null))
    }

    @Test
    fun filtersUnrelatedMusicEntriesOnAllTabWhileRankingStrongMatchesFirst() {
        val unrelated1 = MusicEntry(MusicKind.SONG, "Cooking Symphony", videoId = "u1", subtitle = "Chef")
        val unrelated2 = MusicEntry(MusicKind.SONG, "Morning Jazz", videoId = "u2", subtitle = "Cafe")
        val weakMatch = MusicEntry(MusicKind.SONG, "Kotlin Basics Mix", videoId = "m1", subtitle = "Dev")
        val exactMatch = MusicEntry(MusicKind.SONG, "Kotlin Coroutines Guide", videoId = "m2", subtitle = "JetBrains")

        val filtered = SearchRelevance.filterRelevantMusicForAll(
            query = "kotlin coroutines",
            entries = listOf(unrelated1, weakMatch, unrelated2, exactMatch),
            hasVideoResults = true,
        )

        assertEquals(listOf("m2", "m1"), filtered.map { it.videoId })
    }

    @Test
    fun supportsCjkTokenizationInRelevanceScoring() {
        val scoreExact = SearchRelevance.relevanceScore("周杰伦 稻香", "周杰伦 - 稻香 (Official MV)")
        val scoreZero = SearchRelevance.relevanceScore("周杰伦 稻香", "Random Lo-Fi Beats")
        assertTrue(scoreExact > 0.8f)
        assertEquals(0f, scoreZero, 0.001f)
    }
}
