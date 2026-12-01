package com.hhst.youtubelite.subscriptions.data

import com.hhst.youtubelite.home.data.FixtureHomeRepository
import com.hhst.youtubelite.home.domain.FeedItem
import com.hhst.youtubelite.subscriptions.domain.*
import java.io.IOException
import kotlinx.coroutines.delay

/** All artwork and metadata are packaged locally. This class has no network dependency. */
class FixtureSubscriptionsRepository(private val scenario: SubscriptionsScenario = SubscriptionsScenario.Content) : SubscriptionsRepository {
    override suspend fun subscriptions(filter: SubscriptionsFilter, continuation: String?): SubscriptionsPage {
        delay(140)
        if (scenario == SubscriptionsScenario.Error || scenario == SubscriptionsScenario.PaginationError && continuation != null) {
            throw IOException("Local error scenario")
        }
        val items = sampleVideos().filter { item ->
            when (filter) {
                SubscriptionsFilter.All -> true
                SubscriptionsFilter.Live -> item.live
                SubscriptionsFilter.Unwatched -> item.progress == null || item.progress < 0.05f
                SubscriptionsFilter.Today -> true
                SubscriptionsFilter.ContinueWatching -> item.progress != null && item.progress in 0.05f..0.95f
                SubscriptionsFilter.Posts -> false
            }
        }
        return SubscriptionsPage(items, channels(), nextKey = if (continuation == null) "fixture-page-2" else null)
    }

    override suspend fun subscribedChannels(): List<SubscribedChannel> {
        delay(140)
        return channels()
    }

    override suspend fun subscribedChannelsPage(cursor: String?): ChannelDirectoryPage {
        delay(140)
        return ChannelDirectoryPage(channels(), null)
    }

    companion object {
        fun sampleVideos(): List<FeedItem.Video> {
            val page = FixtureHomeRepository.samplePage()
            val avatars = channels().associate { it.channelId to it.avatar }
            return page.items.filterIsInstance<FeedItem.Video>().map { video ->
                video.copy(avatar = video.avatar?.takeIf(String::isNotBlank) ?: avatars[video.channelId])
            }
        }

        fun channels() = listOf(
            SubscribedChannel("blender", "Blender", "bunny", "12 videos · New today", hasNewContent = true),
            SubscribedChannel("studio", "Blender Studio", "dream", "8 videos · New this week", hasNewContent = true),
            SubscribedChannel("openmovies", "Open Movies", "sintel", "31 videos"),
        )
    }
}
