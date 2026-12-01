package com.hhst.youtubelite.navigation

import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Wait for a real submission from this window, rather than a delayed clock tick. */
internal suspend fun awaitWindowFrame(view: View): Boolean = suspendCancellableCoroutine { continuation ->
    val root = view.rootView
    if (!root.isAttachedToWindow) {
        continuation.resume(false)
        return@suspendCancellableCoroutine
    }
    val observer = root.viewTreeObserver
    if (Build.VERSION.SDK_INT >= 29 && root.isHardwareAccelerated) {
        val committed = Runnable { if (continuation.isActive) continuation.resume(true) }
        observer.registerFrameCommitCallback(committed)
        continuation.invokeOnCancellation {
            if (observer.isAlive) observer.unregisterFrameCommitCallback(committed)
        }
    } else {
        val submitted = Runnable { if (continuation.isActive) continuation.resume(true) }
        var scheduled = false
        lateinit var drawn: ViewTreeObserver.OnDrawListener
        val afterDraw = Runnable {
            if (observer.isAlive) observer.removeOnDrawListener(drawn)
            if (continuation.isActive) root.postOnAnimation(submitted)
        }
        drawn = ViewTreeObserver.OnDrawListener {
            if (!scheduled) {
                scheduled = true
                root.post(afterDraw)
            }
        }
        observer.addOnDrawListener(drawn)
        continuation.invokeOnCancellation {
            if (observer.isAlive) observer.removeOnDrawListener(drawn)
            root.removeCallbacks(afterDraw)
            root.removeCallbacks(submitted)
        }
    }
    root.invalidate()
}
