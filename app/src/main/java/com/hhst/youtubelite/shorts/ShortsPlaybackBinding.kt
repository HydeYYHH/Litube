package com.hhst.youtubelite.shorts

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.shorts.domain.ShortsContent
import com.hhst.youtubelite.shorts.domain.ShortsUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged

internal fun ShortsUiState.playableItemId(rules: KeywordFilterRules): String? {
    val id = currentItemId ?: return null
    if (!rules.active) return id
    val item = (content as? ShortsContent.Ready)?.page?.items?.firstOrNull { it.id == id } ?: return null
    val detail = details[id] ?: return null
    if (rules.blocks(item.title, item.author, item.views, item.likes, item.comments,
            detail.item.title, detail.item.author, detail.description)) return null
    return id
}

/** Start the selected item with the resumed host, independently of its first composition. */
internal suspend fun bindShortsPlayback(
    lifecycle: Lifecycle,
    selectedItems: Flow<String?>,
    opened: () -> Unit,
    selected: (String) -> Unit,
    stopped: () -> Unit,
) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        opened()
        try {
            selectedItems.distinctUntilChanged().collect { it?.let(selected) }
        } finally { stopped() }
    }
}
