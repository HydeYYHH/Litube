package com.hhst.youtubelite.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

enum class ThemeMode(val label: String) {
    System("System"), Light("Light"), Dark("Dark"), DarkGray("Dark gray"), Dynamic("Dynamic colors")
}

object AppAppearance {
    /** Resolved darkness for the Compose theme; null means "follow the system". */
    var dark by mutableStateOf<Boolean?>(null)
        private set
    var mode by mutableStateOf(ThemeMode.System)
        private set
    private val listeners = mutableListOf<() -> Unit>()

    fun update(value: ThemeMode) {
        mode = value
        dark = when (value) {
            ThemeMode.Dark, ThemeMode.DarkGray -> true
            ThemeMode.Light -> false
            ThemeMode.System, ThemeMode.Dynamic -> null
        }
        synchronized(listeners) { listeners.toList() }.forEach { it() }
    }

    /** Registers a non-Compose observer (system bars); returns the unsubscribe handle. */
    fun onChange(listener: () -> Unit): () -> Unit {
        synchronized(listeners) { listeners += listener }
        return { synchronized(listeners) { listeners -= listener } }
    }
}

object AppStyle {
    val Shapes = Shapes(
        extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(12.dp),
        extraLarge = RoundedCornerShape(16.dp),
    )
    val SheetShape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    val MenuShape = RoundedCornerShape(12.dp)
    /** Sheets, dialogs and popup menus share the page's neutral black/white surface; grey containers belong to controls and item states inside these panels. */
    val Panel: Color
        @Composable get() = MaterialTheme.colorScheme.surface
    val SheetPanel: Color
        @Composable get() = if (AppAppearance.mode == ThemeMode.Dynamic) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            Panel
        }
    val TonalContainer: Color
        @Composable get() = if (LocalActionColors.current == null && AppAppearance.mode == ThemeMode.Dynamic) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        }
    val OnTonalContainer: Color
        @Composable get() = if (LocalActionColors.current == null && AppAppearance.mode == ThemeMode.Dynamic) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    val Action: Color
        @Composable get() = LocalActionColors.current?.foreground ?:
            if (AppAppearance.mode == ThemeMode.Dynamic) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    val OnAction: Color
        @Composable get() = LocalActionColors.current?.background ?:
            if (AppAppearance.mode == ThemeMode.Dynamic) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.surface
}

private data class ActionColors(val foreground: Color, val background: Color)
private val LocalActionColors = staticCompositionLocalOf<ActionColors?> { null }

@Composable
fun NeutralControls(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalActionColors provides ActionColors(
        MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.surface,
    ), content = content)
}
