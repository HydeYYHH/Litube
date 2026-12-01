package com.hhst.youtubelite.notifications

import android.content.Context
import android.content.Intent
import com.hhst.youtubelite.channel.ChannelActivity
import com.hhst.youtubelite.playlist.PlaylistActivity
import com.hhst.youtubelite.post.PostDetailActivity
import com.hhst.youtubelite.shorts.ShortsActivity
import com.hhst.youtubelite.watch.WatchActivity
import com.liskovsoft.youtubeapi.videoinfo.V2.NoticeDestination

/** Maps declared MSC content to the same native activities used by browsing. */
internal fun NoticeDestination.intent(context: Context): Intent? = when (this) {
    is NoticeDestination.Video -> videoId.takeIf(::notificationVideoId)?.let {
        val start = startSeconds
        if (start != null && start < 0) null else WatchActivity.intent(context, it).apply {
            start?.let { seconds -> putExtra(WatchActivity.EXTRA_START_SECONDS, seconds) }
        }
    }
    is NoticeDestination.Short -> videoId.takeIf(::notificationVideoId)?.let { ShortsActivity.intent(context, startItemId = it) }
    is NoticeDestination.Channel -> channelId.takeIf(::notificationChannelId)?.let { ChannelActivity.intent(context, it) }
    is NoticeDestination.Playlist -> playlistId.takeIf { it.matches(Regex("[A-Za-z0-9_-]{2,200}")) }
        ?.let { PlaylistActivity.intent(context, it) }
    is NoticeDestination.Post -> postId.takeIf { it.matches(Regex("[A-Za-z0-9_-]{6,200}")) }
        ?.takeIf { channelId?.let(::notificationChannelId) != false }
        ?.let { PostDetailActivity.intent(context, channelId.orEmpty(), it) }
}

private fun notificationVideoId(value: String) = value.matches(Regex("[A-Za-z0-9_-]{11}"))
private fun notificationChannelId(value: String) = value.matches(Regex("UC[A-Za-z0-9_-]{22}"))
