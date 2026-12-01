package com.hhst.youtubelite.music

import android.app.Activity
import com.hhst.youtubelite.R
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.domain.isBlocked
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.ui.showMessage
import org.koin.java.KoinJavaComponent.getKoin

fun Activity.openMusic(entry: MusicEntry) {
    if (!entry.available || entry.isBlocked()) { showMessage(getString(R.string.music_unavailable)); return }
    val item = entry.queueItem()
    if (item != null) {
        getKoin().get<PlayerViewModel>().startPlaylist(listOf(item))
        startActivity(MusicPlayerActivity.intent(this))
    } else {
        val browseId = entry.browseId ?: entry.playlistId?.let { "VL$it" } ?: return
        startActivity(MusicActivity.intent(this, browseId, entry.params))
    }
}
