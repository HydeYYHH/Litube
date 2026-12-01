package com.hhst.youtubelite.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.hhst.youtubelite.ui.design.AppHapticFeedback
import com.hhst.youtubelite.ui.design.DarkAppPalette
import com.hhst.youtubelite.ui.design.LightAppPalette
import com.hhst.youtubelite.ui.design.LocalAppColors
import com.hhst.youtubelite.ui.design.appPalette

// Specify container roles too: Material defaults otherwise reintroduce purple on dialogs, menus and selected controls.
private val LightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightSurfaceVariant,
    onPrimaryContainer = LightOnSurface,
    secondary = LightSecondary,
    onSecondary = LightOnSecondary,
    secondaryContainer = LightSurfaceVariant,
    onSecondaryContainer = LightOnSurface,
    tertiary = LightSecondary,
    onTertiary = LightOnSecondary,
    tertiaryContainer = LightSurfaceVariant,
    onTertiaryContainer = LightOnSurface,
    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceTint = Color.Transparent,
    surfaceDim = LightSurfaceVariant,
    surfaceBright = LightBackground,
    surfaceContainerLowest = LightBackground,
    surfaceContainerLow = LightSurface,
    surfaceContainer = LightSurfaceVariant,
    surfaceContainerHigh = LightSurface,
    surfaceContainerHighest = LightSurfaceVariant,
    inverseSurface = DarkSurface,
    inverseOnSurface = DarkOnSurface,
    inversePrimary = DarkPrimary,
    outline = LightOutline,
    outlineVariant = LightOutline,
    error = YtRed,
)

private val DarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkSurfaceVariant,
    onPrimaryContainer = DarkOnSurface,
    secondary = DarkSecondary,
    onSecondary = DarkOnSecondary,
    secondaryContainer = DarkSurfaceVariant,
    onSecondaryContainer = DarkOnSurface,
    tertiary = DarkSecondary,
    onTertiary = DarkOnSecondary,
    tertiaryContainer = DarkSurfaceVariant,
    onTertiaryContainer = DarkOnSurface,
    background = DarkBackground,
    onBackground = DarkOnBackground,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceTint = Color.Transparent,
    surfaceDim = DarkBackground,
    surfaceBright = DarkSurfaceVariant,
    surfaceContainerLowest = DarkBackground,
    surfaceContainerLow = Color(0xFF212121),
    surfaceContainer = Color(0xFF212121),
    // M3 dialog/menu fallback; explicit app overlays use AppStyle.Panel.
    surfaceContainerHigh = DarkSurface,
    surfaceContainerHighest = DarkSurfaceVariant,
    inverseSurface = LightSurface,
    inverseOnSurface = LightOnSurface,
    inversePrimary = LightPrimary,
    outline = DarkOutline,
    outlineVariant = DarkOutline,
    error = YtRed,
)

private val GrayColorScheme = DarkColorScheme.copy(
    background = Color(0xFF141414), surface = Color(0xFF1B1B1B),
    surfaceDim = Color(0xFF141414), surfaceBright = Color(0xFF363636),
    surfaceVariant = Color(0xFF303030), surfaceContainerLowest = Color(0xFF101010),
    surfaceContainerLow = Color(0xFF1B1B1B), surfaceContainer = Color(0xFF222222),
    surfaceContainerHigh = Color(0xFF2B2B2B), surfaceContainerHighest = Color(0xFF363636),
)

/** Also used by native windows, so system bars and first frames match Compose. */
internal fun resolveAppColorScheme(context: Context, dark: Boolean, mode: ThemeMode = AppAppearance.mode): ColorScheme =
    when {
        mode == ThemeMode.Dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        mode == ThemeMode.DarkGray || mode == ThemeMode.Dynamic && dark -> GrayColorScheme
        dark -> DarkColorScheme
        else -> LightColorScheme
    }

@Composable
fun AppTheme(
    darkTheme: Boolean = AppAppearance.dark ?: isSystemInDarkTheme(),
    dynamicColor: Boolean = AppAppearance.mode == ThemeMode.Dynamic,
    content: @Composable () -> Unit,
) {
    val mode = if (dynamicColor) ThemeMode.Dynamic else AppAppearance.mode.takeUnless { it == ThemeMode.Dynamic } ?: ThemeMode.System
    val colorScheme = resolveAppColorScheme(LocalContext.current, darkTheme, mode)
    val palette = when (mode) {
        ThemeMode.DarkGray, ThemeMode.Dynamic -> appPalette(colorScheme, darkTheme, mode == ThemeMode.Dynamic)
        else -> if (darkTheme) DarkAppPalette else LightAppPalette
    }

    AppHapticFeedback { MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        shapes = AppStyle.Shapes,
        content = { CompositionLocalProvider(LocalAppColors provides palette, content = content) },
    ) }
}
