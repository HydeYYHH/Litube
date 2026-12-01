package com.hhst.youtubelite.ui.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import org.koin.core.context.GlobalContext

val LocalHideShorts = staticCompositionLocalOf { false }

@Composable
internal fun rememberHideShorts(): Boolean {
    return rememberContentPreference(PreferenceKeys.ENABLE_HIDE_SHORTS)
}

@Composable
internal fun rememberAutoHideNavigation(): Boolean = rememberContentPreference(PreferenceKeys.AUTO_HIDE_NAVIGATION)

@Composable
internal fun rememberHideRelatedVideos(): Boolean = rememberContentPreference(PreferenceKeys.HIDE_RELATED_VIDEOS)

@Composable
internal fun rememberOnlineSearchSuggestions(): Boolean =
    rememberContentPreference(PreferenceKeys.ONLINE_SEARCH_SUGGESTIONS, default = true)

@Composable
internal fun rememberContentPreference(preference: String, default: Boolean = false): Boolean {
    val manager = remember { GlobalContext.getOrNull()?.getOrNull<ExtensionManager>() }
    var hidden by remember(manager, preference) { mutableStateOf(manager?.isEnabled(preference) ?: default) }
    DisposableEffect(manager, preference) {
        val listener: (String) -> Unit = { key ->
            if (key == preference || key == "*")
                hidden = manager?.isEnabled(preference) ?: default
        }
        manager?.addOnChangedListener(listener)
        listener("*")
        onDispose { manager?.removeOnChangedListener(listener) }
    }
    return hidden
}
