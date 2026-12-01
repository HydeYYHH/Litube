package com.hhst.youtubelite.downloader.android

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.hhst.youtubelite.downloader.core.BatchSelection
import com.hhst.youtubelite.downloader.core.BatchSnapshot
import com.hhst.youtubelite.downloader.core.BatchSource
import com.hhst.youtubelite.downloader.core.DownloadConfig
import com.hhst.youtubelite.downloader.core.DownloadCoordinator
import com.hhst.youtubelite.downloader.core.DownloadRequest
import com.hhst.youtubelite.downloader.core.DownloadTarget
import com.hhst.youtubelite.downloader.core.RemoveMode
import com.hhst.youtubelite.downloader.ui.DownloadActivity
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/** DownloadActivity intent routing; batch names and task titles differ so detail header and row are distinct. */
@RunWith(AndroidJUnit4::class)
class DownloadActivityRoutingAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val createdBatches = mutableListOf<String>()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun batch(batchName: String, taskTitle: String): String = runBlocking {
        GlobalContext.get().get<DownloadCoordinator>()
            .enqueueBatch(
                BatchSnapshot(source = BatchSource.VIDEO, name = batchName,
                    items = listOf(DownloadRequest(videoId = UUID.randomUUID().toString().replace("-", "").take(11), title = taskTitle,
                        author = "Test", config = DownloadConfig()))),
                BatchSelection(indexes = setOf(0)),
                "routing-${UUID.randomUUID()}",
            ).batchId.also { id ->
                createdBatches += id
                GlobalContext.get().get<DownloadCoordinator>().pause(DownloadTarget.Batch(id))
            }
    }

    @After fun removeCreatedBatches() = runBlocking {
        val coordinator = GlobalContext.get().get<DownloadCoordinator>()
        createdBatches.forEach { coordinator.remove(DownloadTarget.Batch(it), RemoveMode.RECORD_ONLY) }
    }

    private fun visibleTexts(): Set<String> {
        val texts = HashSet<String>()
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null) return
            node.text?.toString()?.takeIf(String::isNotBlank)?.let { texts += it }
            for (index in 0 until node.childCount) visit(node.getChild(index))
        }
        visit(InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow)
        return texts
    }

    private fun awaitText(text: String, timeoutMs: Long = 15_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            if (visibleTexts().contains(text)) return
            Thread.sleep(200)
        }
        assertTrue("Text never became visible: $text; saw ${visibleTexts()}", false)
    }

    private fun awaitGone(text: String, timeoutMs: Long = 15_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            if (!visibleTexts().contains(text)) return
            Thread.sleep(200)
        }
        assertTrue("Text stayed visible: $text", false)
    }

    private fun deliver(activity: DownloadActivity, batchId: String) {
        // Windowing-dependent startActivity routing varies on this host; deliver directly.
        activity.onNewIntent(DownloadActivity.intent(activity, batchId = batchId))
    }

    @Test fun requestBeforeTheCollectorAttachesKeepsTheLatestBatch() {
        val older = batch("Routing older batch", "Routing older task")
        val newer = batch("Routing newer batch", "Routing newer task")
        ActivityScenario.launch<DownloadActivity>(DownloadActivity.intent(context)).use { scenario ->
            var instance: DownloadActivity? = null
            scenario.onActivity { instance = it }
            // Both sends may land before/after the collector attaches; the conflated channel retains the latest either way.
            scenario.onActivity { deliver(it, older) }
            scenario.onActivity { deliver(it, newer) }
            awaitText("Routing newer batch")
            awaitText("Routing newer task")
            awaitGone("Routing older batch")
            scenario.onActivity { current -> assertTrue(current === instance) }
        }
    }

    @Test fun runtimeIntentOpensTheBatchAndKeepsListState() {
        val taskTitle = "Routing runtime task ${UUID.randomUUID().toString().take(8)}"
        val first = batch("Routing runtime batch", taskTitle)
        ActivityScenario.launch<DownloadActivity>(DownloadActivity.intent(context)).use { scenario ->
            var instance: DownloadActivity? = null
            scenario.onActivity { instance = it }
            awaitText("Downloads")
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty()
            }
            // Establish an actual list anchor before leaving it; existing tasks/sort must not decide fixture visibility.
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(taskTitle))
            compose.onNodeWithText(taskTitle).assertIsDisplayed()
            scenario.onActivity {
                assertFalse("The root list must leave the activity exit to Android", it.onBackPressedDispatcher.hasEnabledCallbacks())
            }

            scenario.onActivity { deliver(it, first) }
            awaitText("Routing runtime batch")
            awaitGone("Downloads")
            scenario.onActivity { current ->
                assertTrue("onNewIntent must not recreate", current === instance)
                assertTrue("Batch details must retain their local Back action", current.onBackPressedDispatcher.hasEnabledCallbacks())
            }

            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            // Restoring a populated list can leave its collapsing app bar hidden; filter and task identify the list independently.
            awaitText("All")
            awaitText(taskTitle)
            awaitGone("Routing runtime batch")
            scenario.onActivity { current ->
                assertTrue(current === instance)
                assertFalse("Returning to the list must release system Back", current.onBackPressedDispatcher.hasEnabledCallbacks())
            }
        }
    }
}
