package com.hhst.youtubelite.navigation

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.music.MusicPlayerActivity
import com.hhst.youtubelite.ui.design.FloatingWindowInsetsHost
import com.hhst.youtubelite.watch.WatchActivity
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal object WatchTransition {
    const val ORIGIN = "watch_origin"
    const val INSTANT = "navigation_instant"
    private const val MINI_RESTORE = "watch_mini_restore"
    private const val BACKDROP = "watch_backdrop"
    private var backdropVersion = 0L
    private var backdropKeywordRevision = KeywordFilters.state.value.revision
    private val artwork = WeakHashMap<View, LinkedHashMap<String, Rect>>()
    var backdrop: Bitmap? = null
        private set
    /** A direct/notification launch must never inherit another entrance's screenshot. */
    fun backdrop(intent: Intent): Bitmap? = backdrop.takeIf { hasPreparedBackdrop(intent) }

    fun hasPreparedBackdrop(intent: Intent): Boolean = intent.hasExtra(BACKDROP) &&
        intent.getLongExtra(BACKDROP, -1L) == backdropVersion &&
        backdropKeywordRevision == KeywordFilters.state.value.revision
    var miniBounds: Rect? = null
    private var miniEntryBounds: Rect? = null
    private var musicCover: Triple<String, String, Bitmap>? = null

    fun retainMusicCover(videoId: String, artworkUrl: String, image: Bitmap) {
        if (!image.isRecycled) musicCover = Triple(videoId, artworkUrl, image)
    }

    fun musicCover(videoId: String?, artworkUrl: String): Bitmap? = musicCover
        ?.takeIf { it.first == videoId && it.second == artworkUrl && !it.third.isRecycled }
        ?.third

    fun beginMiniEntry(bounds: Rect) {
        miniBounds = null
        miniEntryBounds = bounds
    }

    fun takeMiniEntryBounds(): Rect? = miniEntryBounds.also { miniEntryBounds = null }

    fun settleMiniAt(bounds: Rect) {
        miniEntryBounds = null
        miniBounds = bounds
    }
    private var browseActivity = WeakReference<Activity>(null)
    private var miniDisplay: CompletableDeferred<Unit>? = null

    fun prepareMiniDisplay(): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also {
        miniDisplay?.cancel()
        miniDisplay = it
    }

    fun onMiniReady(activity: Activity) {
        if (browseActivity.get() === activity) miniDisplay?.complete(Unit)
    }

    suspend fun awaitMiniDisplay(ready: CompletableDeferred<Unit>) {
        try {
            ready.await()
            browseActivity.get()?.let { awaitWindowFrame(it.window.decorView) }
        } finally {
            if (miniDisplay === ready) miniDisplay = null
            ready.cancel()
        }
    }

    var capturingBackdrop = false
        private set

    internal fun <T> drawBrowseBackdrop(draw: () -> T): T {
        val previous = capturingBackdrop
        capturingBackdrop = true
        return try { draw() } finally { capturingBackdrop = previous }
    }

    data class VideoFrame(val videoId: String, val image: Bitmap, val source: WeakReference<SurfaceView>,
        val isCurrent: () -> Boolean)
    private var capturedVideoFrame by mutableStateOf<VideoFrame?>(null)
    val videoFrame: VideoFrame? get() = capturedVideoFrame?.takeIf { it.isCurrent() }
    private val videoCaptures = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var videoCaptureJob: Job? = null
    private var videoCaptureTicket: VideoHandoffTicket<VideoFrame>? = null
    private var videoCaptureVersion = 0L
    var videoCaptureDiagnostics: Map<String, Any?> = emptyMap()
        private set

    /** The outgoing mini stays painted after its live SurfaceView is detached. */
    data class MiniRestoreFrame(val frame: VideoFrame, val bounds: Rect, val videoBounds: Rect,
        val source: WeakReference<Activity>)
    private var restoringMini by mutableStateOf<MiniRestoreFrame?>(null)

    fun miniRestoreFrame(activity: Activity): MiniRestoreFrame? = restoringMini
        ?.takeIf { it.source.get() === activity && it.frame.isCurrent() }

    /** The target retains this picture only until its own player window draws. */
    fun miniRestoreFrame(intent: Intent): MiniRestoreFrame? = restoringMini?.takeIf {
        intent.getBooleanExtra(MINI_RESTORE, false) && hasPreparedBackdrop(intent) &&
            it.frame.videoId == intent.getStringExtra(WatchActivity.EXTRA_VIDEO_ID) &&
            it.bounds == origin(intent) && !it.frame.image.isRecycled && it.frame.isCurrent()
    }

    fun clearMiniRestore(activity: Activity) {
        if (restoringMini?.source?.get() !== activity) return
        restoringMini = null
        activity.window.decorView.invalidate()
    }

    fun completeMiniRestore(intent: Intent) {
        miniRestoreFrame(intent)?.source?.get()?.let(::clearMiniRestore)
    }

    fun browseResumed(activity: Activity) {
        browseActivity = WeakReference(activity)
    }

    fun browseMiniBounds(): Rect? = browseActivity.get()?.takeUnless { it.isFinishing || it.isDestroyed }
        ?.let { (it as? FloatingWindowInsetsHost)?.floatingWindowBounds() }

    private fun browseHost(context: Context): Activity? =
        browseActivity.get()?.takeUnless { it.isFinishing || it.isDestroyed }

    /** Restore through the current browse page, preserving its place in the stack. */
    fun restore(context: Context, id: String) =
        restoreTo(context, id) { host -> WatchActivity.intent(host, id) }

    /** Restore the dedicated music player through the current browse page without bouncing via WatchActivity. */
    fun restoreMusic(context: Context, id: String, cover: Bitmap? = null, isCurrent: () -> Boolean = { true }) =
        restoreTo(context, id, cover?.takeUnless { it.isRecycled }?.let {
            VideoFrame(id, it, WeakReference<SurfaceView>(null), isCurrent)
        }) { host ->
            MusicPlayerActivity.intent(host).putExtra(WatchActivity.EXTRA_VIDEO_ID, id)
        }

    private fun restoreTo(context: Context, id: String, artworkFrame: VideoFrame? = null, intentBuilder: (Context) -> Intent) {
        restoringMini?.source?.get()?.let(::clearMiniRestore)
        val activity = browseHost(context)
        val intent = intentBuilder(activity ?: context)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            .putExtra(MINI_RESTORE, true)
        if (activity == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (activity != null) prepare(activity.window.decorView, id, intent) else backdrop = null
        miniBounds?.let { putOrigin(intent, it) }
        if (activity != null) {
            val frame = (artworkFrame?.takeIf { it.isCurrent() } ?: videoFrame)
                ?.takeIf { it.videoId == id && !it.image.isRecycled }
            val surface = frame?.source?.get()?.takeIf {
                it.rootView === activity.window.decorView && it.holder.surface.isValid && it.width > 0 && it.height > 0
            }
            val bounds = miniBounds
            if (frame != null && bounds != null) {
                val videoBounds = if (surface != null) {
                    val position = IntArray(2).also(surface::getLocationInWindow)
                    Rect(position[0].toFloat(), position[1].toFloat(),
                        (position[0] + surface.width).toFloat(), (position[1] + surface.height).toFloat())
                } else {
                    // A quick restore may race the mini's new surface; the last picture still belongs to this playback, so fit it to this dock.
                    val scale = minOf(bounds.width / frame.image.width, bounds.height / frame.image.height)
                    val width = frame.image.width * scale
                    val height = frame.image.height * scale
                    Rect(bounds.center.x - width / 2, bounds.center.y - height / 2,
                        bounds.center.x + width / 2, bounds.center.y + height / 2)
                }
                restoringMini = MiniRestoreFrame(frame, bounds,
                    videoBounds, WeakReference(activity))
                activity.window.decorView.invalidate()
            }
        }
        try {
            (activity ?: context).startActivity(intent,
                ActivityOptions.makeCustomAnimation(activity ?: context, 0, 0).toBundle())
        } catch (error: RuntimeException) {
            activity?.let(::clearMiniRestore)
            throw error
        }
    }

    /** Cover the replacement surface until it has rendered, including paused playback. */
    fun captureVideo(id: String?, surface: SurfaceView?, isCurrent: () -> Boolean = { true },
        frameCurrent: () -> Boolean,
        onReady: (VideoCaptureResult) -> Unit) {
        val version = ++videoCaptureVersion
        val previous = videoCaptureJob
        val previousTicket = videoCaptureTicket
        videoCaptureJob = null
        videoCaptureTicket = null
        previous?.cancel()
        previousTicket?.cancel()
        // A cancellation callback may synchronously start the next navigation.
        if (version != videoCaptureVersion) {
            onReady(VideoCaptureResult.ScopeChanged)
            return
        }
        capturedVideoFrame = capturedVideoFrame?.takeIf {
            it.videoId == id && !it.image.isRecycled && it.isCurrent()
        }
        videoCaptureDiagnostics = emptyMap()
        val started = SystemClock.elapsedRealtime()
        val width = surface?.width ?: 0
        val height = surface?.height ?: 0
        val frames = SurfaceVideoCapture(surface)
        val job = videoCaptures.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                captureVideoFrame({ version == videoCaptureVersion && isCurrent() }, frames) { outcome ->
                    val current = version == videoCaptureVersion && isCurrent()
                    val result = if (!current && outcome.result != VideoCaptureResult.Cancelled)
                        VideoCaptureResult.ScopeChanged else outcome.result
                    if (current && result == VideoCaptureResult.Ready && id != null && surface != null) {
                        frames.takeImage()?.let { capturedVideoFrame = VideoFrame(id, it, WeakReference(surface), frameCurrent) }
                    }
                    val diagnostics = mapOf(
                        "scope" to version, "result" to result.name,
                        "last_attempt" to outcome.lastAttempt?.name, "attempts" to outcome.attempts,
                        "elapsed_ms" to SystemClock.elapsedRealtime() - started,
                        "source_width" to width, "source_height" to height,
                        "surface_valid" to (surface?.holder?.surface?.isValid == true),
                        "native_status" to frames.nativeStatus, "scope_current" to current,
                    )
                    if (version == videoCaptureVersion) videoCaptureDiagnostics = diagnostics
                    AppLog.event(AppLog.Category.PLAYER, "handoff_capture", diagnostics)
                    onReady(result)
                }
            } finally {
                frames.close()
                if (version == videoCaptureVersion) videoCaptureJob = null
            }
        }
        if (version == videoCaptureVersion) videoCaptureJob = job.takeIf { it.isActive }
    }

    /** Begin readback before this interaction changes the source view's geometry, without holding up motion. */
    fun beginVideoHandoff(id: String?, surface: SurfaceView?, isCurrent: () -> Boolean,
        frameCurrent: () -> Boolean, currentClaim: () -> Long?): VideoHandoffTicket<VideoFrame> {
        val version = ++videoCaptureVersion
        val previous = videoCaptureJob
        val previousTicket = videoCaptureTicket
        videoCaptureJob = null
        videoCaptureTicket = null
        previous?.cancel()
        previousTicket?.cancel()
        fun current(): Boolean = version == videoCaptureVersion && isCurrent()
        if (current()) videoCaptureDiagnostics = emptyMap()
        var previousCopy: SurfaceVideoCapture? = null
        val ticket = VideoHandoffTicket(videoCaptures, ::current,
            capture = { phase, hasRetainedImage ->
                val started = SystemClock.elapsedRealtime()
                val width = surface?.width ?: 0
                val height = surface?.height ?: 0
                val claim = currentClaim()
                fun phaseCurrent(): Boolean = current() &&
                    (phase == VideoCapturePhase.Seed || currentClaim() == claim)
                val frames = SurfaceVideoCapture(surface)
                var selected: VideoFrame? = null
                fun record(outcome: VideoCaptureOutcome, nativeStatus: Int?) {
                    val diagnostics = mapOf(
                        "scope" to version, "phase" to phase.name, "result" to outcome.result.name,
                        "last_attempt" to outcome.lastAttempt?.name, "attempts" to outcome.attempts,
                        "elapsed_ms" to SystemClock.elapsedRealtime() - started,
                        "source_width" to width, "source_height" to height,
                        "completed_width" to (surface?.width ?: 0), "completed_height" to (surface?.height ?: 0),
                        "surface_valid" to (surface?.holder?.surface?.isValid == true),
                        "native_status" to nativeStatus, "scope_current" to current(),
                        "claim_changed" to (currentClaim() != claim),
                    )
                    if (version == videoCaptureVersion) videoCaptureDiagnostics = diagnostics
                    AppLog.event(AppLog.Category.PLAYER, "handoff_capture", diagnostics)
                }
                if (previousCopy?.hasInFlight == true) {
                    // A timed-out native request still owns its bitmap until its callback; do not issue a second copy while it is in flight.
                    record(VideoCaptureOutcome(VideoCaptureResult.NativePending, 0, null), previousCopy?.nativeStatus)
                } else {
                    previousCopy = frames
                    try {
                        captureVideoFrame(::phaseCurrent, frames,
                            retryTransient = phase != VideoCapturePhase.Refresh || !hasRetainedImage) { outcome ->
                            if (outcome.result == VideoCaptureResult.Ready && phaseCurrent() &&
                                id != null && surface != null) {
                                frames.takeImage()?.let { selected = VideoFrame(id, it, WeakReference(surface), frameCurrent) }
                            }
                            record(outcome, frames.nativeStatus)
                        }
                    } finally {
                        frames.close()
                    }
                }
                selected
            },
            discard = { it.image.recycle() },
            onClosed = { if (version == videoCaptureVersion) videoCaptureTicket = null },
            publish = { frame, phase ->
                capturedVideoFrame = frame
                videoCaptureDiagnostics = videoCaptureDiagnostics + mapOf(
                    "selected_phase" to phase?.name, "retained_seed" to (phase == VideoCapturePhase.Seed))
                AppLog.event(AppLog.Category.PLAYER, "handoff_capture_publish", videoCaptureDiagnostics)
            })
        if (version == videoCaptureVersion) videoCaptureTicket = ticket else ticket.cancel()
        return ticket
    }

    fun artwork(view: View, id: String, bounds: Rect) {
        if (bounds.width <= 0 || bounds.height <= 0) return
        val entries = artwork.getOrPut(view.rootView) { LinkedHashMap() }
        entries[id] = bounds
        while (entries.size > 128) entries.remove(entries.keys.first())
    }

    fun prepareBackdrop(view: View, intent: Intent) {
        if (hasPreparedBackdrop(intent)) return
        // WatchActivity uses a translucent window so the live underlying Activity remains visible
        // without blocking the main thread on a synchronous software decorView.draw(Canvas) capture.
        backdrop?.takeIf { !it.isRecycled }?.recycle()
        backdrop = null
        backdropKeywordRevision = KeywordFilters.state.value.revision
        intent.putExtra(BACKDROP, ++backdropVersion)
    }

    fun prepare(view: View, id: String, intent: Intent) {
        val bounds = artwork[view.rootView]?.get(id)
        bounds?.let { putOrigin(intent, it) }
        intent.removeExtra(BACKDROP)
        prepareBackdrop(view, intent)
    }

    fun putOrigin(intent: Intent, rect: Rect) {
        intent.putExtra(ORIGIN, floatArrayOf(rect.left, rect.top, rect.right, rect.bottom))
    }

    fun origin(intent: Intent): Rect? = intent.getFloatArrayExtra(ORIGIN)?.takeIf { it.size == 4 }
        ?.takeIf { it.all(Float::isFinite) }
        ?.let { Rect(it[0], it[1], it[2], it[3]) }?.takeIf { it.width > 0 && it.height > 0 }
}
