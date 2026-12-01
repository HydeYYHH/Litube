package com.hhst.youtubelite.player.surface

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Rect as AndroidRect
import android.os.Build
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.PreferenceStore
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.core.TestJson
import com.hhst.youtubelite.player.PlayerUiState
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.theme.AppTheme
import java.util.concurrent.CopyOnWriteArrayList
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WindowTransitionAndroidTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun embeddedBoundsAreReportedAfterTheFirstLayout() {
        val store = MiniPlayerStore(PreferenceStore.of(compose.activity, "embedded-bounds").apply { clearAll() })
        var reported: Rect? = null
        var density = 1f
        compose.setContent { AppTheme {
            density = LocalDensity.current.density
            MiniPlayerWindow(390, 0, store, false, {}, mini = false,
                embeddedTopDp = 24, embeddedHeightDp = 219,
                onBoundsChanged = { reported = it }, modifier = Modifier.size(390.dp, 600.dp)) {
                Box(Modifier.fillMaxSize())
            }
        } }
        compose.waitForIdle()
        assertNotNull("A static Watch player must publish its bounds before navigation", reported)
        assertEquals(390*density, reported!!.width, 2f)
        assertEquals(219*density, reported!!.height, 2f)
    }

    @Test fun navigationEntryDrawsBeforeSettlingAndKeepsOneSurface() {
        val store = MiniPlayerStore(PreferenceStore.of(compose.activity, "mini-back").apply { clearAll() })
        var ready = false
        var firstReadyWidth: Float? = null
        var currentWidth = 0f
        var surfaces = 0
        var density = 1f
        var videoSurface: SurfaceView? = null
        var parentHeight by mutableStateOf(600.dp)
        var hostReady by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent { AppTheme {
            density = LocalDensity.current.density
            MiniPlayerWindow(390, 0, store, false, {},
                animateFromBounds = Rect(0f, 24*density, 390*density, 243*density),
                entryAnimationReady = hostReady,
                onBoundsChanged = { currentWidth = it.width },
                onReadyForDisplay = { ready = true; if (firstReadyWidth == null) firstReadyWidth = currentWidth },
                modifier = Modifier.size(390.dp, parentHeight)) {
                AndroidView(factory = { context -> surfaces++; SurfaceView(context).also {
                    videoSurface = it; it.holder.setFixedSize(640, 360)
                } }, modifier = Modifier.fillMaxSize())
            }
        } }
        compose.mainClock.advanceTimeBy(600)
        compose.runOnIdle {
            assertTrue("The destination must draw the collapse, not wait until it settles", ready)
            assertTrue("The first displayed frame must not flash at the dock before expanding", firstReadyWidth!! > store.load().widthDp * density)
            assertEquals(640, videoSurface!!.holder.surfaceFrame.width())
        }
        val waiting = compose.onNodeWithTag("player-window").fetchSemanticsNode().boundsInRoot
        assertEquals("Time spent waiting for the destination must not consume the animation", 390*density, waiting.width, 2f)
        compose.runOnIdle { hostReady = true }
        compose.mainClock.advanceTimeBy(128)
        val shrinking = compose.onNodeWithTag("player-window").fetchSemanticsNode().boundsInRoot
        assertTrue(shrinking.width < 390*density)
        assertTrue(shrinking.width > store.load().widthDp * density)
        compose.runOnIdle { parentHeight = 560.dp }
        compose.mainClock.advanceTimeBy(32)
        val resized = compose.onNodeWithTag("player-window").fetchSemanticsNode().boundsInRoot
        assertTrue("Settling destination insets must not skip the remaining collapse", resized.width > store.load().widthDp * density)
        compose.mainClock.advanceTimeBy(400)
        compose.runOnIdle {
            assertEquals(1, surfaces)
            assertEquals(640, videoSurface!!.holder.surfaceFrame.width())
            assertEquals(360, videoSurface!!.holder.surfaceFrame.height())
        }
        val settled = compose.onNodeWithTag("player-window").fetchSemanticsNode().boundsInRoot
        assertEquals(store.load().widthDp * density, settled.width, 2f)
        compose.mainClock.autoAdvance = true
    }

    @Test fun localBackWaitsForOriginAndDockDrawBeforeHandoff() {
        val store = MiniPlayerStore(PreferenceStore.of(compose.activity, "mini-back-draw").apply { clearAll() })
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val decor = compose.activity.window.decorView
        fun flushPendingLayout(view: View) {
            (view as? RootForTest)?.measureAndLayoutForTest()
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) flushPendingLayout(view.getChildAt(index))
            }
        }
        val blockDraw = AtomicBoolean(false)
        val blockedDraws = AtomicInteger()
        val bounds = AtomicReference(Rect.Zero)
        val drawnBounds = CopyOnWriteArrayList<Rect>()
        val settledBounds = AtomicReference<Rect?>()
        val settled = AtomicInteger()
        val miniProgress = AtomicReference(0f)
        var mini by mutableStateOf(false)
        var parentHeight by mutableStateOf(600.dp)
        var density = 1f
        var surfaces = 0
        var videoSurface: SurfaceView? = null
        compose.setContent { AppTheme {
            density = LocalDensity.current.density
            MiniPlayerWindow(390, 0, store, false, {}, mini = mini,
                embeddedTopDp = 24, embeddedHeightDp = 219, embeddedWidthDp = 390,
                onBoundsChanged = { bounds.set(it) },
                onMiniDragProgress = { miniProgress.set(it) },
                onMiniSettled = { settledBounds.set(it); settled.incrementAndGet() },
                modifier = Modifier.size(390.dp, parentHeight)) {
                Box(Modifier.fillMaxSize().drawWithContent {
                    drawContent()
                    drawnBounds.add(bounds.get())
                }) {
                    AndroidView(factory = { context -> surfaces++; SurfaceView(context).also {
                        videoSurface = it
                        it.holder.setFixedSize(640, 360)
                    } }, modifier = Modifier.fillMaxSize())
                }
            }
        } }
        compose.waitForIdle()
        val origin = bounds.get()
        val originalSurface = videoSurface
        var originDraws = 0
        val gate = ViewTreeObserver.OnPreDrawListener {
            if (blockDraw.get()) { blockedDraws.incrementAndGet(); false } else true
        }
        compose.mainClock.autoAdvance = false
        instrumentation.runOnMainSync { decor.viewTreeObserver.addOnPreDrawListener(gate) }
        try {
            instrumentation.runOnMainSync {
                blockDraw.set(true)
                originDraws = drawnBounds.size
                mini = true
                decor.postInvalidateOnAnimation()
            }
            compose.mainClock.advanceTimeBy(32)
            compose.waitUntil(5_000) { blockedDraws.get() > 0 }
            compose.mainClock.advanceTimeBy(600)
            instrumentation.runOnMainSync {
                flushPendingLayout(decor)
                assertEquals("A blocked origin draw must not consume the Back clock", origin.width, bounds.get().width, 2f)
                assertEquals(0f, miniProgress.get(), 0.001f)
                assertEquals(originDraws, drawnBounds.size)
                assertEquals(0, settled.get())
                blockDraw.set(false)
                decor.postInvalidateOnAnimation()
            }
            compose.waitUntil(5_000) { drawnBounds.size > originDraws }
            instrumentation.runOnMainSync {
                assertEquals("The first actual draw is still the origin", origin.width, drawnBounds.last().width, 2f)
                assertEquals(0, settled.get())
            }
            compose.mainClock.advanceTimeBy(64)
            val dockWidth = MiniPlayerLayout.computeSpec(390, 0, MiniPlayerLayout.NO_WIDTH_OVERRIDE_DP).widthDp * density
            compose.waitUntil(5_000) {
                drawnBounds.any { it.width < origin.width - 4f && it.width > dockWidth + 4f }
            }
            val blockedBeforeDock = blockedDraws.get()
            var drawsBeforeDock = 0
            instrumentation.runOnMainSync {
                blockDraw.set(true)
                drawsBeforeDock = drawnBounds.size
                decor.postInvalidateOnAnimation()
            }
            compose.mainClock.advanceTimeBy(600)
            instrumentation.runOnMainSync { flushPendingLayout(decor) }
            compose.waitUntil(5_000) {
                blockedDraws.get() > blockedBeforeDock && miniProgress.get() == 1f &&
                    abs(bounds.get().width - dockWidth) < 2f
            }
            val beforeRetarget = bounds.get()
            instrumentation.runOnMainSync {
                assertEquals("Finishing the clock cannot hand off an undrawn dock", 0, settled.get())
                // Retarget while waiting for the terminal draw, without another animation.
                parentHeight = 560.dp
            }
            compose.mainClock.advanceTimeBy(32)
            try {
                compose.waitUntil(5_000) {
                    // Android may defer Compose-only layout until dispatchDraw; flush that work while PreDraw still rejects actual drawing.
                    compose.mainClock.advanceTimeByFrame()
                    instrumentation.runOnMainSync { flushPendingLayout(decor) }
                    abs(bounds.get().top - (beforeRetarget.top - 40 * density)) < 2f
                }
            } catch (failure: ComposeTimeoutException) {
                throw AssertionError("Dock must retarget by -40dp before drawing: before=$beforeRetarget, " +
                    "current=${bounds.get()}, density=$density, latestDraw=${drawnBounds.lastOrNull()}, " +
                    "progress=${miniProgress.get()}, settled=${settled.get()}, blocked=${blockedDraws.get()}", failure)
            }
            instrumentation.runOnMainSync {
                assertEquals(0, settled.get())
                assertEquals("Flushing layout must not draw the pending dock", drawsBeforeDock, drawnBounds.size)
                blockDraw.set(false)
                decor.postInvalidateOnAnimation()
            }
            compose.waitUntil(5_000) { settled.get() == 1 }
            instrumentation.runOnMainSync {
                assertEquals("Publish the dock that actually drew, including its current insets", drawnBounds.last(), settledBounds.get())
                assertEquals(dockWidth, settledBounds.get()!!.width, 2f)
                assertEquals(1, surfaces)
                assertSame(originalSurface, videoSurface)
                assertEquals(640, videoSurface!!.holder.surfaceFrame.width())
                assertEquals(360, videoSurface!!.holder.surfaceFrame.height())
            }
        } finally {
            instrumentation.runOnMainSync {
                blockDraw.set(false)
                decor.viewTreeObserver.removeOnPreDrawListener(gate)
                decor.postInvalidateOnAnimation()
            }
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun miniCornersRevealTheSameBackdropDuringDragAndAfterSettle() {
        val store = MiniPlayerStore(PreferenceStore.of(compose.activity, "mini-corners").apply { clearAll() })
        var mini by mutableStateOf(false)
        var swipe: FullscreenSwipeHandle? = null
        var density = 1f
        compose.setContent { AppTheme {
            density = LocalDensity.current.density
            Box(Modifier.fillMaxSize().background(Color.Green)) {
                MiniPlayerWindow(390, 0, store, false, {}, mini = mini,
                    embeddedTopDp = 24, embeddedHeightDp = 219, embeddedWidthDp = 390,
                    onMiniSwipe = { mini = true }, modifier = Modifier.size(390.dp, 600.dp)) {
                    if (!mini) swipe = LocalFullscreenSwipeHandle.current
                    Box(Modifier.fillMaxSize().background(Color.Blue))
                }
            }
        } }
        fun assertRounded() {
            val pixels = compose.onNodeWithTag("player-window").captureToImage().toPixelMap()
            assertEquals("Rounded corners must show the browse background, without a black square", Color.Green, pixels[1, 1])
            assertEquals(Color.Blue, pixels[pixels.width / 2, pixels.height / 2])
        }
        compose.waitForIdle()
        compose.runOnIdle { swipe!!.drag(100 * density) }
        compose.waitForIdle()
        assertRounded()
        compose.runOnIdle { swipe!!.end(false) }
        compose.waitForIdle()
        assertFalse(mini)
        compose.runOnIdle { swipe!!.drag(200 * density); swipe!!.release(200 * density, 0f) }
        compose.waitForIdle()
        assertTrue(mini)
        assertRounded()
    }

    @Test fun miniSwipeFollowsBothAxesAndFinishesOnlyAfterSettling() {
        val store = MiniPlayerStore(PreferenceStore.of(compose.activity, "mini-swipe").apply { clearAll() })
        var mini by mutableStateOf(false)
        var handle: FullscreenSwipeHandle? = null
        var revealed = false
        var finished = 0
        var surfaces = 0
        var density = 1f
        var videoSurface: SurfaceView? = null
        var miniPreview = false
        val captureStartWidths = mutableListOf<Int>()
        var cancelledCaptures = 0
        compose.setContent { AppTheme {
            density = LocalDensity.current.density
            MiniPlayerWindow(LocalConfiguration.current.screenWidthDp, 0, store, false, {},
                mini = mini, embeddedTopDp = 24, embeddedHeightDp = 200, embeddedWidthDp = 390,
                onMiniSwipe = { mini = true }, onMiniDragChanged = { revealed = it },
                onMiniTransitionStart = { captureStartWidths.add(requireNotNull(videoSurface).width) },
                onMiniTransitionCancel = { cancelledCaptures++ },
                onMiniSwipeFinished = { finished++ }, modifier = Modifier.size(390.dp, 600.dp)) {
                if (!mini) handle = LocalFullscreenSwipeHandle.current
                miniPreview = LocalMiniTransitionActive.current
                Box(Modifier.fillMaxSize().testTag("window")) {
                    AndroidView(factory = { context -> surfaces++; SurfaceView(context).also {
                        videoSurface = it; it.holder.setFixedSize(640, 360)
                    } }, modifier = Modifier.fillMaxSize())
                }
            }
        } }
        compose.waitForIdle()
        val initial = compose.onNodeWithTag("player-window").fetchSemanticsNode().boundsInRoot
        val originalWidth = requireNotNull(videoSurface).width
        compose.runOnIdle { handle!!.horizontal = 20 * density; handle!!.drag(100 * density) }
        compose.waitForIdle()
        val held = compose.onNodeWithTag("player-window").fetchSemanticsNode().boundsInRoot
        assertEquals(initial.center.x + 20*density, held.center.x, 2f)
        assertEquals(initial.center.y + 100*density, held.center.y, 2f)
        assertTrue("Chrome uses the visible mini window size", held.width < initial.width)
        assertEquals("Capture must start with the native view's original geometry", listOf(originalWidth), captureStartWidths)
        assertEquals(held.width, compose.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot.width, 2f)
        assertTrue(miniPreview)
        assertEquals(640, videoSurface!!.holder.surfaceFrame.width())
        assertTrue(revealed)
        assertEquals(0, finished)
        compose.runOnIdle { handle!!.end(false) }
        compose.waitForIdle()
        assertFalse(revealed)
        assertFalse(mini)
        assertFalse(miniPreview)
        assertEquals("Cancelling a preview must retire its capture ticket", 1, cancelledCaptures)
        assertEquals(640, videoSurface!!.holder.surfaceFrame.width())
        compose.runOnIdle { handle!!.horizontal = 0f; handle!!.drag(200*density) }
        compose.waitForIdle()
        assertEquals("A second gesture must request its own picture before resizing", listOf(originalWidth, originalWidth), captureStartWidths)
        compose.runOnIdle { handle!!.release(200*density, 0f) }
        compose.waitForIdle()
        assertTrue(mini)
        assertEquals(1, finished)
        assertEquals(1, surfaces)
        assertEquals("Settling must not resize the video buffer", 640, videoSurface!!.holder.surfaceFrame.width())
        assertEquals(360, videoSurface!!.holder.surfaceFrame.height())
    }

    @Test fun inactivePipBoundsDoNotOverwriteMiniPlacement() {
        val store = MiniPlayerStore(PreferenceStore.of(ApplicationProvider.getApplicationContext<Context>(), "transition-placement").apply { clearAll() })
        store.save(220, -180f, -150f)
        var mini by mutableStateOf(true)
        var pip by mutableStateOf(false)
        compose.setContent { AppTheme {
            val width = LocalConfiguration.current.screenWidthDp
            MiniPlayerWindow(width, 0, store, false, {}, mini = mini, fillsWindow = pip,
                fullscreenSwipeEnabled = !pip, embeddedTopDp = 24, embeddedHeightDp = 200,
                modifier = Modifier.size(if (pip) 160.dp else width.dp, if (pip) 90.dp else 600.dp)) {
                Box(Modifier.fillMaxSize().testTag("window"))
            }
        } }
        compose.waitForIdle()
        val saved = store.load()
        val initial = compose.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { mini = false; pip = true }
        compose.waitForIdle()
        assertEquals(saved, store.load())
        compose.runOnIdle { pip = false }
        compose.waitForIdle()
        assertEquals(saved, store.load())
        compose.runOnIdle { mini = true }
        compose.waitForIdle()
        val restored = compose.onNodeWithTag("window").fetchSemanticsNode().boundsInRoot
        assertEquals(initial.left, restored.left, 1f)
        assertEquals(initial.top, restored.top, 1f)
        assertEquals(saved, store.load())
    }

    @Test @UnstableApi fun fullscreenFollowsFingerAndCancelsWithoutReplacingSurface() {
        val store = MiniPlayerStore(PreferenceStore.of(ApplicationProvider.getApplicationContext<Context>(), "transition-fullscreen").apply { clearAll() })
        var fullscreen by mutableStateOf(false)
        var enabled by mutableStateOf(true)
        var density = 1f
        var surfaces = 0
        var handle: FullscreenSwipeHandle? = null
        var surface: SurfaceView? = null
        val reportedBounds = AtomicReference(Rect.Zero)
        val actualDraws = AtomicInteger()
        val actualCommits = AtomicInteger()
        val lastDraw = AtomicReference<Map<String, Any?>>(emptyMap())
        val lastCommit = AtomicReference<Map<String, Any?>>(emptyMap())
        val pendingCommits = CopyOnWriteArrayList<Runnable>()
        val callbacks = proxyActions("window-picture-continuity")
        val picture = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.GREEN)
            val canvas = Canvas(this)
            canvas.drawRect(70f, 65f, 102f, 97f, Paint().apply { color = AndroidColor.MAGENTA })
            canvas.drawRect(218f, 65f, 250f, 97f, Paint().apply { color = AndroidColor.CYAN })
        }
        compose.setContent { AppTheme { CompositionLocalProvider(LocalMotionScale provides 1f) {
            density = LocalDensity.current.density
            MiniPlayerWindow(LocalConfiguration.current.screenWidthDp, 0, store, false, {}, mini = false,
                // A shallow embedded slot exercises the fitted-picture compensation when fullscreen has a different aspect ratio.
                fillsWindow = fullscreen, embeddedTopDp = 100, embeddedHeightDp = 160,
                onFullscreenSwipe = { fullscreen = it },
                onBoundsChanged = { reportedBounds.set(it) },
                modifier = Modifier.size(LocalConfiguration.current.screenWidthDp.dp, 600.dp).testTag("root")) {
                handle = LocalFullscreenSwipeHandle.current
                PlayerSurface(
                    PlayerUiState(videoId = "continuity", visible = true, prepared = true,
                        fullscreen = fullscreen, controlsVisible = false, videoWidth = 640, videoHeight = 360,
                        hasRenderedVideoFrame = true),
                    remember { mutableStateOf(0L) }, remember { mutableStateOf(0L) },
                    remember { mutableStateOf(null) }, remember { mutableStateOf(null) },
                    remember { mutableStateOf(emptyList()) }, callbacks,
                    { surface = it; surfaces++ }, {}, zoneEnabled = { enabled },
                    managedByHost = true, transitionFrame = picture,
                )
            }
        } } }
        compose.waitForIdle()
        compose.waitUntil(5_000) { surface?.holder?.surface?.isValid == true && surface?.holder?.surfaceFrame?.width() == 640 }
        val originalSurface = requireNotNull(surface)
        val originalBuffer = AndroidRect(originalSurface.holder.surfaceFrame)
        fun bounds() = compose.onNodeWithTag("player-window").fetchSemanticsNode().boundsInRoot
        data class Markers(val left: Rect, val right: Rect) {
            val center: Offset get() = (left.center + right.center) / 2f
            val span: Float get() = right.center.x - left.center.x
        }
        fun markers(phase: String? = null): Markers {
            compose.waitForIdle()
            val beforeDraw = actualDraws.get()
            val beforeCommit = actualCommits.get()
            val capture = compose.onNodeWithTag("root").captureToImage()
            val pixels = capture.toPixelMap()
            val evidence = mutableMapOf<String, Any?>(
                "phase" to phase, "clock_ms" to compose.mainClock.currentTime,
                "draws_before_copy" to beforeDraw, "commits_before_copy" to beforeCommit,
                "draws_after_copy" to actualDraws.get(), "commits_after_copy" to actualCommits.get(),
                "last_draw" to lastDraw.get(), "last_commit" to lastCommit.get(),
                "window_semantics" to bounds().toString(),
                "image_semantics" to runCatching {
                    compose.onNodeWithTag("player-handoff-frame", useUnmergedTree = true)
                        .fetchSemanticsNode().boundsInRoot.toString()
                }.getOrNull(),
            )
            compose.runOnIdle {
                val location = IntArray(2).also(originalSurface::getLocationInWindow)
                evidence.putAll(mapOf(
                    "fullscreen" to fullscreen, "reported_window" to reportedBounds.get().toString(),
                    "picture_scale" to handle?.pictureScale,
                    "picture_translation_x" to handle?.pictureTranslationX,
                    "picture_translation_y" to handle?.pictureTranslationY,
                    "native_width" to originalSurface.width, "native_height" to originalSurface.height,
                    "native_location" to location.toList(), "native_buffer" to originalSurface.holder.surfaceFrame.toString(),
                    "native_valid" to originalSurface.holder.surface.isValid,
                    "same_surface" to (originalSurface === surface), "surface_count" to surfaces,
                ))
            }
            val left = intArrayOf(pixels.width, pixels.height, -1, -1)
            val right = intArrayOf(pixels.width, pixels.height, -1, -1)
            for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                val color = pixels[x, y]
                val edges = when {
                    color.red > .8f && color.blue > .8f && color.green < .2f -> left
                    color.green > .8f && color.blue > .8f && color.red < .2f -> right
                    else -> continue
                }
                edges[0] = minOf(edges[0], x); edges[1] = minOf(edges[1], y)
                edges[2] = maxOf(edges[2], x); edges[3] = maxOf(edges[3], y)
            }
            evidence["left_marker"] = left.toList()
            evidence["right_marker"] = right.toList()
            if (phase != null) {
                val directory = File(compose.activity.filesDir, "device-evidence").apply { mkdirs() }
                File(directory, "window-picture-$phase.png").outputStream().use {
                    capture.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                DeviceEvidence.writeJson("window-picture-$phase.json", TestJson.any(evidence))
            }
            fun rect(edges: IntArray): Rect {
                assertTrue("The real picture must render both colored markers: ${edges.toList()}; state=$evidence",
                    edges[2] > edges[0] && edges[3] > edges[1])
                return Rect(edges[0].toFloat(), edges[1].toFloat(), edges[2] + 1f, edges[3] + 1f)
            }
            return Markers(rect(left), rect(right))
        }
        fun assertSamePicture(message: String, expected: Markers, actual: Markers) {
            assertEquals("$message left", expected.left.left, actual.left.left, 2f)
            assertEquals("$message top", expected.left.top, actual.left.top, 2f)
            assertEquals("$message width", expected.left.width, actual.left.width, 2f)
            assertEquals("$message height", expected.left.height, actual.left.height, 2f)
            assertEquals("$message second marker", expected.right.left, actual.right.left, 2f)
            assertEquals("$message second top", expected.right.top, actual.right.top, 2f)
        }
        fun assertSameOutput() {
            assertSame(originalSurface, surface)
            assertEquals(originalBuffer, originalSurface.holder.surfaceFrame)
            assertEquals(1, surfaces)
        }
        val embedded = bounds()
        val originalPicture = markers()
        val root = compose.onNodeWithTag("root")
        // Deliberate travel clears the production distance threshold without a fling.
        root.performTouchInput { down(embedded.center); moveBy(Offset(0f, -120*density)) }
        compose.waitForIdle()
        val preview = bounds()
        assertEquals("Drag keeps the player size", embedded.height, preview.height, 2f)
        assertEquals(embedded.top, preview.top, 2f)
        val heldScale = requireNotNull(handle).pictureScale
        val heldPicture = markers("held")
        assertTrue(heldScale > 1f)
        assertTrue("The pixels magnify while the player stays fixed", heldPicture.span > originalPicture.span + 2f)
        assertSameOutput()
        assertFalse(fullscreen)
        compose.mainClock.autoAdvance = false
        val observer = compose.activity.window.decorView.viewTreeObserver
        val actualDraw = ViewTreeObserver.OnDrawListener {
            val drawn = mapOf(
                "serial" to actualDraws.incrementAndGet(), "fullscreen" to fullscreen,
                "reported_window" to reportedBounds.get().toString(),
                "picture_scale" to handle?.pictureScale,
                "picture_translation_y" to handle?.pictureTranslationY,
                "native_width" to originalSurface.width, "native_height" to originalSurface.height,
            )
            lastDraw.set(drawn)
            if (Build.VERSION.SDK_INT >= 29 && compose.activity.window.decorView.isHardwareAccelerated) {
                lateinit var committed: Runnable
                committed = Runnable {
                    actualCommits.incrementAndGet()
                    lastCommit.set(drawn)
                    pendingCommits.remove(committed)
                }
                pendingCommits.add(committed)
                observer.registerFrameCommitCallback(committed)
            }
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync { observer.addOnDrawListener(actualDraw) }
        try {
            root.performTouchInput { up() }
            compose.mainClock.advanceTimeByFrame()
            val first = markers("first")
            assertSamePicture("The first fullscreen frame must retain the held picture", heldPicture, first)
            compose.mainClock.advanceTimeBy(96)
            assertTrue(fullscreen)
            val middle = markers()
            assertEquals("The picture travels within the fullscreen container", 600*density, bounds().height, 2f)
            compose.mainClock.advanceTimeBy(400)
            val fullPicture = markers()
            assertTrue("The fixture must have a measurable scale change", fullPicture.span > first.span + 4f)
            assertTrue("Picture scale must move continuously between the held and full-size pixels: first=$first middle=$middle end=$fullPicture",
                middle.span > first.span && middle.span < fullPicture.span)
            assertTrue("The picture center must travel rather than jump to fullscreen: first=$first middle=$middle end=$fullPicture",
                middle.center.y > first.center.y && middle.center.y < fullPicture.center.y)
            assertSameOutput()
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                if (observer.isAlive) {
                    observer.removeOnDrawListener(actualDraw)
                    if (Build.VERSION.SDK_INT >= 29) pendingCommits.forEach { observer.unregisterFrameCommitCallback(it) }
                }
                pendingCommits.clear()
            }
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
        assertTrue(fullscreen)
        assertEquals(600*density, bounds().height, 2f)
        val full = bounds()
        val fullPicture = markers()
        root.performTouchInput { down(full.center); moveBy(Offset(0f, 120*density)) }
        compose.waitForIdle()
        val exitPreview = markers()
        assertEquals("Downward dragging keeps the fullscreen container fixed", full, bounds())
        assertEquals("Resistance moves the picture without scaling it", fullPicture.span, exitPreview.span, 2f)
        assertTrue("Picture travel must be visible and smaller than finger travel",
            exitPreview.center.y > fullPicture.center.y + 2f && exitPreview.center.y < fullPicture.center.y + 120*density)
        assertSameOutput()
        root.performTouchInput { up() }
        compose.waitForIdle()
        assertFalse(fullscreen)
        assertEquals(embedded.height, bounds().height, 2f)
        assertEquals(1f, requireNotNull(handle).pictureScale, 0.001f)
        assertSamePicture("Confirmed exit restores the original picture", originalPicture, markers())
        root.performTouchInput { down(bounds().center); moveBy(Offset(0f, -50*density)) }
        compose.waitForIdle()
        val cancelledScale = handle!!.pictureScale
        val cancelledPicture = markers()
        assertTrue(cancelledScale > 1f)
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { enabled = false }
            root.performTouchInput { cancel() }
            compose.mainClock.advanceTimeBy(96)
            val middle = markers()
            assertTrue("Cancellation must settle the displayed picture scale",
                handle!!.pictureScale > 1f && handle!!.pictureScale < cancelledScale)
            assertTrue("Cancelled pixels return continuously toward their original scale",
                middle.span > originalPicture.span && middle.span < cancelledPicture.span)
            assertEquals(embedded.height, bounds().height, 2f)
            compose.mainClock.advanceTimeBy(400)
        } finally { compose.mainClock.autoAdvance = true }
        compose.waitForIdle()
        assertFalse(fullscreen)
        assertEquals(embedded.height, bounds().height, 2f)
        assertEquals(1f, handle!!.pictureScale, 0.001f)
        assertSamePicture("Cancellation restores both picture markers", originalPicture, markers())
        compose.runOnIdle { handle!!.drag(-80*density); handle!!.end(false) }
        compose.waitForIdle()
        assertEquals(embedded.height, bounds().height, 2f)
        assertEquals(1, surfaces)
        assertSameOutput()
    }
}
