package com.hhst.youtubelite.notifications

import android.content.Intent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hhst.youtubelite.App
import com.hhst.youtubelite.account.restoreAcceptanceProbeSession
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MemoryAuthStore
import com.hhst.youtubelite.data.media.PreferencesAuthStore
import com.hhst.youtubelite.library.YouActivity
import com.liskovsoft.youtubeapi.videoinfo.V2.Notice
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestException
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.AssumptionViolatedException
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

class NotificationsNetworkAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun theYouBellOpensTheNativeInboxForTheCurrentWebAccount(): Unit = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("network") == "1" && arguments.getString("notificationsNetwork") == "1")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val evidence = JSONObject()
        var you: ActivityScenario<YouActivity>? = null
        var inbox: NotificationsActivity? = null
        var changedHostSession = false
        try {
            you = ActivityScenario.launch(Intent(instrumentation.targetContext, YouActivity::class.java))
            val startup = (instrumentation.targetContext.applicationContext as App).restoreSavedSession()
            if (arguments.getString("acceptanceSession") == "1" || arguments.getString("channelSessionInput") == "1")
                startup.join() else startup.await()
            if (arguments.getString("acceptanceSession") == "1") restoreAcceptanceProbeSession()
            else if (arguments.getString("channelSessionInput") == "1") {
                val input = File(instrumentation.targetContext.filesDir, "msc-channel-session-input.json")
                check(input.isFile) { "test_session_input_required" }
                val web = try {
                    check(input.length() in 1L..262_144L) { "invalid_test_session_input" }
                    runCatching {
                        val data = JSONObject(input.readText())
                        WebSession(data.getString("cookies"), data.optInt("accountIndex", 0))
                    }.getOrElse { throw IllegalStateException("invalid_test_session_input") }
                } finally {
                    check(input.delete()) { "test_session_input_cleanup_failed" }
                }
                MediaSession.initialize(MemoryAuthStore())
                changedHostSession = true
                // Capture the candidate independently: installing it advances the host generation and must not cancel its own response.
                val candidate = RequestContext(webSession = web)
                MediaClient(GlobalContext.get().get<OkHttpClient>()) { candidate }.read { _, http ->
                    MediaSession.completeSignIn(web, http)
                }
                evidence.put("importedSessionVerified", MediaSession.snapshot().signedIn)
            }
            val current = MediaSession.snapshot()
            evidence.put("signedIn", current.signedIn)
            assumeTrue("A verified WEB account is required", current.signedIn)
            val minimum = arguments.getString("notificationsMinimumCount")?.toIntOrNull()?.coerceIn(0, 50) ?: 0
            evidence.put("minimumCount", minimum)
            arguments.getString("notificationsAccountIndex")?.toIntOrNull()?.let { expected ->
                val matches = current.webSession?.accountIndex == expected
                evidence.put("accountIndexMatches", matches)
                assertTrue("The inbox must use the supplied WEB account index", matches)
            }
            val repository = MediaNotificationsRepository(GlobalContext.get().get<MediaClient>())
            evidence.put("unseen", repository.count(current.generation))
            val page = repository.page(current.generation)
            evidence.put("notices", page.notices.size).put("hasNext", page.nextKey != null)
                .put("readable", page.notices.count { it.readCommand != null })
                .put("dismissible", page.notices.count { !it.hideKey.isNullOrBlank() })
            assertTrue("The current account must have the expected server notifications", page.notices.size >= minimum)
            if (page.nextKey != null) evidence.put("nextNotices", repository.page(current.generation, page.nextKey).notices.size)
            if (arguments.getString("notificationRead") == "1") {
                val unread = page.notices.firstOrNull { it.read == false && it.readCommand != null && it.id != null }
                if (unread == null) evidence.put("readReceipt", "unavailable")
                else {
                    repository.markRead(unread, current.generation)
                    val reread = repository.page(current.generation).notices.firstOrNull { it.id == unread.id }
                    evidence.put("readReceipt", if (reread?.read == true) "confirmed_and_reread" else "reread_unconfirmed")
                    assertTrue("A confirmed read receipt must be visible on readback", reread?.read == true)
                }
            }
            compose.waitUntil(15_000) {
                runCatching { compose.onAllNodesWithTag("you-notifications").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
            }
            compose.onNodeWithTag("you-notifications").performClick()
            compose.waitUntil(90_000) {
                var ready = false
                instrumentation.runOnMainSync {
                    inbox = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<NotificationsActivity>().singleOrNull()
                    ready = inbox?.notificationsViewModel?.uiState?.value?.let { !it.loading && (it.loaded || it.failed) } == true
                }
                ready
            }
            compose.onNodeWithTag("notifications-screen").assertIsDisplayed()
            var loaded = false
            var visible = emptyList<Notice>()
            instrumentation.runOnMainSync {
                val state = inbox!!.notificationsViewModel.uiState.value
                loaded = state.loaded && !state.failed
                evidence.put("nativeInboxLoaded", loaded).put("nativeNotices", state.notices.size)
                assertTrue("The native inbox must retain the expected non-empty rows", state.notices.size >= minimum)
                assertTrue("The native inbox must retain the current account scope", state.generation == current.generation)
                visible = state.notices.take(maxOf(1, minimum))
            }
            assertTrue("The native inbox must load through the bell", loaded)
            visible.forEachIndexed { index, notice ->
                compose.onNodeWithTag("notifications-list").performScrollToIndex(index)
                compose.onNodeWithTag("notification-$index").assertIsDisplayed()
                val row = compose.onNodeWithTag("notification-open-$index")
                    .assertIsDisplayed().assertIsEnabled().assertHasClickAction()
                val expectedText = notice.message ?: notice.title ?: notice.author
                val textMatches = !expectedText.isNullOrBlank() &&
                    row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == expectedText }
                assertTrue("Each native row must render its server-provided text", textMatches)
                val detail = notice.destination?.intent(instrumentation.targetContext)
                val activity = detail?.let { instrumentation.targetContext.packageManager.resolveActivity(it, 0)?.activityInfo }
                assertTrue("Each displayed notification must resolve to an existing native detail",
                    detail != null && activity != null && activity.packageName == instrumentation.targetContext.packageName &&
                        activity.name == detail.component?.className && detail.data == null)
            }
            evidence.put("renderedRows", visible.size).put("resolvedNativeDetails", visible.size).put("detailsOpened", false)
        } catch (skipped: AssumptionViolatedException) {
            throw skipped
        } catch (error: Throwable) {
            val failure = (error as? RequestException)?.failure
            evidence.put("failureKind", failure?.kind?.name ?: error.javaClass.simpleName)
                .put("failureCode", failure?.code?.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,96}")) } ?: "unavailable")
            throw AssertionError("Notifications network acceptance failed; see notifications-network.json")
        } finally {
            DeviceEvidence.writeJson("notifications-network.json", evidence.toString(2))
            instrumentation.runOnMainSync { inbox?.finish() }
            you?.close()
            if (changedHostSession) MediaSession.initialize(PreferencesAuthStore(instrumentation.targetContext))
        }
    }
}
