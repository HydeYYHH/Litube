package com.hhst.youtubelite.player.engine

import java.io.IOException
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlaybackSessionRetryTest {
    @Test fun unchangedSessionOnlyPreparesOnce(): Unit = runBlocking {
        val calls = mutableListOf<Boolean>()
        val prepared = retrySessionPreparation({ true }) { restarted -> calls += restarted; "ready" }
        assertEquals("ready", prepared)
        assertEquals(listOf(false), calls)
    }

    @Test fun wrappedRetiredSessionGetsOneNewExtraction(): Unit = runBlocking {
        val calls = mutableListOf<Boolean>()
        val prepared = retrySessionPreparation({ true }) { restarted ->
            calls += restarted
            if (!restarted) throw ExecutionException(IOException("SESSION_CHANGED_OR_CANCELLED"))
            "new-account-context"
        }
        assertEquals("new-account-context", prepared)
        assertEquals(listOf(false, true), calls)
    }

    @Test fun aSecondTransitionIsNotAnUnboundedRetryLoop(): Unit = runBlocking {
        val calls = mutableListOf<Boolean>()
        val second = IOException("SESSION_CHANGED_OR_CANCELLED")
        try {
            retrySessionPreparation<Unit>({ true }) { restarted ->
                calls += restarted
                if (restarted) throw second
                throw IOException("SESSION_CHANGED_OR_CANCELLED")
            }
            fail("Second failure must reach the owner")
        } catch (failure: IOException) { assertSame(second, failure) }
        assertEquals(listOf(false, true), calls)
    }

    @Test fun aReplacedPlayIntentNeverStartsTheNewExtraction(): Unit = runBlocking {
        var current = true
        var calls = 0
        try {
            retrySessionPreparation<Unit>({ current }) {
                calls++
                current = false
                throw IOException("SESSION_CHANGED_OR_CANCELLED")
            }
            fail("A retired owner must cancel")
        } catch (_: CancellationException) { }
        assertEquals(1, calls)
    }

    @Test fun anAlreadyRetiredOwnerDoesNotStartWork(): Unit = runBlocking {
        var calls = 0
        try {
            retrySessionPreparation<Unit>({ false }) { calls++; error("No work may start") }
            fail("A retired owner must cancel")
        } catch (_: CancellationException) { }
        assertEquals(0, calls)
    }

    @Test fun userCancellationIsNeverReinterpretedAsASessionRestart(): Unit = runBlocking {
        val cancelled = CancellationException("cancelled").apply { initCause(IOException("SESSION_CHANGED_OR_CANCELLED")) }
        var calls = 0
        try {
            retrySessionPreparation<Unit>({ true }) { calls++; throw cancelled }
            fail("User cancellation must propagate")
        } catch (failure: CancellationException) { assertSame(cancelled, failure) }
        assertEquals(1, calls)
    }

    @Test fun wrappedCancellationDoesNotRestart(): Unit = runBlocking {
        val wrapped = ExecutionException(CancellationException("cancelled").apply {
            initCause(IOException("SESSION_CHANGED_OR_CANCELLED"))
        })
        var calls = 0
        try {
            retrySessionPreparation<Unit>({ true }) { calls++; throw wrapped }
            fail("Wrapped cancellation must propagate")
        } catch (failure: ExecutionException) { assertSame(wrapped, failure) }
        assertEquals(1, calls)
    }

    @Test fun unrelatedTransportOrApplicationFailuresAreNotRetried(): Unit = runBlocking {
        for (error in listOf(IOException("transport_timeout"), IllegalStateException("SESSION_CHANGED_OR_CANCELLED"))) {
            var calls = 0
            try {
                retrySessionPreparation<Unit>({ true }) { calls++; throw error }
                fail("Unrelated failure must propagate")
            } catch (failure: Exception) { assertSame(error, failure) }
            assertEquals(1, calls)
        }
    }
}
