package com.hhst.youtubelite.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.hhst.youtubelite.extension.ExtensionManager
import androidx.compose.ui.platform.LocalLayoutDirection
import com.hhst.youtubelite.settings.domain.SettingsPage
import com.hhst.youtubelite.settings.presentation.AdvancedScreen
import com.hhst.youtubelite.settings.presentation.HapticsSettings
import com.hhst.youtubelite.ui.NativeActivity
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.setAppContent
import com.hhst.youtubelite.ui.appPageTransition
import com.hhst.youtubelite.ui.extension.SettingsDataScreen
import org.koin.android.ext.android.inject

class AdvancedActivity : NativeActivity() {
    private val extensionManager: ExtensionManager by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableThemedEdgeToEdge()
        setAppContent {
            var dataScreenOpen by remember { mutableStateOf(false) }
            var preferences by remember { mutableStateOf(extensionManager.allPreferences()) }
            DisposableEffect(extensionManager) {
                val listener: (String) -> Unit = { preferences = extensionManager.allPreferences() }
                extensionManager.addOnChangedListener(listener)
                onDispose { extensionManager.removeOnChangedListener(listener) }
            }
            BackHandler(enabled = dataScreenOpen) { dataScreenOpen = false }
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                val motionScale = LocalMotionScale.current
                val layoutDirection = LocalLayoutDirection.current
                AnimatedContent(
                    targetState = dataScreenOpen,
                    transitionSpec = {
                        appPageTransition(
                            forward = targetState,
                            motionScale = motionScale,
                            layoutDirection = layoutDirection,
                        )
                    },
                    label = "advanced-page",
                ) { showingData ->
                    if (showingData) SettingsDataScreen(onClose = { dataScreenOpen = false }, onReloadPages = { dataScreenOpen = false })
                    else AdvancedScreen(
                        preferences = preferences,
                        onToggle = { key, enabled -> extensionManager.setEnabled(key, enabled) },
                        onOpenGestures = { startActivity(SettingsActivity.intent(this@AdvancedActivity, SettingsPage.Gestures)) },
                        onBack = { finish() },
                        onOpenData = { dataScreenOpen = true },
                        haptics = remember {
                            HapticsSettings(extensionManager.hapticStrength()) { extensionManager.setHapticStrength(it) }
                        },
                    )
                }
            }
        }
    }

    companion object {
        fun intent(context: Context) = Intent(context, AdvancedActivity::class.java)
    }
}
