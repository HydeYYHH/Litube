package com.hhst.youtubelite.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.ContentRepositories
import kotlinx.coroutines.delay

/**
 * Two consecutive Back presses within [EXIT_WINDOW_MS] when this activity is task root:
 * first shows confirmation, second allows system predictive-back exit.
 */
@Composable
fun RootExitBackHandler(enabled: Boolean) {
    val activity = LocalActivity.current ?: return
    val active = enabled && activity.isTaskRoot && !ContentRepositories.fixtures(activity.intent)
    var armed by remember { mutableStateOf(false) }

    LaunchedEffect(armed, active) {
        if (!active) {
            armed = false
            return@LaunchedEffect
        }
        if (armed) {
            delay(EXIT_WINDOW_MS)
            armed = false
        }
    }

    BackHandler(enabled = active && !armed) {
        armed = true
        activity.showMessage(activity.getString(R.string.press_back_again_to_exit))
    }

    BackHandler(enabled = active && armed && Build.VERSION.SDK_INT < 31) {
        armed = false
        activity.moveTaskToBack(true)
    }
}

private const val EXIT_WINDOW_MS = 2_000L
