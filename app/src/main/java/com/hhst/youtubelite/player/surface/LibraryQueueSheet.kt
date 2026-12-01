package com.hhst.youtubelite.player.surface

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hhst.youtubelite.R
import com.hhst.youtubelite.downloader.ui.DownloadEntries
import com.hhst.youtubelite.downloader.ui.DownloadUi
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.player.engine.LoopMode
import com.hhst.youtubelite.player.QueueRepository
import org.koin.compose.koinInject

@Composable
internal fun LibraryQueueSheet(
    onDismiss: () -> Unit,
    onPlay: (String) -> Unit,
    onPlayMusic: (() -> Unit)? = null,
) {
    val queue: QueueRepository = koinInject()
    val player: PlayerViewModel = koinInject()
    val state by queue.state.collectAsStateWithLifecycle()
    val playback by player.uiState.collectAsStateWithLifecycle()
    val owner = state.owner
    val context = LocalContext.current
    PlayerModalSheet(onDismiss = onDismiss, expanded = true) {
        QueueSheet(state.items, currentId = playback.queueEntryId, loopMode = LoopMode.QUEUE_NEXT,
            isPlaying = playback.isPlaying,
            onItem = { entryId ->
                player.onQueueEntry(entryId, preserveMusicPlayer = false)
                val tapped = state.items.firstOrNull { it.entryId == entryId }
                if (player.uiState.value.isMusicPlayer && onPlayMusic != null) onPlayMusic()
                else tapped?.videoId?.let(onPlay)
            },
            onClear = { queue.clear(owner) }, onRemove = { queue.remove(it, owner) },
            onLoop = null, onClose = onDismiss, onMove = queue::move, owner = owner,
            onDownloadAll = { DownloadUi.showBatchConfirm(context, DownloadEntries.queueSnapshot(state.items)) },
            onDownloadItem = { DownloadEntries.single(it)?.let { spec -> DownloadEntries.show(context, spec) } },
            title = stringResource(R.string.queue),
            onClearRecommendations = { queue.clearRecommendations(owner) },
        )
    }
}
