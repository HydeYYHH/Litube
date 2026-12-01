package com.hhst.youtubelite.player.engine

import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.home.domain.HomeOverlay
import com.hhst.youtubelite.player.surface.PlayerUi
import com.hhst.youtubelite.watch.WatchActivity
import com.hhst.youtubelite.watch.domain.WatchAction
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NativePlaybackHostAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun resumingDuringPreparationKeepsThePendingExtraction() {
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reads = AtomicInteger()
        OfflineWatchFixture(onStreamRead = {
            reads.incrementAndGet()
            reading.countDown()
            check(release.await(10, TimeUnit.SECONDS))
        }).use { fixture ->
            try {
                fixture.launch {
                    assertTrue(reading.await(5, TimeUnit.SECONDS))
                    fixture.instrumentation.runOnMainSync {
                        assertFalse(fixture.engine.snapshot.value.prepared)
                        fixture.engine.pause()
                        fixture.engine.play()
                        assertTrue(fixture.engine.snapshot.value.userWantsPlay)
                        assertNull(fixture.engine.snapshot.value.error)
                    }
                    release.countDown()
                    compose.waitForIdle()
                }
                fixture.await { fixture.engine.snapshot.value.firstFrameRendered }
                assertEquals(1, reads.get())
                assertTrue(fixture.engine.snapshot.value.isPlaying)
            } finally { release.countDown() }
        }
    }

    @Test fun aNewPlaybackKeepsItsPlayIntentThroughoutPreparation() {
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val bufferingObserved = CountDownLatch(1)
        OfflineWatchFixture(onStreamRead = {
            reading.countDown()
            check(release.await(10, TimeUnit.SECONDS))
        }).use { fixture ->
            val snapshots = mutableListOf<PlaybackSnapshot>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val observer = scope.launch {
                fixture.engine.snapshot.collect { if (it.videoId == fixture.id) {
                    snapshots += it
                    if (!it.prepared && it.isBuffering) bufferingObserved.countDown()
                } }
            }
            try {
                fixture.launch {
                    assertTrue("Extraction must begin", reading.await(5, TimeUnit.SECONDS))
                    // StateFlow conflates rapid updates: keep preparation open until the observer has seen its buffering state.
                    assertTrue("Preparation must be observed", bufferingObserved.await(5, TimeUnit.SECONDS))
                    release.countDown()
                    compose.waitForIdle()
                }
                fixture.await { fixture.engine.snapshot.value.firstFrameRendered }
                fixture.instrumentation.runOnMainSync {
                    assertTrue(snapshots.any { !it.prepared && it.isBuffering })
                    assertTrue("Preparation lost the user's play intent", snapshots.all { it.userWantsPlay })
                }
            } finally { release.countDown(); observer.cancel(); scope.cancel() }
        }
    }

    @Test fun firstFrameReadinessBelongsToTheAttachedSurface() {
        OfflineWatchFixture().use { fixture ->
            fixture.launch { compose.waitForIdle() }
            fixture.await { fixture.engine.snapshot.value.firstFrameRendered }
            val surface = requireNotNull(fixture.surface())
            fixture.instrumentation.runOnMainSync {
                fixture.model.detachSurface(surface)
                assertFalse(fixture.engine.snapshot.value.firstFrameRendered)
                fixture.model.attachSurface(surface)
            }
            fixture.await { fixture.engine.snapshot.value.firstFrameRendered }
            assertEquals(fixture.id, fixture.engine.snapshot.value.videoId)
        }
    }

    @Test fun recreatedHolderNeedsANewFrameEvenWhenTheViewIsUnchanged() {
        OfflineWatchFixture().use { fixture ->
            fixture.launch { compose.waitForIdle() }
            fixture.await { fixture.engine.snapshot.value.firstFrameRendered }
            val surface = requireNotNull(fixture.surface())
            val parent = surface.parent as android.view.ViewGroup
            val index = parent.indexOfChild(surface)
            val layout = surface.layoutParams
            fixture.instrumentation.runOnMainSync { parent.removeView(surface) }
            fixture.await { !surface.holder.surface.isValid && !fixture.engine.snapshot.value.firstFrameRendered }
            assertTrue(fixture.engine.snapshot.value.isPlaying)
            fixture.instrumentation.runOnMainSync { parent.addView(surface, index, layout) }
            fixture.await { surface.holder.surface.isValid && fixture.model.hasRenderedFrame(surface) }
            assertSame(surface, fixture.surface())
            assertFalse(fixture.model.uiState.value.loading)
        }
    }

    @Test fun backToMiniThenRestoreAndPlayKeepsTheLivePictureVisible() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch<HomeActivity>(Intent(app, HomeActivity::class.java)
            .putExtra(HomeActivity.EXTRA_SCENARIO, "empty").putExtra("playback_test", true)).use { homeScenario ->
            lateinit var home: HomeActivity
            homeScenario.onActivity { home = it }
            OfflineWatchFixture(videoAsset = "player/freeze-motion/video.ts").use { fixture ->
                fixture.launch(source = home, startSeconds = 0) { compose.waitForIdle() }
                fixture.await { fixture.engine.snapshot.value.firstFrameRendered }
                repeat(3) {
                    val previousHost = fixture.activity
                    fixture.instrumentation.runOnMainSync { previousHost.onBackPressedDispatcher.onBackPressed() }
                    compose.waitForIdle()
                    fixture.await { previousHost.isDestroyed && fixture.model.uiState.value.mini }
                    // The mini's pause action and browse interaction use the production callbacks; no decoder state is injected.
                    fixture.instrumentation.runOnMainSync { fixture.model.onPlayPause() }
                    fixture.await { !fixture.engine.snapshot.value.userWantsPlay && !fixture.engine.snapshot.value.isPlaying }
                    compose.onNode(hasContentDescription("Search YouTube") and hasAnyAncestor(hasTestTag("home-topbar")),
                        useUnmergedTree = true).performClick()
                    compose.waitForIdle()
                    DeviceEvidence.shell("input keyevent KEYCODE_BACK")
                    compose.waitForIdle()
                    val monitor = fixture.instrumentation.addMonitor(
                        WatchActivity::class.java.name, null, false)
                    try {
                        fixture.instrumentation.runOnMainSync { fixture.model.onMiniRestore() }
                        fixture.activity = requireNotNull(monitor.waitForActivityWithTimeout(10_000)) as WatchActivity
                    } finally { fixture.instrumentation.removeMonitor(monitor) }
                    compose.waitForIdle()
                    fixture.await { !fixture.model.uiState.value.mini && fixture.model.uiState.value.visible && fixture.surface() != null }
                    assertFalse(fixture.engine.snapshot.value.userWantsPlay)
                    val position = fixture.engine.snapshot.value.positionMs
                    fixture.instrumentation.runOnMainSync { fixture.model.onPlayPause() }
                    fixture.await {
                        fixture.engine.snapshot.value.isPlaying && fixture.engine.snapshot.value.positionMs > position + 500 &&
                            fixture.surface()?.let(fixture.model::hasRenderedFrame) == true && fixture.model.uiState.value.firstFrameRendered
                    }
                    assertEquals(PlayerUi.PlayPauseAction.Pause,
                        PlayerUi.playPauseAction(fixture.model.uiState.value))
                    assertFalse(fixture.model.uiState.value.loading)
                    awaitHandoffFrameRemoved()
                    val before = surfaceImageHash(fixture)
                    val capturedAt = fixture.engine.snapshot.value.positionMs
                    fixture.await { fixture.engine.snapshot.value.positionMs > capturedAt + 650 }
                    assertNotEquals("The timeline advanced but the surface picture stayed frozen",
                        before, surfaceImageHash(fixture))
                }
            }
        }
    }

    /** Inspect the current output itself; decoder counters cannot prove a moving picture. */
    private fun surfaceImageHash(fixture: OfflineWatchFixture): Int {
        val bitmap = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
        val copied = CountDownLatch(1)
        var result = -1
        try {
            fixture.instrumentation.runOnMainSync {
                PixelCopy.request(requireNotNull(fixture.surface()), bitmap, {
                    result = it
                    copied.countDown()
                }, Handler(Looper.getMainLooper()))
            }
            assertTrue("Timed out reading the live surface", copied.await(3, TimeUnit.SECONDS))
            assertEquals(PixelCopy.SUCCESS, result)
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return pixels.contentHashCode()
        } finally { bitmap.recycle() }
    }

    @Test fun commentOverlayKeepsThePlayingSurfaceAndMiniRestoresTheSameVideo() {
        OfflineWatchFixture().use { fixture ->
            fixture.launch { compose.waitForIdle() }
            val initialPrepares = fixture.engine.mediaPrepareCount
            val surface = fixture.surface()
            assertNotNull(surface)
            compose.onNodeWithTag("watch-comments").performClick()
            compose.waitForIdle()
            fixture.await { fixture.activity.watchViewModel.uiState.value.commentsOpen }
            assertSame(surface, fixture.surface())
            assertTrue(fixture.engine.snapshot.value.isPlaying)
            fixture.instrumentation.runOnMainSync {
                fixture.activity.watchViewModel.onAction(WatchAction.CloseComments)
            }
            fixture.instrumentation.runOnMainSync {
                fixture.activity.startActivity(Intent(fixture.app, HomeActivity::class.java)
                    .putExtra(HomeActivity.EXTRA_SCENARIO, "empty").putExtra("playback_test", true))
            }
            var home: HomeActivity? = null
            try {
                fixture.await {
                    home = ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.RESUMED).filterIsInstance<HomeActivity>().firstOrNull()
                    home != null
                }
                fixture.await { fixture.model.uiState.value.mini }
                // Mini state is published before the new window mounts its surface.
                compose.waitForIdle()
                fixture.instrumentation.runOnMainSync {
                    val state = fixture.engine.snapshot.value
                    assertTrue("Mini handoff lost play intent: $state", state.userWantsPlay)
                    assertEquals("Mini handoff changed video: $state", fixture.id, state.videoId)
                    assertNull("Mini handoff failed: $state", state.error)
                    assertEquals("Mini handoff submitted another source: $state", initialPrepares, fixture.engine.mediaPrepareCount)
                }
                fixture.await("Mini handoff did not resume the same video") {
                    fixture.engine.snapshot.value.let { state ->
                        state.videoId == fixture.id && state.isPlaying && fixture.model.uiState.value.mini
                    }
                }
                assertEquals("Mini handoff must retain the prepared source", initialPrepares, fixture.engine.mediaPrepareCount)
                compose.onNodeWithTag("home-topbar").assertIsDisplayed()
                compose.onNode(hasContentDescription("Search YouTube") and hasAnyAncestor(hasTestTag("home-topbar"))).performClick()
                compose.waitForIdle()
                assertEquals(HomeOverlay.Search, home!!.homeViewModel.uiState.value.overlay)
                DeviceEvidence.shell("input keyevent KEYCODE_BACK")
                compose.waitForIdle()
                assertTrue(fixture.model.uiState.value.mini)
                fixture.instrumentation.runOnMainSync { fixture.model.onMiniRestore() }
                fixture.await { !fixture.model.uiState.value.mini && fixture.model.uiState.value.visible }
                fixture.await { fixture.surface()?.let(fixture.model::hasRenderedFrame) == true }
                awaitHandoffFrameRemoved()
                assertEquals(fixture.id, fixture.engine.snapshot.value.videoId)
                assertTrue(fixture.engine.snapshot.value.isPlaying)
                assertEquals("Mini restore must retain the prepared source", initialPrepares, fixture.engine.mediaPrepareCount)
            } finally { fixture.instrumentation.runOnMainSync { home?.finish() } }
        }
    }

    private fun awaitHandoffFrameRemoved() {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("player-handoff-frame").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("player-handoff-frame").assertDoesNotExist()
    }
}
