package com.hhst.youtubelite.ui.design

import androidx.compose.runtime.Composable
import com.hhst.youtubelite.ui.components.MainNavigationBar

enum class BrowseDestination(val label: String) { Home("Home"), Music("Music"), Shorts("Shorts"), Subscriptions("Subscriptions"), You("You") }

@Composable
fun BrowseNavigationBar(tag: String, signedIn: Boolean = false, onSelect: (BrowseDestination) -> Unit) {
    MainNavigationBar(tag, signedIn, null, selected = null) {
        onSelect(BrowseDestination.valueOf(it.name))
    }
}
