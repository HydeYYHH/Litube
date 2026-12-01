package com.hhst.youtubelite.ui

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.LayoutDirection
import com.hhst.youtubelite.R
import com.hhst.youtubelite.downloader.ui.DownloadSheetActivity
import com.hhst.youtubelite.music.MusicPlayerActivity
import com.hhst.youtubelite.navigation.WatchTransition
import com.hhst.youtubelite.ui.design.AppMotion
import com.hhst.youtubelite.ui.components.MainTabs
import com.hhst.youtubelite.ui.design.motionDuration
import com.hhst.youtubelite.ui.design.readMotionScale
import com.hhst.youtubelite.watch.WatchActivity
import kotlin.math.roundToInt

internal object NavigationTransitions {
    // WindowManager loads these resources outside the activity's per-app locale.
    // Select physical directions here so app and system language can differ.
    private fun rtl(activity: Activity) = activity.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
    fun motionEnabled(activity: Activity): Boolean = readMotionScale(activity.contentResolver) > 0f

    fun openAnimation(activity: Activity, intent: Intent): Pair<Int, Int>? {
        if (intent.component?.packageName != activity.packageName) return null
        val className = intent.component?.className
        val sheet = className == DownloadSheetActivity::class.java.name
        val watch = className == WatchActivity::class.java.name
        val musicPlayer = className == MusicPlayerActivity::class.java.name
        val instant = intent.getBooleanExtra(WatchTransition.INSTANT, false)
        val tab = intent.getBooleanExtra(NativeActivity.EXTRA_TAB_NAVIGATION, false)
        return when {
            sheet || instant || intent.getBooleanExtra(MainTabs.EXTRA_INTERACTIVE_TAB, false) || !motionEnabled(activity) -> 0 to 0
            watch || musicPlayer -> if (intent.hasExtra(WatchTransition.ORIGIN)) {
                0 to 0
            } else {
                R.anim.navigation_player_enter to R.anim.navigation_player_hold
            }
            tab -> NativeActivity.tabAnimations(intent.getBooleanExtra(NativeActivity.EXTRA_TAB_BACKWARD, false), rtl(activity))
            rtl(activity) -> R.anim.navigation_detail_enter_rtl to R.anim.navigation_detail_exit_rtl
            else -> R.anim.navigation_detail_enter to R.anim.navigation_detail_exit
        }
    }

    fun openOptions(activity: Activity, intent: Intent, existingOptions: Bundle? = null): Bundle? {
        if (existingOptions != null) return existingOptions
        val pair = openAnimation(activity, intent) ?: return null
        return ActivityOptions.makeCustomAnimation(activity, pair.first, pair.second).toBundle()
    }

    fun applyPageOpenOverride(activity: Activity, intent: Intent) {
        if (Build.VERSION.SDK_INT < 34) return
        val animation = openAnimation(activity, intent) ?: return
        activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, animation.first, animation.second)
    }

    fun pageCloseAnimation(
        activity: Activity,
        isTab: Boolean,
        tabBackwards: Boolean,
        instant: Boolean,
        suppressed: Boolean = false,
    ): Pair<Int, Int>? {
        if (suppressed || activity.isTaskRoot) return null
        if (!motionEnabled(activity) || instant) return 0 to 0
        return if (isTab) {
            NativeActivity.tabAnimations(!tabBackwards, rtl(activity))
        } else if (rtl(activity)) {
            R.anim.navigation_detail_return_rtl to R.anim.navigation_detail_close_rtl
        } else {
            R.anim.navigation_detail_return to R.anim.navigation_detail_close
        }
    }

    /**
     * API 34+ delegates ordinary page back/close transitions to system predictive back
     * by clearing close overrides rather than installing a second app animation.
     */
    fun applyPageCloseOverride(
        activity: Activity,
        instant: Boolean,
        suppressed: Boolean = false,
    ) {
        if (Build.VERSION.SDK_INT < 34) return
        if (instant && !suppressed && !activity.isTaskRoot) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            activity.clearOverrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE)
        }
    }

    @Suppress("DEPRECATION")
    fun finishPage(
        activity: Activity,
        isTab: Boolean,
        tabBackwards: Boolean,
        instant: Boolean,
        suppressed: Boolean = false,
        superFinish: () -> Unit,
    ) {
        val legacyAnimation = if (Build.VERSION.SDK_INT < 34) {
            pageCloseAnimation(activity, isTab, tabBackwards, instant, suppressed)
        } else null
        applyPageCloseOverride(activity, instant, suppressed)
        superFinish()
        if (legacyAnimation != null) {
            activity.overridePendingTransition(legacyAnimation.first, legacyAnimation.second)
        }
    }

    fun clearCloseOverride(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 34) {
            activity.clearOverrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE)
        }
    }

    @Suppress("DEPRECATION")
    fun finishPlayer(
        activity: Activity,
        instantOrMini: Boolean,
        superFinish: () -> Unit,
    ) {
        val anim = if (instantOrMini || !motionEnabled(activity)) {
            0 to 0
        } else {
            R.anim.navigation_player_hold to R.anim.navigation_player_close
        }
        if (Build.VERSION.SDK_INT >= 34) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, anim.first, anim.second)
        }
        superFinish()
        if (Build.VERSION.SDK_INT < 34) {
            activity.overridePendingTransition(anim.first, anim.second)
        }
    }

    @Suppress("DEPRECATION")
    fun finishInstant(activity: Activity, superFinish: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 34) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        superFinish()
        if (Build.VERSION.SDK_INT < 34) {
            activity.overridePendingTransition(0, 0)
        }
    }
}

internal fun appPageTransition(
    forward: Boolean,
    motionScale: Float,
    layoutDirection: LayoutDirection,
): ContentTransform {
    if (motionScale <= 0f) return fadeIn(tween(0)) togetherWith fadeOut(tween(0))
    val sign = if (layoutDirection == LayoutDirection.Rtl) -1 else 1
    val enterMs = motionDuration(AppMotion.WINDOW_MS, motionScale)
    val exitMs = enterMs
    return if (forward) {
        (fadeIn(tween(enterMs, easing = AppMotion.Spatial)) +
            slideInHorizontally(tween(enterMs, easing = AppMotion.Spatial)) { (it * 0.12f * sign).roundToInt() })
            .togetherWith(
                fadeOut(tween(exitMs, easing = AppMotion.Spatial)) +
                    slideOutHorizontally(tween(exitMs, easing = AppMotion.Spatial)) { (-it * 0.04f * sign).roundToInt() },
            )
    } else {
        (fadeIn(tween(enterMs, easing = AppMotion.Spatial)) +
            slideInHorizontally(tween(enterMs, easing = AppMotion.Spatial)) { (-it * 0.04f * sign).roundToInt() })
            .togetherWith(
                fadeOut(tween(exitMs, easing = AppMotion.Spatial)) +
                    slideOutHorizontally(tween(exitMs, easing = AppMotion.Spatial)) { (it * 0.12f * sign).roundToInt() },
            )
    }
}
