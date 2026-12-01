package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.search.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MediaSearchNativeFiltersTest {
    private data class Selection(val type: String = "", val date: String = "", val duration: Int = 0,
        val features: Set<Int> = emptySet(), val order: Int = 0) {
        fun params() = searchFixtureParams(date, type, duration, features, order)
    }
    private class Fixture {
        val issued = mutableMapOf<String, Selection>()
        val requests = mutableListOf<JsonObject>()
        var fail = false
        var now = 1_000L
        private fun option(label: String, value: Selection, selected: Boolean): String {
            issued[value.params()] = value
            return """{"searchFilterRenderer":{"label":{"simpleText":"$label"},"status":"${if (selected) "FILTER_STATUS_SELECTED" else "FILTER_STATUS_OFF"}"
                ${if (selected) "" else ""","navigationEndpoint":{"searchEndpoint":{"query":"rose","params":"${value.params()}"}}"""}}}"""
        }
        private fun group(title: String, options: List<String>) =
            """{"searchFilterGroupRenderer":{"title":{"simpleText":"$title"},"contents":[${options.joinToString()}]}}"""
        private fun document(selection: Selection, query: String): String {
            val groups = listOf(
                group("Type", listOf(option("All", selection.copy(type = ""), selection.type == ""),
                    option("Videos", selection.copy(type = "Video"), selection.type == "Video"),
                    option("Shorts", selection.copy(type = "Shorts"), selection.type == "Shorts"))),
                group("Upload date", listOf(option("Any", selection.copy(date = ""), selection.date == ""),
                    option("This year", selection.copy(date = "This year"), selection.date == "This year"))),
                group("Duration", listOf(option("Any", selection.copy(duration = 0), selection.duration == 0),
                    option("Under 3 minutes", selection.copy(duration = 4), selection.duration == 4))),
                group("Features", listOf(option("HD", selection.copy(features = selection.features xor setOf(4)), 4 in selection.features),
                    option("Subtitles", selection.copy(features = selection.features xor setOf(5)), 5 in selection.features))),
                group("Sort by", listOf(option("Relevance", selection.copy(order = 0), selection.order == 0),
                    option("Popular", selection.copy(order = 3), selection.order == 3)))
            )
            return catalogSearchFixture("""{"contents":[{"videoRenderer":{"videoId":"aaaaaaaaaaa","title":{"simpleText":"Result"},"lengthText":{"simpleText":"3:00"}}},
                {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"owned-next"}}}},
                ${groups.joinToString()}]}""".replace("\"query\":\"rose\"", "\"query\":\"$query\""))
        }
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
            requests += body
            val selection = body["params"]?.jsonPrimitive?.contentOrNull?.let { requireNotNull(issued[it]) } ?: Selection()
            val continuation = body["continuation"] != null
            val response = if (continuation) """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
                {"videoRenderer":{"videoId":"bbbbbbbbbbb","title":{"simpleText":"Next"},"lengthText":{"simpleText":"3:00"}}}]}}]}"""
                else document(selection, body["query"]!!.jsonPrimitive.content)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if (fail) 503 else 200).message("fixture")
                .body((if (fail) "{}" else response).toResponseBody("application/json".toMediaType())).build()
        }.build())
        val repository = MediaSearchRepository(client, now = { now }, session = CatalogTestSession())
    }

    @Test fun everyIssuedDimensionCombinesWithEarlierSelectionsAndRefreshUsesOneRequest() = runBlocking {
        val f = Fixture()
        var page = f.repository.search("rose")
        assertEquals(SearchDimension.entries.toSet(), page.filterGroups.mapNotNull { it.dimension }.toSet())
        suspend fun choose(dimension: SearchDimension, predicate: (SearchSelection) -> Boolean) {
            val option = page.filterGroups.single { it.dimension == dimension }.options.single { it.available && it.selection?.let(predicate) == true }
            val before = f.requests.size
            page = f.repository.selectFilter("rose", requireNotNull(option.id))
            assertEquals(before + 1, f.requests.size)
        }
        choose(SearchDimension.TYPE) { it.type == SearchItemKind.VIDEO }
        choose(SearchDimension.UPLOAD_DATE) { it.uploaded == SearchUploadDate.ThisYear }
        choose(SearchDimension.DURATION) { it.duration == SearchDuration.UNDER_THREE_MINUTES }
        choose(SearchDimension.FEATURES) { SearchFeature.HD in it.features }
        choose(SearchDimension.FEATURES) { SearchFeature.SUBTITLES in it.features }
        choose(SearchDimension.ORDER) { it.order == SearchOrder.POPULARITY }
        val filters = requireNotNull(page.appliedFilters)
        assertEquals(SearchSelection(SearchItemKind.VIDEO, SearchUploadDate.ThisYear, SearchDuration.UNDER_THREE_MINUTES,
            setOf(SearchFeature.HD, SearchFeature.SUBTITLES), SearchOrder.POPULARITY), filters.selection)
        val oldCursor = requireNotNull(page.nextCursor)
        val oldOption = page.filterGroups.first().options.first { it.available }.id!!
        f.repository.next("rose", filters, oldCursor)
        assertEquals("owned-next", f.requests.last()["continuation"]?.jsonPrimitive?.content)
        val before = f.requests.size
        val refreshed = f.repository.search("rose", filters)
        assertEquals(before + 1, f.requests.size)
        assertEquals(filters, refreshed.appliedFilters)
        assertTrue(runCatching { f.repository.selectFilter("rose", oldOption) }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { f.repository.next("rose", filters, oldCursor) }.exceptionOrNull() is CancellationException)
        assertEquals(before + 1, f.requests.size)
        assertEquals("bbbbbbbbbbb", f.repository.next("rose", filters, refreshed.nextCursor!!).results.single().id)
    }

    @Test fun failedRefreshKeepsIssuedChoicesButQueryAndRepositoryOwnersCannotUseThem() = runBlocking {
        val f = Fixture()
        val first = f.repository.search("rose")
        val option = first.filterGroups.single { it.dimension == SearchDimension.TYPE }.options.single { it.kind == SearchItemKind.VIDEO }
        f.fail = true
        assertTrue(runCatching { f.repository.search("rose") }.exceptionOrNull() is MediaException)
        f.fail = false
        val before = f.requests.size
        assertTrue(runCatching { f.repository.selectFilter("other", option.id!!) }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { Fixture().repository.selectFilter("rose", option.id!!) }.exceptionOrNull() is CancellationException)
        assertEquals(before, f.requests.size)
        assertEquals(SearchItemKind.VIDEO, f.repository.selectFilter("rose", option.id!!).appliedFilters?.selection?.type)
        assertEquals(before + 1, f.requests.size)
    }

    @Test fun refreshAfterExpiryReacquiresEveryRequiredCapabilityInsteadOfReusingAnOldPanel() = runBlocking {
        val f = Fixture()
        val first = f.repository.search("rose")
        val video = first.filterGroups.single { it.dimension == SearchDimension.TYPE }.options.single { it.kind == SearchItemKind.VIDEO }
        val selected = f.repository.selectFilter("rose", video.id!!)
        f.now += 60_001
        val before = f.requests.size
        val fresh = f.repository.search("rose", selected.appliedFilters!!)
        assertEquals(before + 2, f.requests.size)
        assertNull(f.requests[before]["params"]?.jsonPrimitive?.contentOrNull)
        assertEquals(SearchItemKind.VIDEO, fresh.appliedFilters?.selection?.type)
    }

    @Test fun typedSelectionControlsTheAppliedLayoutAndEquivalentCursorOwnership() = runBlocking {
        val f = Fixture()
        val semantic = SearchSelection(SearchItemKind.VIDEO, SearchUploadDate.ThisYear)
        val conflicting = SearchFilters(type = SearchResultType.Playlists, uploaded = SearchUploadDate.Today, selection = semantic)
        val page = f.repository.search("rose", conflicting)
        val canonical = requireNotNull(page.appliedFilters)
        assertEquals(SearchResultType.All, canonical.type)
        assertEquals(SearchUploadDate.ThisYear, canonical.uploaded)
        assertEquals(semantic, canonical.selection)
        assertEquals("aaaaaaaaaaa", page.results.single().id)
        val cursor = requireNotNull(page.nextCursor)
        val before = f.requests.size
        assertEquals("bbbbbbbbbbb", f.repository.next("rose", conflicting, cursor).results.single().id)
        assertEquals("bbbbbbbbbbb", f.repository.next("rose", canonical, cursor).results.single().id)
        assertEquals(before + 2, f.requests.size)
        f.repository.search("rose", conflicting)
        assertEquals(before + 3, f.requests.size)
    }

    private companion object {
        infix fun Set<Int>.xor(other: Set<Int>): Set<Int> = (this - other) + (other - this)
    }
}
