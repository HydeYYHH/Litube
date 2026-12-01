package com.hhst.youtubelite.content

import com.hhst.youtubelite.comments.domain.CommentAuthor
import com.hhst.youtubelite.comments.domain.CommentReply
import com.hhst.youtubelite.comments.domain.CommentThread
import com.hhst.youtubelite.comments.domain.CommentTranslation
import com.hhst.youtubelite.post.domain.PostAuthor
import com.hhst.youtubelite.post.domain.PostDetail
import com.hhst.youtubelite.post.domain.PostIdentity
import com.hhst.youtubelite.post.domain.PostPollData
import com.hhst.youtubelite.post.domain.PostPollOption
import com.hhst.youtubelite.post.domain.PostSummary
import com.hhst.youtubelite.shorts.data.ShortsRepository
import com.hhst.youtubelite.shorts.domain.ShortItem
import com.hhst.youtubelite.shorts.domain.ShortsPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KeywordFilteringTest {
    @After fun restoreRules() = KeywordFilters.update(KeywordFilterRules())

    @Test fun termsAreLiteralCaseInsensitiveAndAuthorsHideTheirWholeThread() {
        val words = normalizeKeywordLines("  ROSE  \n\nrose\n[a]\n中文\n")
        assertEquals(listOf("ROSE", "[a]", "中文"), words)
        KeywordFilters.update(KeywordFilterRules(true, words))
        assertTrue(KeywordFilters.blocks("A rose garden"))
        assertTrue(KeywordFilters.blocks("包含中文的内容"))
        assertTrue(KeywordFilters.blocks("literal [a] token"))
        assertFalse(KeywordFilters.blocks("a"))
        assertFalse(KeywordFilters.blocks(null, "ordinary content"))

        val parent = thread("parent", "Allowed writer", "ordinary content").copy(replies = listOf(
            reply("a", "ROSE channel", "ordinary reply"), reply("b", "Other writer", "another reply")))
        assertEquals(listOf("b"), KeywordContent.thread(parent)!!.replies.map { it.id })
        assertNull(KeywordContent.thread(parent.copy(author = author("Rose channel"))))
        assertNull(KeywordContent.thread(parent.copy(translation = CommentTranslation("fr", "rose", showing = true))))
    }

    @Test fun pollTotalsAndPercentagesFilterBothCommunityCardsAndDetails() {
        val identity = PostIdentity("channel", "post")
        val author = PostAuthor("channel", "Allowed writer", "")
        fun visible(poll: PostPollData): Pair<Boolean, Boolean> =
            KeywordContent.allows(PostSummary(identity, author, "", "Allowed body", likes = "", comments = "", poll = poll)) to
                KeywordContent.allows(PostDetail(identity, author, "", "Allowed body", likes = "", comments = "", poll = poll))
        val allowed = PostPollData(listOf(PostPollOption("Allowed option", percentage = "25%")), total = "10 votes", voted = true)

        KeywordFilters.update(KeywordFilterRules(true, listOf("hidden", "75%")))
        assertEquals(true to true, visible(allowed))
        assertEquals(false to false, visible(allowed.copy(total = "10 hidden votes")))
        assertEquals(false to false, visible(allowed.copy(options = listOf(PostPollOption("Allowed option", percentage = "75%")))))

        KeywordFilters.update(KeywordFilterRules(false, listOf("hidden", "75%")))
        assertEquals(true to true, visible(allowed.copy(total = "10 hidden votes",
            options = listOf(PostPollOption("Allowed option", percentage = "75%")))))
    }

    @Test fun aLongFilteredGapRetainsItsCursorAndManualContinuationReachesTheNextAllowedItem() = runTest {
        KeywordFilters.update(KeywordFilterRules(true, listOf("hidden")))
        val reads = mutableListOf<String>()
        val repository = FilteredShortsRepository(object : ShortsRepository {
            override suspend fun shorts() = page(1)
            override suspend fun shortsNext(cursor: String): ShortsPage { reads += cursor; return page(cursor.toInt()) }
            fun page(number: Int) = ShortsPage(listOf(short("$number", if (number < 5) "hidden $number" else "allowed")),
                if (number < 5) "${number + 1}" else null)
        })
        val first = repository.shorts()
        assertTrue(first.items.isEmpty())
        assertEquals("5", first.nextKey)
        assertEquals(listOf("2", "3", "4"), reads)
        val continued = repository.shortsNext(requireNotNull(first.nextKey))
        assertEquals(listOf("5"), continued.items.map { it.id })
        assertNull(continued.nextKey)
        assertEquals(listOf("2", "3", "4", "5"), reads)
    }

    @Test fun repeatedServerCursorsCannotCreateAnUnboundedSupplementLoop() = runTest {
        KeywordFilters.update(KeywordFilterRules(true, listOf("hidden")))
        var reads = 0
        val repository = FilteredShortsRepository(object : ShortsRepository {
            override suspend fun shorts() = ShortsPage(listOf(short("first", "hidden")), "same")
            override suspend fun shortsNext(cursor: String): ShortsPage {
                reads++
                return ShortsPage(listOf(short("next", "hidden")), "same")
            }
        })
        val result = repository.shorts()
        assertTrue(result.items.isEmpty())
        assertEquals(1, reads)
        assertEquals("same", result.nextKey)
    }

    @Test fun aRuleChangeWhileTheReadIsInFlightFiltersTheResponseUsingTheNewRules() = runTest {
        KeywordFilters.update(KeywordFilterRules(true, listOf("old")))
        val gate = CompletableDeferred<ShortsPage>()
        val repository = FilteredShortsRepository(object : ShortsRepository {
            override suspend fun shorts() = gate.await()
        })
        val request = async { repository.shorts() }
        runCurrent()
        KeywordFilters.update(KeywordFilterRules(true, listOf("new")))
        gate.complete(ShortsPage(listOf(short("blocked", "new title"), short("allowed", "old title"))))
        assertEquals(listOf("allowed"), request.await().items.map { it.id })
    }

    @Test fun disabledOrEmptyRulesDoNotReadExtraPagesOrChangeTheRows() = runTest {
        var extraReads = 0
        val page = ShortsPage(listOf(short("first", "hidden")), "next")
        val repository = FilteredShortsRepository(object : ShortsRepository {
            override suspend fun shorts() = page
            override suspend fun shortsNext(cursor: String): ShortsPage { extraReads++; error("unexpected supplement") }
        })
        KeywordFilters.update(KeywordFilterRules(false, listOf("hidden")))
        assertEquals(page, repository.shorts())
        KeywordFilters.update(KeywordFilterRules(true, emptyList()))
        assertEquals(page, repository.shorts())
        assertEquals(0, extraReads)
    }

    private fun short(id: String, title: String) = ShortItem(id, title, "Writer", "channel", "", "", "", "")
    private fun author(name: String) = CommentAuthor(name, "@writer", "")
    private fun thread(id: String, name: String, body: String) = CommentThread(id, author(name), "", body, "", 0)
    private fun reply(id: String, name: String, body: String) = CommentReply(id, author(name), "", body, "")
}
