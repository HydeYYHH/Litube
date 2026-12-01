package com.hhst.youtubelite.navigation

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal enum class VideoCaptureResult {
    Ready, NoData, Transparent, NativeTimeout, InvalidGeometry, InvalidSurface,
    Unavailable, WindowUnavailable, ScopeChanged, Deadline, Cancelled, NativePending,
}

internal data class VideoCaptureOutcome(
    val result: VideoCaptureResult,
    val attempts: Int,
    val lastAttempt: VideoCaptureResult?,
)

internal interface VideoCaptureFrames {
    suspend fun copy(): VideoCaptureResult
    suspend fun awaitFrame(): Boolean
}

/** Only transient native-buffer failures retry, and only after this source window draws. */
internal suspend fun captureVideoFrame(
    isCurrent: () -> Boolean,
    frames: VideoCaptureFrames,
    retryTransient: Boolean = true,
    onComplete: (VideoCaptureOutcome) -> Unit,
) {
    var attempts = 0
    var lastAttempt: VideoCaptureResult? = null
    var result = VideoCaptureResult.Cancelled
    try {
        result = withTimeoutOrNull(250) {
            while (isCurrent()) {
                attempts++
                val copied = frames.copy().also { lastAttempt = it }
                if (!isCurrent()) return@withTimeoutOrNull VideoCaptureResult.ScopeChanged
                when (copied) {
                    VideoCaptureResult.NoData, VideoCaptureResult.Transparent, VideoCaptureResult.NativeTimeout -> {
                        if (!retryTransient) return@withTimeoutOrNull copied
                        if (!frames.awaitFrame()) return@withTimeoutOrNull VideoCaptureResult.WindowUnavailable
                    }
                    else -> return@withTimeoutOrNull copied
                }
            }
            VideoCaptureResult.ScopeChanged
        } ?: VideoCaptureResult.Deadline
    } finally {
        // Superseded/cancelled requests must release their caller too, exactly once.
        onComplete(VideoCaptureOutcome(result, attempts, lastAttempt))
    }
}

/** A single bitmap and at most one native PixelCopy are owned by each request. */
internal class SurfaceVideoCapture(private val surface: SurfaceView?) : VideoCaptureFrames {
    private val handler = Handler(Looper.getMainLooper())
    private var image: Bitmap? = null
    private var inFlight = false
    val hasInFlight: Boolean get() = inFlight
    private var closed = false
    var nativeStatus: Int? = null
        private set

    override suspend fun copy(): VideoCaptureResult {
        val source = surface ?: return VideoCaptureResult.InvalidSurface
        if (!source.holder.surface.isValid) return VideoCaptureResult.InvalidSurface
        if (source.width <= 0 || source.height <= 0) return VideoCaptureResult.InvalidGeometry
        val bitmap = image ?: run {
            val scale = minOf(1f, 1280f / maxOf(source.width, source.height))
            Bitmap.createBitmap((source.width * scale).toInt().coerceAtLeast(1),
                (source.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { image = it }
        }
        return suspendCancellableCoroutine { continuation ->
            inFlight = true
            try {
                PixelCopy.request(source, bitmap, { status ->
                    inFlight = false
                    nativeStatus = status
                    if (closed || !continuation.isActive) {
                        recycle()
                    } else {
                        continuation.resume(when (status) {
                            PixelCopy.SUCCESS -> if (bitmap.getPixel(bitmap.width / 2, bitmap.height / 2) ushr 24 != 0)
                                VideoCaptureResult.Ready else VideoCaptureResult.Transparent
                            PixelCopy.ERROR_SOURCE_NO_DATA -> VideoCaptureResult.NoData
                            PixelCopy.ERROR_TIMEOUT -> VideoCaptureResult.NativeTimeout
                            else -> VideoCaptureResult.Unavailable
                        })
                    }
                }, handler)
            } catch (_: IllegalArgumentException) {
                inFlight = false
                continuation.resume(VideoCaptureResult.Unavailable)
            }
        }
    }

    override suspend fun awaitFrame(): Boolean = surface?.let { awaitWindowFrame(it) } ?: false

    fun takeImage(): Bitmap? = image.also { image = null }

    fun close() {
        closed = true
        // PixelCopy may still own the bitmap when the deadline or cancellation wins.
        if (!inFlight) recycle()
    }

    private fun recycle() {
        image?.recycle()
        image = null
    }
}
