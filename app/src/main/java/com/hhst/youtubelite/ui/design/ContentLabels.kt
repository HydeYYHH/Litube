package com.hhst.youtubelite.ui.design

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.hhst.youtubelite.R
import com.hhst.youtubelite.library.domain.AccountProfile
import com.hhst.youtubelite.playlist.domain.PlaylistSummary
import com.hhst.youtubelite.playlist.domain.SystemPlaylistKind
import com.hhst.youtubelite.saves.domain.SaveChoice
import java.text.NumberFormat

@Composable
fun contentNumber(value: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(value, locale) { NumberFormat.getIntegerInstance(locale).format(value) }
}

@Composable
fun viewCountLabel(display: String, count: Long?): String {
    if (display.isNotBlank()) return display
    val value = count?.takeIf { it >= 0 } ?: return ""
    // Android takes an Int quantity; retain large counts' integer plural periods.
    val quantity = if (value <= Int.MAX_VALUE) value.toInt() else (value % 1_000_000 + 1_000_000).toInt()
    return pluralStringResource(R.plurals.ui_view_count, quantity, contentNumber(value))
}

@Composable
fun PlaylistSummary.titleLabel(): String = when {
    id == "LL" -> stringResource(R.string.ui_liked_videos)
    else -> systemPlaylistTitle(title, systemKind)
}

fun PlaylistSummary.titleLabel(resources: Resources): String = when {
    id == "LL" -> resources.getString(R.string.ui_liked_videos)
    systemKind == SystemPlaylistKind.WatchLater -> resources.getString(R.string.ui_watch_later)
    else -> title
}

@Composable
fun SaveChoice.titleLabel(): String = systemPlaylistTitle(title, systemKind)

@Composable
private fun systemPlaylistTitle(title: String, kind: SystemPlaylistKind?): String = when (kind) {
    SystemPlaylistKind.WatchLater -> stringResource(R.string.ui_watch_later)
    null -> title
}

@Composable
fun PlaylistSummary.ownerLabel(): String = if (local) stringResource(R.string.ui_on_this_device) else owner

@Composable
fun PlaylistSummary.countLabel(): String? = videoCountText?.takeIf(String::isNotBlank)
    ?: videoCount?.takeIf { it >= 0 }?.let { pluralStringResource(R.plurals.ui_video_count, it, contentNumber(it.toLong())) }

@Composable
fun AccountProfile.nameLabel(): String = if (local) stringResource(R.string.ui_on_this_device) else name

@Composable
fun AccountProfile.handleLabel(): String = if (local)
    stringResource(R.string.download_history) + " • " + stringResource(R.string.ui_playlists) else handle
