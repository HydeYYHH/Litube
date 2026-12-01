package com.hhst.youtubelite.navigation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class VideoCapturePhase { Seed, Refresh }

/** Owns pictures from one interaction; an unsuccessful refresh cannot borrow an older interaction's frame. */
internal class VideoHandoffTicket<T : Any>(
    private val scope: CoroutineScope,
    private val isCurrent: () -> Boolean,
    private val capture: suspend (VideoCapturePhase, Boolean) -> T?,
    private val discard: (T) -> Unit,
    private val onClosed: () -> Unit = {},
    private val publish: (T?, VideoCapturePhase?) -> Unit,
) {
    private var active = true
    private var image: T? = null
    private var imagePhase: VideoCapturePhase? = null
    private var completing = false
    private var completionJob: Job? = null
    private val seedJob = scope.launch(start = CoroutineStart.UNDISPATCHED) { read(VideoCapturePhase.Seed) }

    private fun current(): Boolean = active && isCurrent()

    private suspend fun read(phase: VideoCapturePhase) {
        if (!current()) return
        val captured = capture(phase, image != null) ?: return
        if (!current()) {
            discard(captured)
            return
        }
        val previous = image
        image = captured
        imagePhase = phase
        if (previous !== captured) previous?.let(discard)
    }

    fun complete(onReady: () -> Unit, onCancelled: () -> Unit) {
        if (completing) return
        completing = true
        if (!current()) {
            cancel()
            onCancelled()
            return
        }
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var delivered = false
            try {
                // Seed and refresh never copy concurrently, even after a quick release.
                seedJob.join()
                if (current()) read(VideoCapturePhase.Refresh)
                if (current()) {
                    val selected = image
                    image = null
                    retire()
                    delivered = true
                    // Ownership moves to the destination; source disposal must not recycle it.
                    publish(selected, imagePhase)
                    onReady()
                }
            } finally {
                if (!delivered) {
                    cancel()
                    onCancelled()
                }
            }
        }
        completionJob = job.takeIf { it.isActive }
    }

    fun cancel() {
        retire()
        seedJob.cancel()
        completionJob?.cancel()
        image?.let(discard)
        image = null
    }

    private fun retire() {
        if (active) {
            active = false
            onClosed()
        }
    }
}
