package com.hhst.youtubelite.watch.presentation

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
class WatchHandoffFrameTest {
    @Test fun anInactiveDestinationDoesNotSpendTheReadbackBudget() = runTest {
        var claim: Long? = null
        val frames = ControlledFrames()
        val reasons = mutableListOf<String>()
        val result = async { awaitHandoffFrame({ claim }, frames, reasons::add) }
        val inactiveFrame = frames.commits.receive()
        advanceTimeBy(2_000)
        runCurrent()
        assertFalse(result.isCompleted)
        assertTrue("Waiting for the destination is not a readback failure", reasons.isEmpty())
        claim = 12L
        inactiveFrame.complete(true)
        frames.copies.receive().complete(HandoffBuffer.Ready)
        frames.commits.receive().complete(true)
        frames.commits.receive().complete(true)
        frames.copies.receive().complete(HandoffBuffer.Ready)
        assertEquals(12L, result.await())
    }

    @Test fun missingBufferKeepsThePictureUntilAReadableBufferAndWindowCommit() = runTest {
        val frames = ControlledFrames()
        val result = async { awaitHandoffFrame({ 7L }, frames) { error("Unexpected fallback: $it") } }
        val first = frames.copies.receive()
        assertFalse("Decoder readiness must not reveal an unread surface", result.isCompleted)
        first.complete(HandoffBuffer.Pending)
        val retryFrame = frames.commits.receive()
        assertFalse(result.isCompleted)
        retryFrame.complete(true)
        frames.copies.receive().complete(HandoffBuffer.Ready)
        val submitted = frames.commits.receive()
        assertFalse("A readable surface must wait for the target window submission", result.isCompleted)
        submitted.complete(true)
        val following = frames.commits.receive()
        assertFalse("Readback must survive a full window frame before reveal", result.isCompleted)
        following.complete(true)
        frames.copies.receive().complete(HandoffBuffer.Ready)
        assertEquals(7L, result.await())
    }

    @Test fun aLateCopyAndCommitCannotConfirmAnEarlierSurfaceClaim() = runTest {
        var claim = 1L
        val frames = ControlledFrames()
        val result = async { awaitHandoffFrame({ claim }, frames) { error("Unexpected fallback: $it") } }
        val oldCopy = frames.copies.receive()
        claim = 2L
        oldCopy.complete(HandoffBuffer.Ready)
        frames.copies.receive().complete(HandoffBuffer.Ready)
        val oldCommit = frames.commits.receive()
        claim = 3L
        oldCommit.complete(true)
        val freshCopy = frames.copies.receive()
        assertFalse("Neither old-claim callback may uncover the destination", result.isCompleted)
        freshCopy.complete(HandoffBuffer.Ready)
        frames.commits.receive().complete(true)
        val following = frames.commits.receive()
        claim = 4L
        following.complete(true)
        frames.copies.receive().complete(HandoffBuffer.Ready)
        frames.commits.receive().complete(true)
        frames.commits.receive().complete(true)
        frames.copies.receive().complete(HandoffBuffer.Ready)
        assertEquals(4L, result.await())
    }

    @Test fun aBufferLostDuringWindowSubmissionCannotRevealTheSurface() = runTest {
        val frames = ControlledFrames()
        val result = async { awaitHandoffFrame({ 9L }, frames) { error("Unexpected fallback: $it") } }
        frames.copies.receive().complete(HandoffBuffer.Ready)
        frames.commits.receive().complete(true)
        frames.commits.receive().complete(true)
        frames.copies.receive().complete(HandoffBuffer.Pending)
        assertFalse("An unchanged decoder claim cannot preserve a discarded buffer", result.isCompleted)
        frames.commits.receive().complete(true)
        frames.copies.receive().complete(HandoffBuffer.Ready)
        frames.commits.receive().complete(true)
        frames.commits.receive().complete(true)
        frames.copies.receive().complete(HandoffBuffer.Ready)
        assertEquals(9L, result.await())
    }

    @Test fun anUnresponsiveReadbackFallsBackToTheCurrentClaimAndCommitWithoutReplayingTheCopy() = runTest {
        val frames = ControlledFrames()
        val reasons = mutableListOf<String>()
        val result = async { awaitHandoffFrame({ 4L }, frames, reasons::add) }
        val outstandingCopy = frames.copies.receive()
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(listOf("copy_timeout"), reasons)
        val fallbackCommit = frames.commits.receive()
        assertFalse("The failure ceiling must not skip a real window submission", result.isCompleted)
        fallbackCommit.complete(true)
        assertFalse("Fallback must preserve the same presentation fence", result.isCompleted)
        frames.commits.receive().complete(true)
        assertEquals(4L, result.await())
        outstandingCopy.complete(HandoffBuffer.Ready)
        runCurrent()
        assertTrue("A late canceled copy must not start another commit", frames.commits.tryReceive().isFailure)
        assertEquals(1, frames.copyCount)
    }

    private class ControlledFrames : HandoffFrames {
        val copies = Channel<CompletableDeferred<HandoffBuffer>>(Channel.UNLIMITED)
        val commits = Channel<CompletableDeferred<Boolean>>(Channel.UNLIMITED)
        var copyCount = 0
            private set
        override suspend fun copyBuffer(): HandoffBuffer {
            copyCount++
            val result = CompletableDeferred<HandoffBuffer>()
            copies.send(result)
            return result.await()
        }
        override suspend fun commitWindow(): Boolean {
            val result = CompletableDeferred<Boolean>()
            commits.send(result)
            return result.await()
        }
    }
}
