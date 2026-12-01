package com.hhst.youtubelite.player.engine

import com.hhst.youtubelite.extractor.Extraction
import com.hhst.youtubelite.extractor.Metadata
import com.hhst.youtubelite.extractor.Stream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class PreparedPlaybackSource<T>(val stream: Stream, val metadata: Metadata, val source: T)

/** Keep extraction settlement and source construction together before returning to the player thread. */
internal suspend fun <T> preparePlaybackSource(
    extraction: Extraction,
    current: () -> Boolean,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    prepare: (Stream, Metadata, Long, Long) -> T,
): PreparedPlaybackSource<T> {
    val started = System.nanoTime()
    return withContext(dispatcher) {
        val operationContext = coroutineContext
        fun checkCurrent() {
            operationContext.ensureActive()
            if (!current()) throw CancellationException("Playback source changed")
        }
        checkCurrent()
        val stream = extraction.stream.await()
        val streamAt = System.nanoTime()
        checkCurrent()
        val metadata = extraction.metadata.await()
        checkCurrent()
        val source = prepare(stream, metadata, (streamAt - started) / 1_000_000,
            (System.nanoTime() - streamAt) / 1_000_000)
        checkCurrent()
        PreparedPlaybackSource(stream, metadata, source)
    }
}
