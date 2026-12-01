package com.hhst.youtubelite.navigation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VideoFrameCaptureTest {
    @Test fun transientNativeFailuresRetryOnlyAfterTheSourceWindowSubmitsAnotherFrame() = runTest {
        val frames = ControlledFrames()
        val completed = mutableListOf<VideoCaptureOutcome>()
        val request = async { captureVideoFrame({ true }, frames, onComplete = completed::add) }
        for (failure in listOf(VideoCaptureResult.NoData, VideoCaptureResult.Transparent, VideoCaptureResult.NativeTimeout)) {
            frames.copies.receive().complete(failure)
            val draw = frames.draws.receive()
            assertTrue("An unread buffer must not retry before the source draws", frames.copies.tryReceive().isFailure)
            assertFalse("A transient failure must not release navigation without a frame", request.isCompleted)
            draw.complete(true)
        }
        frames.copies.receive().complete(VideoCaptureResult.Ready)
        request.await()
        assertEquals(listOf(VideoCaptureOutcome(VideoCaptureResult.Ready, 4, VideoCaptureResult.Ready)), completed)
        assertEquals(4, frames.copyCount)
        assertEquals(3, frames.drawCount)
    }

    @Test fun changingTheSourceScopeRejectsItsLateSuccessfulCopyWithoutStartingAnotherRead() = runTest {
        var current = true
        val frames = ControlledFrames()
        val completed = mutableListOf<VideoCaptureOutcome>()
        val request = async { captureVideoFrame({ current }, frames, onComplete = completed::add) }
        val oldCopy = frames.copies.receive()
        current = false
        oldCopy.complete(VideoCaptureResult.Ready)
        request.await()
        assertEquals(listOf(VideoCaptureOutcome(VideoCaptureResult.ScopeChanged, 1, VideoCaptureResult.Ready)), completed)
        assertTrue("A stale copy must not wait on or probe another source", frames.draws.tryReceive().isFailure)
        assertEquals(1, frames.copyCount)
        // A new request has its own outcome; the old completion cannot modify it.
        val next = ControlledFrames()
        val replacement = async { captureVideoFrame({ true }, next, onComplete = completed::add) }
        next.copies.receive().complete(VideoCaptureResult.Ready)
        replacement.await()
        assertEquals(VideoCaptureResult.Ready, completed.last().result)
        assertEquals(2, completed.size)
    }

    @Test fun cancellingAnInFlightReadReleasesItsCallerExactlyOnceAndIgnoresTheLateNativeResult() = runTest {
        val frames = ControlledFrames()
        val completed = mutableListOf<VideoCaptureOutcome>()
        val request = async { captureVideoFrame({ true }, frames, onComplete = completed::add) }
        val copy = frames.copies.receive()
        request.cancel()
        request.join()
        assertEquals(listOf(VideoCaptureOutcome(VideoCaptureResult.Cancelled, 1, null)), completed)
        copy.complete(VideoCaptureResult.Ready)
        runCurrent()
        assertEquals("A late native callback must not release the caller twice", 1, completed.size)
        assertEquals(1, frames.copyCount)
        assertTrue(frames.draws.tryReceive().isFailure)
    }

    @Test fun theWholeRequestDeadlineStillCompletesWhenTheNextWindowFrameNeverArrives() = runTest {
        val frames = ControlledFrames()
        val completed = mutableListOf<VideoCaptureOutcome>()
        val request = async { captureVideoFrame({ true }, frames, onComplete = completed::add) }
        frames.copies.receive().complete(VideoCaptureResult.NoData)
        val draw = frames.draws.receive()
        advanceTimeBy(249)
        runCurrent()
        assertFalse("The existing request budget must remain intact", request.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        request.await()
        assertEquals(listOf(VideoCaptureOutcome(VideoCaptureResult.Deadline, 1, VideoCaptureResult.NoData)), completed)
        draw.complete(true)
        runCurrent()
        assertEquals(1, completed.size)
        assertEquals("A delayed frame must not resurrect an expired copy request", 1, frames.copyCount)
    }

    @Test fun aBestEffortRefreshReturnsEachTransientResultWithoutWaitingForAnotherWindowFrame() = runTest {
        for (failure in listOf(VideoCaptureResult.NoData, VideoCaptureResult.Transparent, VideoCaptureResult.NativeTimeout)) {
            val frames = ControlledFrames()
            val completed = mutableListOf<VideoCaptureOutcome>()
            val request = async { captureVideoFrame({ true }, frames, retryTransient = false, onComplete = completed::add) }
            frames.copies.receive().complete(failure)
            request.await()
            assertEquals(listOf(VideoCaptureOutcome(failure, 1, failure)), completed)
            assertEquals("An existing seed avoids the frame/retry wait ($failure)", 0, frames.drawCount)
            assertEquals(1, frames.copyCount)
            assertEquals("Transient refresh results must release the caller immediately", 0L, testScheduler.currentTime)
        }
    }

    private class ControlledFrames : VideoCaptureFrames {
        val copies = Channel<CompletableDeferred<VideoCaptureResult>>(Channel.UNLIMITED)
        val draws = Channel<CompletableDeferred<Boolean>>(Channel.UNLIMITED)
        var copyCount = 0
            private set
        var drawCount = 0
            private set

        override suspend fun copy(): VideoCaptureResult {
            copyCount++
            val result = CompletableDeferred<VideoCaptureResult>()
            copies.send(result)
            return result.await()
        }

        override suspend fun awaitFrame(): Boolean {
            drawCount++
            val result = CompletableDeferred<Boolean>()
            draws.send(result)
            return result.await()
        }
    }
}
