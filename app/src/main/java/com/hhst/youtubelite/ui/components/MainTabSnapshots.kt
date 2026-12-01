package com.hhst.youtubelite.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import java.lang.ref.WeakReference

/** Tracks interactive horizontal tab swipes across main-tab Activities without software screen captures. */
internal object MainTabSnapshots {
    private data class Navigation(val source: WeakReference<Activity>, val target: MainTab, val time: Long)
    private var navigation: Navigation? = null

    fun markNavigation(context: Context, target: MainTab) {
        activity(context)?.let { navigation = Navigation(WeakReference(it), target, SystemClock.uptimeMillis()) }
    }

    fun consumeNavigation(context: Context, target: MainTab): Boolean {
        val pending = navigation ?: return false
        navigation = null
        return pending.target == target && pending.source.get() === activity(context) &&
            SystemClock.uptimeMillis() - pending.time < 1_000L
    }

    private fun activity(context: Context): Activity? {
        var owner = context
        while (owner is ContextWrapper && owner !is Activity) owner = owner.baseContext
        return owner as? Activity
    }
}
