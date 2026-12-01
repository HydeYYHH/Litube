package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.post.domain.ChannelPostsPage
import com.liskovsoft.youtubeapi.videoinfo.V2.ChannelHandle

internal interface OpenedChannelPostsReader {
    suspend fun channelPosts(channelId: String, opened: ChannelHandle): ChannelPostsPage
}
