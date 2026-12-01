package com.hhst.youtubelite.account

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.YoutubeThumbnail
import com.hhst.youtubelite.data.media.*
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.watch.chat.LiveChatContent
import com.hhst.youtubelite.watch.chat.LiveChatViewModel
import com.hhst.youtubelite.watch.chat.MediaLiveChatGateway
import com.hhst.youtubelite.watch.chat.liveChatTarget
import com.hhst.youtubelite.watch.WatchActivity
import com.hhst.youtubelite.watch.domain.WatchContent
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Shape/permission reads only. The transport cannot send a chat message. */
class ChatPostingReadinessAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun inspectWatchActivityChatReadiness(): Unit = runBlocking(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("chatWatchProbe") == "1")
        restoreAcceptanceProbeSession()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val report = JSONObject().put("stage", "opening").put("messageSubmitted", false)
            .put("cleanupComplete", false)
        val output = File(instrumentation.targetContext.filesDir, "chat-posting-watch-readiness.json")
        var host: ActivityScenario<WatchActivity>? = null
        var activity: WatchActivity? = null
        var failure: AssertionError? = null
        fun hasNode(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()
        try {
            host = ActivityScenario.launch(WatchActivity.intent(instrumentation.targetContext,
                requireNotNull(args.getString("videoId"))))
            host.onActivity { activity = it }
            compose.waitUntil(60_000) {
                activity?.watchViewModel?.uiState?.value?.content.let {
                    it is WatchContent.Ready || it is WatchContent.Failed
                }
            }
            val watch = requireNotNull(activity).watchViewModel.uiState.value
            val video = (watch.content as? WatchContent.Ready)?.page?.video
            val player = GlobalContext.get().get<PlayerViewModel>()
            report.put("stage", "watch_loaded").put("watchReady", video != null)
                .put("productionPage", watch.live).put("signedIn", MediaSession.signedIn())
                .put("live", video?.live == true).put("hasChatKey", !video?.chatKey.isNullOrBlank())
                .put("canonicalBroadcaster", video?.channelId?.matches(Regex("UC[A-Za-z0-9_-]{22}")) == true)
                .put("playerLive", player.uiState.value.isLive)
                .put("playerFullscreen", player.uiState.value.fullscreen)
            assertTrue("The production watch page must load", video != null)
            assertTrue("The production watch page must identify a chat", !video?.chatKey.isNullOrBlank())
            compose.waitUntil(20_000) { video?.live == true || player.uiState.value.isLive }
            compose.onNodeWithTag("watch-comments-card").performScrollTo().performClick()
            report.put("stage", "chat_open_requested")
            compose.waitUntil(35_000) {
                val state = activity?.chatViewModel?.uiState?.value
                state?.let { it.content is LiveChatContent.Ready && !it.connecting || it.content is LiveChatContent.Failed } == true
            }
            val state = requireNotNull(activity).chatViewModel.uiState.value
            report.put("stage", "chat_state_loaded")
                .put("commentsOpen", requireNotNull(activity).watchViewModel.uiState.value.commentsOpen)
                .put("uiReady", state.content is LiveChatContent.Ready)
                .put("uiFailed", state.content is LiveChatContent.Failed)
                .put("uiSignedIn", state.signedIn).put("canSend", state.canSend)
                .put("connecting", state.connecting)
                .put("uiReplay", state.replay).put("uiEnded", state.ended)
                .put("postingRestricted", !state.postingRestriction.isNullOrBlank())
                .put("restrictionKind", restrictionKind(state.postingRestriction))
            compose.waitUntil(10_000) {
                hasNode("live-chat-input") || hasNode("live-chat-readonly") ||
                    hasNode("live-chat-signin") || hasNode("live-chat-ended") || hasNode("live-chat-failed")
            }
            val composer = hasNode("live-chat-input")
            val readOnly = hasNode("live-chat-readonly")
            report.put("stage", "ui_observed").put("chatPanelVisible", hasNode("live-chat"))
                .put("composerVisible", composer).put("readOnlyVisible", readOnly)
                .put("signInVisible", hasNode("live-chat-signin"))
                .put("endedVisible", hasNode("live-chat-ended"))
                .put("availabilityReason", when {
                    !state.signedIn -> "signed_out"
                    state.ended -> "ended"
                    state.replay -> "replay"
                    state.content is LiveChatContent.Failed -> "read_failed"
                    !state.postingRestriction.isNullOrBlank() -> "server_restriction"
                    state.canSend -> "ready"
                    else -> "missing_broadcast_address"
                })
            if (readOnly) {
                val text = compose.onNodeWithTag("live-chat-readonly").fetchSemanticsNode()
                    .config[SemanticsProperties.Text].joinToString("") { it.text }
                val restriction = state.postingRestriction?.takeIf(String::isNotBlank)
                val expected = restriction ?: instrumentation.targetContext.getString(R.string.ui_posting_is_unavailable_for_this_chat)
                report.put("readOnlyHasMessage", text.isNotBlank())
                    .put("readOnlyMatchesExpected", text == expected)
                    .put("visibleRestrictionKind", restrictionKind(text))
                assertTrue("The read-only UI must show its expected explanation", text == expected)
                compose.onNodeWithTag("live-chat-readonly").assertIsDisplayed()
            }
            if (state.canSend && state.signedIn && !state.replay && !state.ended) {
                assertTrue("The production activity must expose its enabled composer", composer)
                compose.onNodeWithTag("live-chat-input").assertIsDisplayed()
            } else assertFalse("A read-only activity must not expose a composer", composer)
            assertTrue("The production activity must render the chat panel", hasNode("live-chat"))
            report.put("stage", "ui_verified")
        } catch (error: Throwable) {
            report.put("error", when (error) {
                is TimeoutCancellationException, is ComposeTimeoutException -> "timeout"
                is AssertionError -> "assertion_failed"
                else -> "probe_failure"
            })
            // Framework assertion trees may contain live messages; keep failures in the safe report.
            failure = AssertionError("production_chat_watch_probe_failed")
        } finally {
            var playerStopped = false
            var activityClosed = false
            var uiIdle = false
            try {
                instrumentation.runOnMainSync {
                    val player = GlobalContext.get().get<PlayerViewModel>()
                    player.onMiniClose()
                    playerStopped = !player.uiState.value.visible
                }
            } catch (_: Throwable) {
                report.put("playerCleanupFailed", true)
            } finally {
                // Stop playback before finishing: a live player would start an asynchronous mini handoff.
                try {
                    host?.close()
                    activityClosed = true
                } catch (_: Throwable) {
                    report.put("activityCleanupFailed", true)
                } finally {
                    try {
                        instrumentation.waitForIdleSync()
                        uiIdle = true
                    } catch (_: Throwable) {
                        report.put("idleCleanupFailed", true)
                    }
                }
            }
            val cleanupComplete = playerStopped && activityClosed && uiIdle
            report.put("playerStopped", playerStopped).put("activityClosed", activityClosed)
                .put("uiIdle", uiIdle).put("cleanupComplete", cleanupComplete)
            if (!cleanupComplete && failure == null) failure = AssertionError("production_chat_watch_cleanup_failed")
            if (failure == null) report.put("stage", "complete")
            output.writeText(report.toString(2))
        }
        failure?.let { throw it }
    }

    /** Diagnostic labels only; localized/unknown messages retain the conservative OTHER label. */
    private fun restrictionKind(reason: String?): String {
        if (reason.isNullOrBlank()) return "none"
        val text = reason.lowercase()
        return when {
            "sign in" in text || "signed in" in text || "log in" in text -> "sign_in"
            "subscriber" in text -> "subscribers_only"
            "member" in text -> "members_only"
            "channel" in text && ("create" in text || "need" in text) -> "channel_required"
            else -> "other"
        }
    }

    @Test fun productionChatHasAComposerAndDecodableAvatars(): Unit = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("chatPostingProbe") == "1")
        val http = GlobalContext.get().get<OkHttpClient>().newBuilder().addInterceptor { chain ->
            check(chain.request().url.encodedPath.substringAfterLast('/') in setOf("next", "player", "get_live_chat"))
            chain.proceed(chain.request())
        }.build()
        val client = MediaClient(http, MediaSession::freshContext)
        val video = MediaWatchRepository(client).watch(requireNotNull(InstrumentationRegistry.getArguments().getString("videoId"))).video
        val target = liveChatTarget(video, true, true, false, false, false)!!
        assertNotNull("A canonical broadcaster must produce message addressing", target.messageParams)
        val vm = withContext(Dispatchers.Main) {
            LiveChatViewModel(MediaLiveChatGateway(client, MediaSession::coreSession), signedIn = MediaSession.signedIn()).also {
                it.updateSession(MediaSession.signedIn(), MediaSession.snapshot().generation)
                it.open(target.key, target.messageParams)
            }
        }
        try {
            val state = withTimeout(25_000) {
                vm.uiState.first { it.content is LiveChatContent.Ready && it.canSend }
            }
            val messages = (state.content as LiveChatContent.Ready).messages
            val photo = messages.first { it.photo.startsWith("https://yt4.ggpht.com/") }.photo
            val bitmap = YoutubeThumbnail.await(photo, 128)
            assertNotNull("The production image loader must decode a real chat avatar", bitmap)
        } finally { withContext(Dispatchers.Main) { vm.close() } }
    }
}
