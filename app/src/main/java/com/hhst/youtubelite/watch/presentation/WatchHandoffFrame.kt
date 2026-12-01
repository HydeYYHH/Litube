package com.hhst.youtubelite.watch.presentation

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.navigation.awaitWindowFrame
import java.lang.ref.WeakReference
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal enum class HandoffBuffer { Ready, Pending, Unavailable }

internal interface HandoffFrames {
    suspend fun copyBuffer(): HandoffBuffer
    suspend fun commitWindow(): Boolean
}

/** A decoder callback alone does not establish that its replacement Surface has a queued buffer. */
internal suspend fun awaitHandoffFrame(
    currentClaim: () -> Long?,
    frames: HandoffFrames,
    onFallback: (String) -> Unit,
): Long? {
    var fallbackReason = "copy_timeout"
    var windowUnavailable = false
    suspend fun commit(): Boolean = frames.commitWindow().also { if (!it) windowUnavailable = true }
    // An inactive destination has no frame to verify yet; its visibility wait must not
    // spend the readback failure budget before it can present video.
    while (currentClaim() == null) if (!commit()) return null
    val verified = withTimeoutOrNull(1_000) {
        while (true) {
            val claim = currentClaim()
            if (claim == null) {
                if (!commit()) return@withTimeoutOrNull null
                continue
            }
            val copied = frames.copyBuffer()
            if (claim != currentClaim()) continue
            when (copied) {
                HandoffBuffer.Ready -> {
                    if (!commit()) return@withTimeoutOrNull null
                    if (claim != currentClaim()) continue
                    // Readback and the first submission may share a compositor
                    // cycle. Keep the cover through the following window frame.
                    if (!commit()) return@withTimeoutOrNull null
                    if (claim != currentClaim()) continue
                    // Window visibility/geometry can replace the queued buffer without
                    // changing the decoder claim. Verify the buffer after those commits.
                    val presented = frames.copyBuffer()
                    if (claim != currentClaim()) continue
                    when (presented) {
                        HandoffBuffer.Ready -> return@withTimeoutOrNull claim
                        HandoffBuffer.Pending -> if (!commit()) return@withTimeoutOrNull null
                        HandoffBuffer.Unavailable -> {
                            fallbackReason = "copy_unavailable"
                            return@withTimeoutOrNull null
                        }
                    }
                }
                HandoffBuffer.Pending -> if (!commit()) return@withTimeoutOrNull null
                HandoffBuffer.Unavailable -> {
                    fallbackReason = "copy_unavailable"
                    return@withTimeoutOrNull null
                }
            }
        }
        @Suppress("UNREACHABLE_CODE") null
    }
    if (verified != null) return verified
    if (windowUnavailable) return null
    onFallback(fallbackReason)
    // A broken/unsupported readback must not leave a permanent still picture; this
    // fallback still requires a fresh decoder claim and a real window submission.
    while (true) {
        val claim = currentClaim()
        if (!frames.commitWindow()) return null
        if (claim == null || claim != currentClaim()) continue
        if (!frames.commitWindow()) return null
        if (claim == currentClaim()) return claim
    }
}

@Composable
internal fun rememberSurfaceTransitionFrame(
    videoId: String?,
    frame: Bitmap?,
    surface: SurfaceView?,
    claim: Long?,
    currentClaim: (SurfaceView) -> Long?,
    requireWindowFocus: Boolean = true,
    hold: Boolean = false,
    predecessor: WeakReference<SurfaceView>? = null,
): Bitmap? {
    var confirmed by remember(videoId, frame, surface) { mutableStateOf<Long?>(null) }
    val displayed = rememberWatchTransitionFrame(videoId, frame, !hold && claim != null && claim == confirmed)
    LaunchedEffect(videoId, frame, surface, claim, displayed != null, requireWindowFocus, hold, predecessor) {
        // A readable intermediate buffer cannot cover the surface's final resize.
        if (!hold && displayed != null && surface != null && claim != null) {
            val ready = awaitHandoffFrame({
                val previous = predecessor?.get()
                currentClaim(surface).takeIf {
                    (!requireWindowFocus || surface.hasWindowFocus()) &&
                        (previous == null || previous === surface ||
                            !previous.isShown || previous.windowVisibility != View.VISIBLE)
                }
            }, SurfaceHandoffFrames(surface)) { reason ->
                AppLog.event(AppLog.Category.PLAYER, "handoff_frame_fallback", mapOf("reason" to reason))
            }
            AppLog.event(AppLog.Category.PLAYER, "handoff_frame_ready", mapOf(
                "focused" to surface.hasWindowFocus(), "width" to surface.width, "height" to surface.height,
                "claim" to ready, "current_claim" to currentClaim(surface)))
            confirmed = ready
        }
    }
    return displayed
}

private class SurfaceHandoffFrames(private val surface: SurfaceView) : HandoffFrames {
    private val handler = Handler(Looper.getMainLooper())

    override suspend fun copyBuffer(): HandoffBuffer = suspendCancellableCoroutine { continuation ->
        if (!surface.holder.surface.isValid || surface.width <= 0 || surface.height <= 0) {
            continuation.resume(HandoffBuffer.Unavailable)
            return@suspendCancellableCoroutine
        }
        val buffer = surface.holder.surfaceFrame
        if (buffer.width() <= 0 || buffer.height() <= 0) {
            continuation.resume(HandoffBuffer.Pending)
            return@suspendCancellableCoroutine
        }
        val probe = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            // Verify buffer opacity without allocating a full-resolution video bitmap.
            val onCopied = PixelCopy.OnPixelCopyFinishedListener { result ->
                val readable = result == PixelCopy.SUCCESS &&
                    probe.getPixel(0, 0) ushr 24 != 0
                // PixelCopy owns this bitmap until its callback, including after cancellation.
                probe.recycle()
                if (continuation.isActive) continuation.resume(when (result) {
                    PixelCopy.SUCCESS -> if (readable) HandoffBuffer.Ready else HandoffBuffer.Pending
                    PixelCopy.ERROR_SOURCE_NO_DATA, PixelCopy.ERROR_TIMEOUT -> HandoffBuffer.Pending
                    else -> HandoffBuffer.Unavailable
                })
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val x = buffer.width() / 2
                val y = buffer.height() / 2
                PixelCopy.request(surface, Rect(x, y, x + 1, y + 1), probe, onCopied, handler)
            } else {
                PixelCopy.request(surface, probe, onCopied, handler)
            }
        } catch (_: IllegalArgumentException) {
            probe.recycle()
            continuation.resume(HandoffBuffer.Unavailable)
        }
    }

    override suspend fun commitWindow(): Boolean = awaitWindowFrame(surface)
}
