package com.hhst.youtubelite.search

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.ListView
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Exercises the packaged UI through platform APIs without keeping application internals. */
class SearchUiMinifiedAndroidTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val target get() = instrumentation.targetContext
    private val evidence = JSONArray()
    private var phase = "home"
    private var operation = "navigation"

    @Test fun chineseSearchCanSubmitAndChangeQueryInMinifiedApp() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("network") == "1" && arguments.getString("minifiedSearchUi") == "1")
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val monitor = instrumentation.addMonitor("com.hhst.youtubelite.search.SearchResultsActivity", null, false)
        var home: Activity? = null
        var results: Activity? = null
        try {
            home = instrumentation.startActivitySync(Intent()
                .setClassName(target.packageName, "com.hhst.youtubelite.home.HomeActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            clickDescription(string("a11y_search_youtube"))

            phase = "chinese_initial"
            submit("自然纪录片")
            results = monitor.waitForActivityWithTimeout(15_000)
                ?: fail("results_activity_missing")
            val first = awaitResults("自然纪录片", emptySet())
            record("results", first.size)

            phase = "chinese_revised"
            clickText("自然纪录片")
            submit("天文纪录片")
            val revised = awaitResults("天文纪录片", first)
            record("results", revised.size)

            phase = "reported_query"
            clickText("天文纪录片")
            submit("rose")
            val reported = awaitResults("rose", revised)
            record("results", reported.size)

            phase = "native_type_filter"
            operation = "filter_bar_open"
            clickDescription(string("a11y_search_filters"))
            val type = chooseNativeFilter("search-filter-type", "ui_videos")
            awaitFilteredResults("rose", "search-filter-type", type.chosen)
            record("results", visibleResultActions().size)

            phase = "native_date_filter"
            val date = chooseNativeFilter("search-filter-date", "ui_this_year")
            awaitFilteredResults("rose", "search-filter-date", date.chosen)
            assertNativeSelection("search-filter-type", type.chosen)
            assertNativeSelection("search-filter-date", date.chosen)
            record("two_filters_retained", visibleResultActions().size)

            phase = "native_filter_reset"
            scrollFilterStrip(forward = true) { find { it.text?.toString() == string("reset") } != null }
            clickText(string("reset"))
            awaitResults("rose", emptySet())
            scrollFilterStrip(forward = false) { filterLabels().containsAll(listOf(type.before, date.before)) }
            assertNativeSelection("search-filter-type", type.before, type.beforeNative)
            assertNativeSelection("search-filter-date", date.before, date.beforeNative)
            record("filters_reset", visibleResultActions().size)

            phase = "filter_back"
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await(15_000) { filterLabels().isEmpty() }
            awaitResults("rose", emptySet())
            record("results", visibleResultActions().size)

            phase = "return_home"
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await(15_000) { find { it.contentDescription?.toString() == string("a11y_search_youtube") } != null }
            record("home", 0)
        } catch (_: Throwable) {
            record("ui_step_failed", visibleResultActions().size, runCatching { selectorStructure() }.getOrNull())
            // Platform failures can include text from the accessibility tree; keep the report structural.
            throw AssertionError("Minified search UI failed at $phase; see minified-search-ui.json")
        } finally {
            val report = JSONObject().put("scenarios", evidence).toString(2)
            instrumentation.sendStatus(0, Bundle().apply { putString("searchUiEvidence", report) })
            File(target.filesDir, "device-evidence").apply { mkdirs() }
                .resolve("minified-search-ui.json")
                .writeText(report)
            instrumentation.runOnMainSync {
                results?.finish()
                home?.finish()
            }
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun submit(query: String) {
        val editable = awaitNode { it.isEditable && it.isVisibleToUser }
        if (!editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
            })) fail("text_input_rejected")
        val entered = awaitNode { it.isEditable && it.text?.toString() == query }
        if (Build.VERSION.SDK_INT >= 30) {
            if (!entered.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id))
                fail("ime_submit_rejected")
        } else instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
    }

    private fun awaitResults(query: String, previous: Set<Int>): Set<Int> {
        var actions = emptySet<Int>()
        await(90_000) {
            if (find { it.text?.toString() == string("ui_something_went_wrong") } != null) fail("ui_failed")
            if (find { it.text?.toString() == string("ui_no_results_found") } != null) fail("ui_empty")
            val hasQuery = find { !it.isEditable && it.text?.toString() == query } != null
            actions = visibleResultActions()
            hasQuery && find { it.isEditable } == null && actions.isNotEmpty() && actions != previous
        }
        return actions
    }

    private data class NativeSelection(val index: Int, val label: String?)
    private data class FilterSelection(val before: String, val beforeNative: NativeSelection, val chosen: String)
    private data class NativePicker(val list: ListView, val labels: List<String>, val selected: Int)

    /** Discover the actual server labels from the rendered selectors, without inspecting app state. */
    private fun filterLabels(): List<String> {
        val labels = mutableListOf<Pair<Int, String>>()
        visit { node ->
            if (node.isVisibleToUser && testTag(node) in filterTags) {
                val label = renderedText(node) ?: return@visit
                val bounds = Rect().also(node::getBoundsInScreen)
                labels += bounds.left to label
            }
        }
        return labels.sortedBy { it.first }.map { it.second }.distinct()
    }

    private fun chooseNativeFilter(tag: String, resource: String): FilterSelection {
        operation = "selector_lookup"
        val selector = awaitNode { testTag(it) == tag && it.isEnabled }
        val before = renderedText(selector) ?: fail("filter_label_missing")
        click(selector)
        operation = "native_picker_wait"
        val picker = awaitPicker()
        val beforeNative = NativeSelection(picker.selected, picker.labels.getOrNull(picker.selected))
        if (beforeNative.index != ListView.INVALID_POSITION && beforeNative.label == null)
            fail("native_baseline_selection_invalid")
        record("native_filter_baseline", visibleResultActions().size, JSONObject()
            .put("dimension", tag.removePrefix("search-filter-")).put("checkedIndex", beforeNative.index).put("optionCount", picker.labels.size)
            .put("hasCheckedOption", beforeNative.label != null).put("displayMatchesCheckedOption", before == beforeNative.label))
        // Native options use the activity's locale, which can differ from targetContext.
        operation = "native_option_match"
        val expected = string(picker.list.context, resource)
        val index = picker.labels.indexOf(expected)
        if (index < 0) fail("native_filter_option_missing")
        if (index == picker.selected) fail("filter_already_selected")
        operation = "native_option_click"
        var clicked = false
        instrumentation.runOnMainSync {
            val item = picker.list.getChildAt(index - picker.list.firstVisiblePosition)
            if (item != null) clicked = picker.list.performItemClick(item, index, picker.list.adapter.getItemId(index))
        }
        if (!clicked) fail("native_filter_click_rejected")
        instrumentation.waitForIdleSync()
        operation = "native_picker_close"
        await(5_000) { nativePicker() == null }
        return FilterSelection(before, beforeNative, picker.labels[index])
    }

    private fun awaitFilteredResults(query: String, tag: String, selected: String) {
        operation = "filtered_results"
        await(90_000) {
            if (find { it.text?.toString() == string("ui_something_went_wrong") } != null) fail("ui_failed")
            if (find { it.text?.toString() == string("ui_no_results_found") } != null) fail("ui_empty")
            find { testTag(it) == tag && it.isEnabled && renderedText(it) == selected } != null &&
                visibleResultActions().isNotEmpty() && find { it.text?.toString() == query } != null
        }
    }

    private fun assertNativeSelection(tag: String, selected: String, baseline: NativeSelection? = null) {
        operation = "retained_selector_lookup"
        val selector = awaitNode { testTag(it) == tag && it.isEnabled }
        if (renderedText(selector) != selected) fail("filter_label_not_retained")
        click(selector)
        operation = "retained_picker_wait"
        val picker = awaitPicker()
        val expectedLabel = if (baseline == null) selected else baseline.label
        val matches = if (baseline?.index == ListView.INVALID_POSITION) picker.selected == ListView.INVALID_POSITION
            else picker.selected in picker.labels.indices && picker.labels[picker.selected] == expectedLabel
        record(if (matches) "native_selection_retained" else "native_selection_mismatch", visibleResultActions().size,
            JSONObject().put("dimension", tag.removePrefix("search-filter-")).put("checkedIndex", picker.selected).put("optionCount", picker.labels.size)
                .put("expectsCheckedOption", expectedLabel != null).put("baselineIndex", baseline?.index ?: JSONObject.NULL))
        if (!matches)
            fail("native_selection_not_retained")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await(5_000) { nativePicker() == null }
    }

    private fun awaitPicker(): NativePicker {
        var picker: NativePicker? = null
        await(15_000) { nativePicker().also { picker = it } != null }
        return picker ?: fail("native_picker_missing")
    }

    private fun nativePicker(): NativePicker? {
        var picker: NativePicker? = null
        instrumentation.runOnMainSync {
            fun walk(view: View) {
                if (!view.isShown) return
                if (view is ListView && view.adapter != null) {
                    picker = NativePicker(view, List(view.adapter.count) { view.adapter.getItem(it).toString() }, view.checkedItemPosition)
                }
                if (view is ViewGroup) for (index in 0 until view.childCount) walk(view.getChildAt(index))
            }
            WindowInspector.getGlobalWindowViews().forEach(::walk)
        }
        return picker
    }

    /** Scroll the real horizontal filter strip so reset remains reachable on narrow screens. */
    private fun scrollFilterStrip(forward: Boolean, reached: () -> Boolean) {
        operation = if (forward) "filter_strip_forward" else "filter_strip_backward"
        repeat(8) {
            if (reached()) return
            val strip = find { testTag(it) == "search-filter-groups" }
            val actions = if (forward) listOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id,
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) else listOf(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            val scrolled = strip != null && actions.any { action ->
                strip.actionList.any { it.id == action } && strip.performAction(action)
            }
            if (!scrolled) swipeFilterStrip(forward, strip)
            record(if (scrolled) "filter_strip_accessibility_scroll" else "filter_strip_pointer_swipe", visibleResultActions().size)
            instrumentation.waitForIdleSync()
            SystemClock.sleep(150)
        }
        if (!reached()) fail("filter_strip_target_missing")
    }

    private fun swipeFilterStrip(forward: Boolean, strip: AccessibilityNodeInfo?) {
        val bounds = Rect()
        if (strip != null) strip.getBoundsInScreen(bounds)
        if (bounds.isEmpty) {
            // The horizontalScroll modifier may own a different virtual node from its testTag.
            visit { node ->
                if (node.isVisibleToUser && testTag(node) in filterTags)
                    bounds.union(Rect().also(node::getBoundsInScreen))
            }
        }
        val viewport = Rect().also { instrumentation.uiAutomation.rootInActiveWindow?.getBoundsInScreen(it) }
        if (bounds.isEmpty || !bounds.intersect(viewport)) fail("filter_strip_bounds_missing")
        val left = bounds.left + bounds.width() * 0.18f
        val right = bounds.left + bounds.width() * 0.82f
        val start = if (forward) right else left
        val end = if (forward) left else right
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, bounds.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            val accepted = try { instrumentation.uiAutomation.injectInputEvent(event, true) } finally { event.recycle() }
            if (!accepted) fail("filter_strip_swipe_rejected")
        }
        send(MotionEvent.ACTION_DOWN, start)
        try {
            for (step in 1..12) {
                SystemClock.sleep(25)
                send(MotionEvent.ACTION_MOVE, start + (end - start) * step / 12f)
            }
        } finally {
            send(MotionEvent.ACTION_UP, end)
        }
    }

    /** Counts real rendered result-menu actions; skeletons, suggestions and the toolbar lack them. */
    private fun visibleResultActions(): Set<Int> {
        val sentinel = "__search_result__"
        val formatted = string("a11y_more_actions_for", sentinel)
        val prefix = formatted.substringBefore(sentinel)
        val suffix = formatted.substringAfter(sentinel)
        val descriptions = mutableSetOf<Int>()
        visit { node ->
            val value = node.contentDescription?.toString()
            if (node.isVisibleToUser && value != null && value.startsWith(prefix) && value.endsWith(suffix) &&
                value.length > prefix.length + suffix.length) descriptions += value.hashCode()
        }
        return descriptions
    }

    private fun clickDescription(description: String) = click(awaitNode { it.contentDescription?.toString() == description })
    private fun clickText(text: String) = click(awaitNode { !it.isEditable && it.text?.toString() == text })

    private fun click(node: AccessibilityNodeInfo) {
        var candidate: AccessibilityNodeInfo? = node
        while (candidate != null) {
            if (candidate.isClickable && candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            candidate = candidate.parent
        }
        fail("click_rejected")
    }

    private fun awaitNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        var node: AccessibilityNodeInfo? = null
        await(15_000) { find(predicate).also { node = it } != null }
        return node ?: fail("node_missing")
    }

    private fun find(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        var found: AccessibilityNodeInfo? = null
        visit { if (found == null && it.isVisibleToUser && predicate(it)) found = it }
        return found
    }

    private fun testTag(node: AccessibilityNodeInfo): String? {
        val key = "androidx.compose.ui.semantics.testTag"
        if (node.extras.getCharSequence(key) == null && key in node.availableExtraData)
            node.refreshWithExtraData(key, Bundle())
        return node.extras.getCharSequence(key)?.toString()
    }

    /** SelectField renders one AppText; accessibility may merge it or expose it below the tagged row. */
    private fun renderedText(node: AccessibilityNodeInfo): String? {
        if (!node.isVisibleToUser) return null
        node.text?.toString()?.takeIf(String::isNotBlank)?.let { return it }
        val texts = mutableSetOf<String>()
        fun collect(child: AccessibilityNodeInfo) {
            if (!child.isVisibleToUser) return
            val text = child.text?.toString()?.takeIf(String::isNotBlank)
            if (text != null) texts += text
            else for (index in 0 until child.childCount) child.getChild(index)?.let(::collect)
        }
        for (index in 0 until node.childCount) node.getChild(index)?.let(::collect)
        return texts.singleOrNull()
    }

    private fun selectorStructure(): JSONObject {
        var buttons = 0
        var textAndDescription = 0
        var tagged = 0
        var selectors = 0
        visit { node ->
            if (!node.isVisibleToUser) return@visit
            if (node.isClickable && node.className?.toString() == "android.widget.Button") {
                buttons++
                if (!node.text.isNullOrBlank() && node.text == node.contentDescription) textAndDescription++
            }
            val tag = testTag(node)
            if (tag != null) tagged++
            if (tag in filterTags) selectors++
        }
        return JSONObject().put("visibleButtons", buttons).put("equalTextAndDescription", textAndDescription)
            .put("taggedNodes", tagged).put("filterSelectors", selectors)
    }

    private fun visit(action: (AccessibilityNodeInfo) -> Unit) {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return
        if (root.packageName?.toString() != target.packageName) return
        fun walk(node: AccessibilityNodeInfo) {
            action(node)
            for (index in 0 until node.childCount) node.getChild(index)?.let(::walk)
        }
        walk(root)
    }

    private fun await(timeout: Long, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeout
        do {
            if (condition()) return
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("timeout")
    }

    private fun string(name: String, vararg arguments: Any): String {
        return string(target, name, *arguments)
    }

    private fun string(context: Context, name: String, vararg arguments: Any): String {
        val id = context.resources.getIdentifier(name, "string", target.packageName)
        if (id == 0) fail("resource_missing")
        return context.getString(id, *arguments)
    }

    private fun record(code: String, count: Int, structure: JSONObject? = null) {
        val entry = JSONObject().put("scenario", phase).put("operation", operation).put("code", code).put("visibleResults", count)
        structure?.let { entry.put("structure", it) }
        evidence.put(entry)
    }

    private fun fail(code: String): Nothing {
        record(code, 0)
        throw AssertionError("Minified search UI: $code")
    }

    private companion object {
        val filterTags = setOf("search-filter-type", "search-filter-date", "search-filter-duration",
            "search-filter-features", "search-filter-order")
    }
}
