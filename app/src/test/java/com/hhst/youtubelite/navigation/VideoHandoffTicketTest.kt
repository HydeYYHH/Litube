package com.hhst.youtubelite.navigation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VideoHandoffTicketTest {
    @Test fun aFailedRefreshKeepsOnlyThisInteractionsSeedAndTransfersItsOwnership() = runTest {
        val copies = ControlledCopies()
        val published = mutableListOf<Pair<Picture?, VideoCapturePhase?>>()
        val ticket = VideoHandoffTicket(this, { true }, copies::capture, Picture::discard) { image, phase ->
            published.add(image to phase)
        }
        val seed = Picture("this gesture")
        copies.next(VideoCapturePhase.Seed).complete(seed)
        runCurrent()
        assertTrue("A preview must not publish its private picture", published.isEmpty())
        var ready = 0
        ticket.complete({ ready++ }, { error("The media context is still current") })
        val refresh = copies.next(VideoCapturePhase.Refresh)
        assertEquals("Only a refresh with an accepted picture may skip transient retries", listOf(false, true), copies.retainedImageStates)
        assertEquals(0, seed.discards)
        assertTrue("An unfinished refresh must not release the destination", published.isEmpty())
        refresh.complete(null)
        runCurrent()
        assertEquals(1, ready)
        assertEquals(1, published.size)
        assertSame(seed, published.single().first)
        assertEquals(VideoCapturePhase.Seed, published.single().second)
        ticket.cancel()
        assertEquals("Finishing the source must not recycle a published picture", 0, seed.discards)
    }

    @Test fun aQuickCommitSerializesTheSeedAndRefreshAndPrefersTheNewPicture() = runTest {
        val copies = ControlledCopies()
        val published = mutableListOf<Picture?>()
        val ticket = VideoHandoffTicket(this, { true }, copies::capture, Picture::discard) { image, _ -> published.add(image) }
        val seedCopy = copies.next(VideoCapturePhase.Seed)
        ticket.complete({}, { error("Unexpected cancellation") })
        runCurrent()
        assertTrue("A quick release must not start a parallel readback", copies.requests.tryReceive().isFailure)
        val seed = Picture("before geometry")
        seedCopy.complete(seed)
        val refresh = copies.next(VideoCapturePhase.Refresh)
        val final = Picture("settled geometry")
        assertEquals(0, seed.discards)
        refresh.complete(final)
        runCurrent()
        assertSame(final, published.single())
        assertEquals(1, seed.discards)
        assertEquals(0, final.discards)
        assertEquals(1, copies.maximumInFlight)
    }

    @Test fun aCancelledGesturesLateCopyCannotSupplyTheNextGesturesPicture() = runTest {
        val oldCopies = ControlledCopies()
        val published = mutableListOf<Picture?>()
        val old = VideoHandoffTicket(this, { true }, oldCopies::capture, Picture::discard) { image, _ -> published.add(image) }
        val lateCopy = oldCopies.next(VideoCapturePhase.Seed)
        old.cancel()
        val nextCopies = ControlledCopies()
        val next = VideoHandoffTicket(this, { true }, nextCopies::capture, Picture::discard) { image, _ -> published.add(image) }
        val current = Picture("new gesture")
        nextCopies.next(VideoCapturePhase.Seed).complete(current)
        next.complete({}, { error("The new gesture remains valid") })
        nextCopies.next(VideoCapturePhase.Refresh).complete(null)
        runCurrent()
        val obsolete = Picture("cancelled gesture")
        lateCopy.complete(obsolete)
        runCurrent()
        assertSame(current, published.single())
        assertEquals("The obsolete native callback must release only its own image", 1, obsolete.discards)
        assertEquals(0, current.discards)
    }

    @Test fun aMediaContextChangeDuringRefreshCancelsCommitAndReleasesBothPrivatePictures() = runTest {
        var current = true
        val copies = ControlledCopies()
        val published = mutableListOf<Picture?>()
        val ticket = VideoHandoffTicket(this, { current }, copies::capture, Picture::discard) { image, _ -> published.add(image) }
        val seed = Picture("old context")
        copies.next(VideoCapturePhase.Seed).complete(seed)
        runCurrent()
        var cancelled = 0
        ticket.complete({ error("A retired media context must not navigate") }, { cancelled++ })
        val pending = copies.next(VideoCapturePhase.Refresh)
        current = false
        val late = Picture("late old context")
        pending.complete(late)
        runCurrent()
        assertEquals(1, cancelled)
        assertTrue(published.isEmpty())
        assertEquals(1, seed.discards)
        assertEquals(1, late.discards)
        ticket.cancel()
        assertEquals("Repeated disposal must not repeat the cancellation callback", 1, cancelled)
        assertEquals(1, seed.discards)
    }

    private class Picture(val name: String) {
        var discards = 0
            private set
        fun discard() { discards++ }
    }

    private class ControlledCopies {
        val requests = Channel<Pair<VideoCapturePhase, CompletableDeferred<Picture?>>>(Channel.UNLIMITED)
        val retainedImageStates = mutableListOf<Boolean>()
        private var inFlight = 0
        var maximumInFlight = 0
            private set

        suspend fun capture(phase: VideoCapturePhase, hasRetainedImage: Boolean): Picture? {
            retainedImageStates.add(hasRetainedImage)
            inFlight++
            maximumInFlight = maxOf(maximumInFlight, inFlight)
            val copy = CompletableDeferred<Picture?>()
            requests.send(phase to copy)
            // Native copy may finish after coroutine cancellation; ownership must remain correct.
            return try {
                suspendCoroutine { continuation ->
                    copy.invokeOnCompletion { continuation.resume(copy.getCompleted()) }
                }
            } finally { inFlight-- }
        }

        suspend fun next(phase: VideoCapturePhase): CompletableDeferred<Picture?> {
            val request = requests.receive()
            assertEquals(phase, request.first)
            return request.second
        }
    }
}
