package com.hhst.youtubelite.player.surface

import android.app.KeyguardManager
import android.database.ContentObserver
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Observe physical rotation only while the normal watch window can own fullscreen. */
@Composable
internal fun AutoFullscreenRotationEffect(enabled: Boolean, onOrientation: (Int, Boolean, Boolean) -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val callback = rememberUpdatedState(onOrientation)
    DisposableEffect(context, view, lifecycle, enabled) {
        val resolver = context.contentResolver
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        var active = false
        var degrees = OrientationEventListener.ORIENTATION_UNKNOWN
        fun systemRotation() = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        fun publish() = callback.value(degrees, systemRotation(), false)
        val listener = object : OrientationEventListener(context, SensorManager.SENSOR_DELAY_UI) {
            override fun onOrientationChanged(orientation: Int) {
                if (!active) return
                degrees = orientation
                publish()
            }
        }
        val settings = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                if (active) publish()
            }
        }
        fun update() {
            val next = enabled && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                view.hasWindowFocus() && keyguard?.isKeyguardLocked != true
            if (next == active) return
            active = next
            degrees = OrientationEventListener.ORIENTATION_UNKNOWN
            // Drop stale physical direction before a resumed sensor delivers its first event.
            publish()
            if (active) {
                resolver.registerContentObserver(Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false, settings)
                if (listener.canDetectOrientation()) listener.enable()
            } else {
                listener.disable()
                resolver.unregisterContentObserver(settings)
            }
        }
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { update() }
        val events = LifecycleEventObserver { _, _ -> update() }
        view.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        lifecycle.addObserver(events)
        update()
        onDispose {
            active = false
            degrees = OrientationEventListener.ORIENTATION_UNKNOWN
            publish()
            listener.disable()
            resolver.unregisterContentObserver(settings)
            view.viewTreeObserver.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focus)
            lifecycle.removeObserver(events)
        }
    }
}
