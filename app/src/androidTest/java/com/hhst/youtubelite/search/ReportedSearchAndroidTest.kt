package com.hhst.youtubelite.search

import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.search.domain.SearchFilters
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestException
import com.liskovsoft.youtubeapi.videoinfo.V2.loadSearch
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class ReportedSearchAndroidTest {
    @Test fun reportedSearchReturnsVideosOnFirstAndRepeatedRead() = runBlocking(Dispatchers.IO) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("network") == "1" && arguments.getString("reportedSearch") == "1")
        val scenarios = JSONArray()
        val structure = JSONObject()
        var passed = 0
        var cursor: String? = null
        var continued = false
        try {
            val repository = GlobalContext.get().get<ContentRepositories>().search()
            for (scenario in listOf("reported_initial", "reported_repeat")) {
                val result = JSONObject().put("scenario", scenario)
                try {
                    val page = repository.search("rose", SearchFilters())
                    val ok = page.results.isNotEmpty()
                    result.put("ok", ok).put("videos", page.results.size)
                    cursor = page.nextCursor
                    if (ok) passed++ else result.put("code", "empty_video_results")
                } catch (error: Throwable) {
                    val failure = (error as? RequestException)?.failure
                    result.put("ok", false).put("errorType", error.javaClass.name)
                        .put("kind", failure?.kind?.name ?: "UNEXPECTED")
                        .put("code", failure?.code?.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,96}")) } ?: "unavailable")
                        .put("httpStatus", failure?.status ?: JSONObject.NULL)
                    val frames = JSONArray()
                    error.stackTrace.filter { frame ->
                        frame.className.startsWith("com.liskovsoft.") || frame.className.startsWith("com.hhst.")
                    }.take(32).forEach { frame ->
                        frames.put(JSONObject().put("class", frame.className)
                            .put("method", frame.methodName).put("line", frame.lineNumber))
                    }
                    result.put("frames", frames)
                }
                scenarios.put(result)
            }
            if (passed == 2 && cursor != null) {
                val next = JSONObject().put("scenario", "reported_continuation")
                try {
                    val page = repository.next("rose", SearchFilters(), cursor!!)
                    val count = page.results.size + page.channels.size + page.playlists.size + page.shorts.size
                    continued = count > 0
                    next.put("ok", continued).put("items", count).put("videos", page.results.size)
                } catch (error: Throwable) {
                    val failure = (error as? RequestException)?.failure
                    next.put("ok", false).put("errorType", error.javaClass.name)
                        .put("kind", failure?.kind?.name ?: "UNEXPECTED")
                        .put("code", failure?.code?.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,96}")) } ?: "unavailable")
                }
                scenarios.put(next)
            }
            if (passed != 2) {
                val inspected = runCatching {
                    GlobalContext.get().get<MediaClient>().read { context, http ->
                        loadSearch("rose", context, http = object : HttpClient {
                            override fun execute(request: HttpRequest) = http.execute(request).also { reply ->
                                if (URI(request.url).path.substringAfterLast('/') == "search") {
                                    val root = runCatching { JSONObject(reply.body) }.getOrNull()
                                    val primary = root?.optJSONObject("contents")
                                        ?.optJSONObject("twoColumnSearchResultsRenderer")?.optJSONObject("primaryContents")
                                    val slots = primary?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")
                                    structure.put("primaryRenderers", rendererCounts(primary))
                                        .put("primarySlots", rendererCounts(slots))
                                    val sections = JSONArray()
                                    if (slots != null) for (index in 0 until slots.length()) {
                                        val items = slots.optJSONObject(index)?.optJSONObject("itemSectionRenderer")
                                            ?.optJSONArray("contents") ?: continue
                                        sections.put(JSONObject().put("slot", index).put("renderers", rendererCounts(items)))
                                    }
                                    structure.put("itemSections", sections)
                                }
                            }
                        })
                    }
                }.isSuccess
                structure.put("readCompleted", inspected)
            }
            assertTrue("Reported search failed; see reported-search.json", passed == 2 && continued)
        } finally {
            DeviceEvidence.writeJson("reported-search.json", JSONObject().put("scenarios", scenarios)
                .put("failureStructure", structure).toString(2))
        }
    }

    /** Only direct schema keys at the requested branch; no values or recursive discovery. */
    private fun rendererCounts(value: Any?): JSONObject {
        val counts = linkedMapOf<String, Int>()
        fun count(slot: JSONObject?) {
            slot?.keys()?.forEach { key ->
                if (key.matches(Regex("[A-Za-z0-9]+(?:Renderer|ViewModel)"))) counts[key] = (counts[key] ?: 0) + 1
            }
        }
        when (value) {
            is JSONObject -> count(value)
            is JSONArray -> for (index in 0 until value.length()) count(value.optJSONObject(index))
        }
        return JSONObject(counts as Map<*, *>)
    }
}
