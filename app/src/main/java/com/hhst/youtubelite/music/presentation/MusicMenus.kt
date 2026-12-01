package com.hhst.youtubelite.music.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hhst.youtubelite.R
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.saves.domain.NewPlaylistDraft
import com.hhst.youtubelite.saves.presentation.*
import com.hhst.youtubelite.ui.MediaActionKind
import com.hhst.youtubelite.ui.design.*

@Composable
fun MusicEntryMenu(
    entry: MusicEntry,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onRadio: () -> Unit,
    onSave: () -> Unit,
    onMedia: (MediaActionKind) -> Unit,
    onBrowse: (MusicRequest) -> Unit,
    onCommand: (MusicCommand) -> Unit,
    artistAvatars: Map<String, String> = emptyMap(),
) {
    val actions = mutableListOf<Pair<MenuSheetItem, () -> Unit>>()
    fun add(icon: AppIcon, text: String, avatarUrl: String? = null, dividerBefore: Boolean = false, run: () -> Unit) {
        actions += MenuSheetItem(icon, text, avatarUrl = avatarUrl, dividerBefore = dividerBefore) to run
    }
    if (entry.videoId != null && entry.available) {
        add(AppIcon.Play, stringResource(R.string.music_play), run = onPlay)
        add(AppIcon.Mix, stringResource(R.string.music_start_radio), run = onRadio)
        add(AppIcon.PlayNext, stringResource(R.string.music_play_next)) { onMedia(MediaActionKind.PlayNext) }
        add(AppIcon.QueueAdd, stringResource(R.string.add_to_queue)) { onMedia(MediaActionKind.Queue) }
        add(AppIcon.Bookmark, stringResource(R.string.save_to_playlist), dividerBefore = true, run = onSave)
        add(AppIcon.Download, stringResource(R.string.download), dividerBefore = true) { onMedia(MediaActionKind.Download) }
        add(AppIcon.Share, stringResource(R.string.share)) { onMedia(MediaActionKind.Share) }
    } else if (entry.videoId != null) {
        add(AppIcon.Share, stringResource(R.string.share)) { onMedia(MediaActionKind.Share) }
    } else if (entry.playlistId != null && entry.commands.isEmpty() && MediaSession.signedIn()) {
        add(AppIcon.Bookmark, stringResource(R.string.music_save_library), run = onSave)
    }
    entry.album?.id?.let { id -> add(AppIcon.Music, stringResource(R.string.music_go_album)) { onBrowse(MusicRequest(id)) } }
    entry.artists.filter { it.id != null }.forEach { artist ->
        add(AppIcon.You, artist.title, avatarUrl = artistAvatars[artist.id]) { onBrowse(MusicRequest(artist.id!!)) }
    }
    filterMusicCommands(entry.commands).forEach { command -> add(if (command.selected) AppIcon.Check else AppIcon.Bookmark, command.title) { onCommand(command) } }
    MenuBottomSheet(actions.map { it.first }, onDismiss = onDismiss,
        onSelect = { index -> onDismiss(); actions[index].second() }, tag = "music-menu", paneTitle = entry.title)
}

@Composable
fun SharedSaveSheets(controller: SaveSheetController) {
    val state by controller.state.collectAsStateWithLifecycle()
    state?.let { sheet ->
        if (sheet.newPlaylist) NewPlaylistSheet(NewPlaylistDraft(sheet.title, sheet.description), controller::dismiss,
            { controller.draftChanged(it.title, it.description) }, controller::submitNewPlaylist, sheet.pending)
        else SaveToPlaylistSheet(emptyList(), controller::dismiss, {}, controller::openNewPlaylist,
            SaveSheetLive(sheet.choices, sheet.choicesFailed, sheet.pending, controller::toggle, controller::retry))
    }
}
