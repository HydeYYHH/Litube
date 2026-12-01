@file:OptIn(UnstableApi::class)

package com.hhst.youtubelite.player.engine

import android.R
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.filters.SdkSuppress
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.core.TestJson
import com.hhst.youtubelite.navigation.WatchTransition
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchHandoffSourceAndroidTest {
    @SdkSuppress(minSdkVersion = 34)
    @Test fun anAttachedVideoSurfaceSurvivesTemporaryVisibilityChanges() {
        OfflineWatchFixture("visibleFrm1").use { fixture ->
            fixture.launch()
            val surface = requireNotNull(fixture.surface())
            fixture.await { fixture.model.hasRenderedFrame(surface) }
            val prepares = fixture.engine.mediaPrepareCount
            val claim = fixture.engine.videoOutputGeneration
            val turns = CountDownLatch(1)
            fixture.instrumentation.runOnMainSync {
                surface.visibility = View.INVISIBLE
                fixture.activity.window.decorView.postOnAnimation {
                    fixture.activity.window.decorView.postOnAnimation { turns.countDown() }
                }
            }
            try {
                assertTrue("The visibility change must traverse two real display frames", turns.await(3, TimeUnit.SECONDS))
                fixture.instrumentation.runOnMainSync {
                    assertFalse(surface.isShown)
                    assertTrue("Temporary invisibility must keep the attached decoder Surface valid", surface.holder.surface.isValid)
                    assertEquals("Temporary invisibility must keep the same output claim", claim, fixture.engine.videoOutputGeneration)
                }
            } finally {
                fixture.instrumentation.runOnMainSync { surface.visibility = View.VISIBLE }
            }
            fixture.await { fixture.model.hasRenderedFrame(surface) }
            assertEquals(prepares, fixture.engine.mediaPrepareCount)
        }
    }

    @Test fun rebuildingTheSameVideoMustAwaitItsNewSourcesFirstFrame() {
        OfflineWatchFixture("rebuildFrm1").use { fixture ->
            fixture.launch()
            val original = requireNotNull(fixture.surface())
            fixture.await { fixture.model.hasRenderedFrame(original) }
            val prepares = fixture.engine.mediaPrepareCount
            fixture.instrumentation.runOnMainSync {
                val previousClaim = fixture.engine.videoOutputGeneration
                fixture.engine.setAudioOnly(true)
                fixture.engine.setAudioOnly(false, rebuildIfNeeded = true)
                assertFalse("A same-ID source rebuild cannot retain the old source's first-frame readiness",
                    fixture.engine.snapshot.value.firstFrameRendered)
                assertFalse(fixture.model.hasRenderedFrame(original))
                assertTrue(fixture.engine.videoOutputGeneration > previousClaim)
            }
            fixture.await { fixture.model.hasRenderedFrame(original) }
            assertEquals(prepares + 1, fixture.engine.mediaPrepareCount)
        }
    }

    @Test fun reopeningTheSameVideoCannotConsumeAPictureFromItsStoppedPlaybackRequest() {
        OfflineWatchFixture("handoffCtx1").use { fixture ->
            fixture.launch()
            val original = requireNotNull(fixture.surface())
            fixture.await { fixture.model.hasRenderedFrame(original) }
            val copied = CountDownLatch(1)
            fixture.instrumentation.runOnMainSync {
                fixture.model.prepareWindowHandoff(original) { copied.countDown() }
            }
            assertTrue("The live source must finish its capture", copied.await(3, TimeUnit.SECONDS))
            fixture.instrumentation.runOnMainSync {
                val frame = requireNotNull(WatchTransition.videoFrame)
                assertSame(original, frame.source.get())
                assertTrue(frame.isCurrent())
                fixture.model.onMiniClose()
                assertNull("Stopping the media request must retire its picture immediately", WatchTransition.videoFrame)
                fixture.model.openVideo(fixture.id)
                assertEquals("The new request intentionally has the same video ID", fixture.id, fixture.model.uiState.value.videoId)
                assertFalse("A same-ID reopen must not restore an earlier request's scope", frame.isCurrent())
                assertNull("The new player must not borrow the stopped request's image", WatchTransition.videoFrame)
            }
        }
    }

    @Test fun aQueuedFirstFrameFromAnEarlierClaimCannotConfirmTheSameSurfaceAfterAReclaim() {
        OfflineWatchFixture("handoffOld1").use { fixture ->
            fixture.launch()
            val original = requireNotNull(fixture.surface())
            fixture.await { fixture.model.hasRenderedFrame(original) }
            val previousFrameTime = SystemClock.elapsedRealtime() - 1
            val prepares = fixture.engine.mediaPrepareCount
            lateinit var other: SurfaceView
            lateinit var content: ViewGroup
            fixture.instrumentation.runOnMainSync {
                content = fixture.activity.findViewById(R.id.content)
                other = SurfaceView(fixture.activity)
                content.addView(other, ViewGroup.LayoutParams(160, 90))
            }
            try {
                fixture.await { other.holder.surface.isValid }
                fixture.instrumentation.runOnMainSync {
                    val previousClaim = fixture.engine.videoOutputGeneration
                    fixture.model.attachSurface(other)
                    fixture.model.attachSurface(original)
                    assertTrue(fixture.engine.videoOutputGeneration > previousClaim)
                    assertFalse(fixture.engine.snapshot.value.firstFrameRendered)
                    assertFalse("The old A event must be rejected after A -> B -> A, even though its Surface matches",
                        fixture.engine.onRenderedVideoFrame(original.holder.surface, previousFrameTime))
                    assertFalse("A queued old event must not set this claim's readiness", fixture.model.hasRenderedFrame(original))
                }
                fixture.await { fixture.model.hasRenderedFrame(original) }
                assertEquals("Reclaiming output must keep the prepared media", prepares, fixture.engine.mediaPrepareCount)
            } finally {
                fixture.instrumentation.runOnMainSync { content.removeView(other) }
            }
        }
    }

    @Test fun destinationClaimingOutputCannotReplaceTheOutgoingHostsCapturedPicture() {
        OfflineWatchFixture("handoffSrc1").use { fixture ->
            fixture.launch()
            val original = requireNotNull(fixture.surface())
            fixture.await { fixture.model.hasRenderedFrame(original) }
            val prepares = fixture.engine.mediaPrepareCount
            lateinit var destination: SurfaceView
            lateinit var content: ViewGroup
            fixture.instrumentation.runOnMainSync {
                content = fixture.activity.findViewById(R.id.content)
                destination = SurfaceView(fixture.activity)
                content.addView(destination, ViewGroup.LayoutParams(160, 90))
            }
            try {
                fixture.await { destination.holder.surface.isValid }
                val evidence = mutableMapOf<String, Any?>()
                val sourceProbe = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
                val sourceCopied = CountDownLatch(1)
                fixture.instrumentation.runOnMainSync {
                    evidence["sourceBefore"] = "${original.width}x${original.height}; valid=${original.holder.surface.isValid}; buffer=${original.holder.surfaceFrame}"
                    PixelCopy.request(original, sourceProbe, { status ->
                        evidence["beforeCopyStatus"] = status
                        evidence["beforeCopyPixel"] = sourceProbe.getPixel(16, 16)
                        sourceCopied.countDown()
                    }, Handler(Looper.getMainLooper()))
                }
                assertTrue("The source-buffer precondition must finish", sourceCopied.await(3, TimeUnit.SECONDS))
                try {
                    assertEquals("The source must have an actual queued buffer: $evidence", PixelCopy.SUCCESS, evidence["beforeCopyStatus"])
                    val pixel = sourceProbe.getPixel(16, 16)
                    assertTrue("The source picture must already be decoded blue before output moves (pixel=$pixel)",
                        Color.blue(pixel) > 60 && Color.green(pixel) < 40)
                } finally { sourceProbe.recycle() }
                val activeCopied = CountDownLatch(1)
                fixture.instrumentation.runOnMainSync {
                    fixture.model.prepareWindowHandoff(original) { activeCopied.countDown() }
                }
                assertTrue("The active outgoing source must be captured", activeCopied.await(3, TimeUnit.SECONDS))
                fixture.instrumentation.runOnMainSync {
                    val frame = requireNotNull(WatchTransition.videoFrame)
                    assertSame("An explicit active source must be used for capture", original, frame.source.get())
                    assertEquals(fixture.id, frame.videoId)
                    val pixel = frame.image.getPixel(frame.image.width / 4, (frame.image.height * .45f).toInt())
                    assertTrue("The active original snapshot must contain decoded blue video (pixel=$pixel)",
                        Color.blue(pixel) > 60 && Color.green(pixel) < 40)
                    fixture.model.attachSurface(destination)
                    assertFalse(fixture.model.hasRenderedFrame(original))
                }
                fixture.await { fixture.model.hasRenderedFrame(destination) }
                val destinationProbe = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
                val destinationCopied = CountDownLatch(1)
                fixture.instrumentation.runOnMainSync {
                    PixelCopy.request(destination, destinationProbe, { status ->
                        evidence["destinationCopyStatus"] = status
                        evidence["destinationCopyPixel"] = destinationProbe.getPixel(16, 16)
                        destinationCopied.countDown()
                    }, Handler(Looper.getMainLooper()))
                }
                assertTrue("The destination-buffer precondition must finish", destinationCopied.await(3, TimeUnit.SECONDS))
                try {
                    assertEquals("The destination must really own a queued buffer: $evidence",
                        PixelCopy.SUCCESS, evidence["destinationCopyStatus"])
                    val pixel = destinationProbe.getPixel(16, 16)
                    assertTrue("The destination must be able to expose an accidental global fallback (pixel=$pixel)",
                        Color.blue(pixel) > 60 && Color.green(pixel) < 40)
                } finally { destinationProbe.recycle() }
                val copied = CountDownLatch(1)
                val retainedProbe = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
                val retainedCopied = CountDownLatch(1)
                val sourceLifecycle = object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = Unit
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                    override fun surfaceDestroyed(holder: SurfaceHolder) { evidence["sourceDestroyed"] = true }
                }
                fixture.instrumentation.runOnMainSync {
                    original.holder.addCallback(sourceLifecycle)
                    // Codec output changes may release the previous Surface's queued buffers without destroying its holder; readable or NO_DATA, neither may borrow the destination.
                    evidence["sourceAfterClaim"] = "${original.width}x${original.height}; valid=${original.holder.surface.isValid}; buffer=${original.holder.surfaceFrame}"
                    val started = SystemClock.uptimeMillis()
                    fixture.model.prepareWindowHandoff(original) {
                        evidence["captureElapsedMs"] = SystemClock.uptimeMillis() - started
                        evidence["capturePresentAtCompletion"] = WatchTransition.videoFrame != null
                        copied.countDown()
                    }
                    PixelCopy.request(original, retainedProbe, { status ->
                        evidence["retainedCopyStatus"] = status
                        evidence["retainedCopyElapsedMs"] = SystemClock.uptimeMillis() - started
                        evidence["retainedCopyPixel"] = retainedProbe.getPixel(16, 16)
                        retainedCopied.countDown()
                    }, Handler(Looper.getMainLooper()))
                }
                assertTrue("The outgoing snapshot must finish", copied.await(3, TimeUnit.SECONDS))
                assertTrue("The retained-buffer probe must finish: $evidence", retainedCopied.await(3, TimeUnit.SECONDS))
                fixture.instrumentation.runOnMainSync {
                    original.holder.removeCallback(sourceLifecycle)
                    retainedProbe.recycle()
                    evidence["sourceStillValid"] = original.holder.surface.isValid
                    DeviceEvidence.writeJson("watch-handoff-source-state.json", TestJson.any(evidence))
                    val frame = WatchTransition.videoFrame
                    if (frame == null) {
                        assertEquals("An unavailable outgoing frame is allowed only when its native buffer is gone: $evidence",
                            PixelCopy.ERROR_SOURCE_NO_DATA, evidence["retainedCopyStatus"])
                    } else {
                        assertEquals(fixture.id, frame.videoId)
                        assertSame("Decoder ownership must not choose the snapshot source", original, frame.source.get())
                        val pixel = frame.image.getPixel(frame.image.width / 4, (frame.image.height * .45f).toInt())
                        assertTrue("A retained original snapshot must contain decoded blue video (pixel=$pixel)",
                            Color.blue(pixel) > 60 && Color.green(pixel) < 40)
                    }
                    assertEquals("Surface handoff must not prepare the media again", prepares, fixture.engine.mediaPrepareCount)

                    // An outgoing host may be disposed before navigation finishes; explicit null/invalid sources must complete without taking a frame from whichever destination owns the decoder.
                    var missingCompleted = false
                    fixture.model.prepareWindowHandoff(null) { missingCompleted = true }
                    assertTrue("A missing outgoing surface must not hold up navigation", missingCompleted)
                    assertTrue("A missing source must preserve only the already captured current-request image",
                        WatchTransition.videoFrame === frame)
                    var destroyedCompleted = false
                    fixture.model.prepareWindowHandoff(SurfaceView(fixture.activity)) { destroyedCompleted = true }
                    assertTrue("An unavailable holder must not hold up navigation", destroyedCompleted)
                    assertTrue("An unavailable source must not borrow the destination's picture",
                        WatchTransition.videoFrame === frame)
                }
            } finally {
                fixture.instrumentation.runOnMainSync {
                    fixture.model.detachSurface(destination)
                    content.removeView(destination)
                    if (original.holder.surface.isValid) fixture.model.attachSurface(original)
                }
            }
        }
    }
}
