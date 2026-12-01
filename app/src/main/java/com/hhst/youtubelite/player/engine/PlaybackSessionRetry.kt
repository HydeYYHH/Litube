package com.hhst.youtubelite.player.engine

import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

/** A startup session change retires the extraction, while the user's current play request survives. */
internal suspend fun <T> retrySessionPreparation(
    current: () -> Boolean,
    prepare: suspend (restarted: Boolean) -> T,
): T {
    suspend fun checkCurrent() {
        coroutineContext.ensureActive()
        if (!current()) throw CancellationException("Playback source changed")
    }
    checkCurrent()
    try {
        return prepare(false)
    } catch (failure: Throwable) {
        if (failure is CancellationException) throw failure
        val causes = generateSequence(failure) { it.cause }.take(8).toList()
        if (causes.any { it is CancellationException }) throw failure
        val retiredSession = causes.any {
            it is IOException && it.message == "SESSION_CHANGED_OR_CANCELLED"
        }
        if (!retiredSession) throw failure
        checkCurrent()
        // One fresh extraction only. A second transition remains an ordinary failure.
        return prepare(true)
    }
}
