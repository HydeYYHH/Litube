package com.hhst.youtubelite.channel.data

import com.hhst.youtubelite.channel.domain.ChannelContent
import com.hhst.youtubelite.channel.domain.ChannelPage
import com.hhst.youtubelite.channel.domain.ChannelProfile
import com.hhst.youtubelite.data.media.ContentSource

/** Debug intent names are stable so previews and instrumentation use the same fixtures. */
enum class ChannelScenario(val argument: String) {
    Content("content"), Empty("empty"), Loading("loading"), Error("error");

    fun initialContent(channelId: String = "blender"): ChannelContent = when (this) {
        Content, Loading -> ChannelContent.Loading
        Empty -> ChannelContent.Ready(
            ChannelPage(
                ContentSource.fixtureCatalog?.channelEmptyProfile(channelId)
                    ?: ChannelProfile(channelId = channelId, name = "", handle = "", avatar = "", banner = null, subscribers = "", description = ""),
                emptyList(),
            ),
        )
        Error -> ChannelContent.Failed
    }

    fun loadsContent(): Boolean = this == Content

    companion object { fun parse(value: String?) = entries.firstOrNull { it.argument == value } ?: Content }
}
