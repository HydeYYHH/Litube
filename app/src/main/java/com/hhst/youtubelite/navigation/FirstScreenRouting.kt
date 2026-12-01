package com.hhst.youtubelite.navigation

import android.content.Intent
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.ui.NativeActivity

/** A preference applies to a new launcher task, never a content or restoration intent. */
object FirstScreenRouting {
    fun isFreshLauncher(intent: Intent, restored: Boolean, taskRoot: Boolean): Boolean =
        !restored && taskRoot && intent.action == Intent.ACTION_MAIN &&
            intent.hasCategory(Intent.CATEGORY_LAUNCHER) && intent.data == null && intent.type == null &&
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 &&
            !intent.getBooleanExtra(NativeActivity.EXTRA_TAB_NAVIGATION, false) &&
            !intent.getBooleanExtra(HomeActivity.EXTRA_DEFER_HOME, false) &&
            !intent.hasExtra(Intent.EXTRA_TEXT) && !intent.hasExtra(Intent.EXTRA_STREAM)
}
