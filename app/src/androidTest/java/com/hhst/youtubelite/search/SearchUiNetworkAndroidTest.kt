package com.hhst.youtubelite.search

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.ListView
import android.widget.TextView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.search.domain.SearchContent
import com.hhst.youtubelite.search.domain.SearchUiState
import com.hhst.youtubelite.search.domain.SearchUploadDate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Real navigation, repositories and network; excluded unless both instrumentation flags opt in. */
class SearchUiNetworkAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val evidence = JSONArray()

    @Test fun chineseSearchFromHomeCanBeResubmittedAndFiltered() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("network") == "1" && arguments.getString("searchUiNetwork") == "1")
        val fixturesBefore = ContentSource.fixtures
        var home: ActivityScenario<HomeActivity>? = null
        var phase = "home"
        try {
            ContentSource.fixtures = false
            home = ActivityScenario.launch(Intent(instrumentation.targetContext, HomeActivity::class.java))
            awaitNode("home-screen")
            compose.onAllNodesWithContentDescription(instrumentation.targetContext.getString(R.string.a11y_search_youtube))
                .onFirst().performClick()
            awaitNode("search-input")

            phase = "chinese_initial"
            submit("自然纪录片")
            awaitPage(phase, "自然纪录片")

            phase = "chinese_revised"
            compose.onNodeWithTag("search-query").performClick()
            awaitNode("search-input")
            submit("天文纪录片")
            awaitPage(phase, "天文纪录片")

            phase = "date_filter_bar_open"
            compose.onAllNodesWithContentDescription(instrumentation.targetContext.getString(R.string.a11y_search_filters))
                .onFirst().performClick()
            awaitNode("search-filter-date")
            record(phase, "filter_bar_visible", readState())
            phase = "date_picker_open"
            compose.onNodeWithTag("search-filter-date").performClick()
            compose.waitForIdle()
            chooseYear()
            phase = "chinese_date_filter"
            awaitPage(phase, "天文纪录片", SearchUploadDate.ThisYear)

            phase = "filter_back"
            instrumentation.runOnMainSync {
                currentResults()?.onBackPressedDispatcher?.onBackPressed()
            }
            compose.waitUntil(5_000) { readState()?.filtersOpen == false }
            compose.onNodeWithTag("search-results-list").assertIsDisplayed()
            record(phase, "results", readState())
            phase = "return_home"
            instrumentation.runOnMainSync { currentResults()?.onBackPressedDispatcher?.onBackPressed() }
            awaitNode("home-screen")
            record(phase, "home", null)
        } catch (_: Throwable) {
            // Framework assertions can contain the entire semantic tree, including account UI.
            record(phase, "ui_step_failed", readState())
            throw AssertionError("Search UI network scenario failed: $phase; see search-ui-network.json")
        } finally {
            DeviceEvidence.writeJson("search-ui-network.json", JSONObject().put("scenarios", evidence).toString(2))
            instrumentation.runOnMainSync { currentResults()?.finish() }
            home?.close()
            ContentSource.fixtures = fixturesBefore
        }
    }

    private fun submit(query: String) {
        compose.onNodeWithTag("search-input").performTextReplacement(query)
        compose.onNodeWithTag("search-input").performImeAction()
        awaitNode("search-results")
    }

    private fun awaitNode(tag: String) = compose.waitUntil(15_000) {
        runCatching { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    }

    private fun awaitPage(label: String, query: String, uploaded: SearchUploadDate = SearchUploadDate.Anytime) {
        try {
            compose.waitUntil(90_000) {
                val state = readState()
                state?.query == query && state.filters.uploaded == uploaded &&
                    state.content != SearchContent.Loading &&
                    ((state.content as? SearchContent.Results)?.page?.query ?: query) == query
            }
        } catch (_: Throwable) {
            record(label, "timeout", readState())
            throw AssertionError("Search did not settle")
        }
        val state = readState()
        val code = when {
            state?.verification != null -> "ui_verification"
            state?.content == SearchContent.Failed -> "ui_failed"
            state?.content is SearchContent.Empty -> "ui_empty"
            state?.content is SearchContent.Results -> "results"
            else -> "ui_unavailable"
        }
        record(label, code, state)
        assertTrue("Search must return real video results", code == "results" &&
            (state?.content as? SearchContent.Results)?.page?.results?.isNotEmpty() == true)
        compose.onNodeWithTag("search-results-list").assertIsDisplayed()
    }

    /** Read the actual navigated activity; no test-only activity intent or repository is installed. */
    private fun currentResults(): SearchResultsActivity? = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).filterIsInstance<SearchResultsActivity>().singleOrNull()

    private fun readState(): SearchUiState? {
        var state: SearchUiState? = null
        instrumentation.runOnMainSync { state = currentResults()?.searchViewModel?.uiState?.value }
        return state
    }

    private fun chooseYear() {
        check(Build.VERSION.SDK_INT >= 29) { "Native window inspection requires API29" }
        val deadline = SystemClock.uptimeMillis() + 5_000
        var windowCount = 0
        var choiceCount = 0
        var matched = false
        do {
            var clicked = false
            instrumentation.runOnMainSync {
                val windows = WindowInspector.getGlobalWindowViews()
                windowCount = windows.size
                choiceCount = 0
                fun visit(view: View) {
                    if (clicked) return
                    if (view is TextView && view.isShown) {
                        var parent = view.parent
                        while (parent != null && parent !is ListView) parent = parent.parent
                        val choices = parent as? ListView
                        if (choices != null) {
                            choiceCount++
                            // The native dialog inherits the activity's locale, which may differ from instrumentation.targetContext; its ListView owns item clicks.
                            if (!clicked && view.text.toString() == view.context.getString(R.string.ui_this_year)) {
                                matched = true
                                val position = choices.getPositionForView(view)
                                if (position != ListView.INVALID_POSITION) clicked = choices.performItemClick(
                                    view, position, choices.adapter.getItemId(position))
                            }
                        }
                    }
                    if (!clicked && view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))
                }
                windows.forEach(::visit)
            }
            if (clicked) {
                record("date_picker_open", "native_option_clicked", readState(),
                    JSONObject().put("windows", windowCount).put("visibleChoices", choiceCount))
                return
            }
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        record("date_picker_open", if (matched) "native_option_click_rejected" else "native_option_missing", readState(),
            JSONObject().put("windows", windowCount).put("visibleChoices", choiceCount))
        throw AssertionError("Search date option is unavailable")
    }

    private fun record(label: String, code: String, state: SearchUiState?, diagnostic: JSONObject? = null) {
        val page = (state?.content as? SearchContent.Results)?.page
        val result = JSONObject().put("scenario", label).put("code", code)
            .put("videos", page?.results?.size ?: 0).put("channels", page?.channels?.size ?: 0)
            .put("playlists", page?.playlists?.size ?: 0).put("shorts", page?.shorts?.size ?: 0)
            .put("dateFilter", state?.filters?.uploaded?.name ?: "none")
        diagnostic?.let { result.put("diagnostic", it) }
        evidence.put(result)
    }
}
