package com.hhst.youtubelite.content

import com.hhst.youtubelite.channel.domain.ChannelHomeShelf
import com.hhst.youtubelite.channel.domain.ChannelLivePage
import com.hhst.youtubelite.channel.domain.ChannelPage
import com.hhst.youtubelite.channel.domain.ChannelRepository
import com.hhst.youtubelite.channel.domain.ChannelSearchResults
import com.hhst.youtubelite.channel.domain.ChannelShortsPage
import com.hhst.youtubelite.channel.domain.ChannelVideosPage
import com.hhst.youtubelite.explore.data.ExploreRepository
import com.hhst.youtubelite.explore.domain.ExploreCategory
import com.hhst.youtubelite.explore.domain.ExplorePage
import com.hhst.youtubelite.explore.domain.ExploreSection
import com.hhst.youtubelite.library.data.LibraryRepository
import com.hhst.youtubelite.library.domain.HistoryPage
import com.hhst.youtubelite.library.domain.PlaylistCollectionPage
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.playlist.domain.PlaylistAppendPage
import com.hhst.youtubelite.playlist.domain.PlaylistPage
import com.hhst.youtubelite.playlist.domain.PlaylistRepository
import com.hhst.youtubelite.post.domain.ChannelPostsPage
import com.hhst.youtubelite.subscriptions.data.SubscriptionsRepository
import com.hhst.youtubelite.subscriptions.data.SubscriptionsFilter
import com.hhst.youtubelite.subscriptions.domain.ChannelDirectoryPage
import com.hhst.youtubelite.subscriptions.domain.SubscribedChannel
import com.hhst.youtubelite.subscriptions.domain.SubscriptionsPage
import java.util.Collections

class FilteredLibraryRepository(private val source: LibraryRepository) : LibraryRepository by source {
    override suspend fun you() = source.you().let { page ->
        page.copy(history = page.history.filter(KeywordContent::allows), playlists = page.playlists.filter(KeywordContent::allows),
            account = if (KeywordFilters.blocks(page.account.name, page.account.handle)) page.account.copy(name = "", handle = "") else page.account)
    }
    override suspend fun history() = historyPages(source.history())
    override suspend fun historyNext(cursor: String) = historyPages(source.historyNext(cursor))
    private suspend fun historyPages(page: HistoryPage) = keywordPages(page,
        { page -> page.nextKey.takeUnless { page.sourceRetryPending } }, { it.entries.isNotEmpty() },
        { it.copy(entries = it.entries.filter(KeywordContent::allows)) },
        { a, b -> b.copy(entries = a.entries + b.entries) }, source::historyNext)
    override suspend fun playlists() = playlistPages(source.playlists(), source::playlistsNext)
    override suspend fun playlistsNext(cursor: String) = playlistPages(source.playlistsNext(cursor), source::playlistsNext)
}

class FilteredPlaylistRepository(private val source: PlaylistRepository) : PlaylistRepository by source {
    override suspend fun playlist(id: String): PlaylistPage? {
        val page = source.playlist(id) ?: return null
        if (!KeywordContent.allows(page.summary) || KeywordFilters.blocks(page.description)) throw KeywordFilteredContentException()
        return keywordPages(page, { it.nextKey }, { it.entries.isNotEmpty() },
            { it.copy(entries = it.entries.filter(KeywordContent::allows)) },
            { a, b -> a.copy(entries = a.entries + b.entries, nextKey = b.nextKey) }, { cursor ->
                source.playlistNext(id, cursor)?.let { page.copy(entries = it.entries, nextKey = it.nextKey) }
                    ?: page.copy(entries = emptyList(), nextKey = null)
            })
    }
    override suspend fun playlistNext(id: String, cursor: String): PlaylistAppendPage? {
        val page = source.playlistNext(id, cursor) ?: return null
        return keywordPages(page, { it.nextKey }, { it.entries.isNotEmpty() },
            { it.copy(entries = it.entries.filter(KeywordContent::allows)) },
            { a, b -> a.copy(entries = a.entries + b.entries, nextKey = b.nextKey) },
            { source.playlistNext(id, it) ?: PlaylistAppendPage(emptyList(), null) })
    }
}

class FilteredSubscriptionsRepository(private val source: SubscriptionsRepository) : SubscriptionsRepository by source {
    override suspend fun subscriptions(filter: SubscriptionsFilter, continuation: String?) =
        pages(source.subscriptions(filter, continuation)) { source.subscriptions(filter, it) }
    override suspend fun channelSubscriptions(channel: SubscribedChannel, filter: SubscriptionsFilter, continuation: String?): SubscriptionsPage {
        if (!KeywordContent.allows(channel)) throw KeywordFilteredContentException()
        return pages(source.channelSubscriptions(channel, filter, continuation)) { source.channelSubscriptions(channel, filter, it) }
    }
    override suspend fun subscribedChannels() = source.subscribedChannels().filter(KeywordContent::allows)
    override suspend fun subscribedChannelsPage(cursor: String?): ChannelDirectoryPage = keywordPages(source.subscribedChannelsPage(cursor),
        { page -> page.nextKey.takeUnless { page.sourceRetryPending } },
        { it.channels.isNotEmpty() }, { it.copy(channels = it.channels.filter(KeywordContent::allows)) },
        { a, b -> b.copy(channels = a.channels + b.channels) }, source::subscribedChannelsPage)
    private suspend fun pages(page: SubscriptionsPage, load: suspend (String) -> SubscriptionsPage) = keywordPages(page,
        { it.nextKey }, { it.items.isNotEmpty() },
        { it.copy(items = it.items.filter(KeywordContent::allows), channels = it.channels.filter(KeywordContent::allows)) },
        { a, b -> a.copy(items = a.items + b.items, channels = (a.channels + b.channels).distinctBy { it.channelId }, nextKey = b.nextKey) }, load)
}

class FilteredExploreRepository(private val source: ExploreRepository) : ExploreRepository by source {
    override suspend fun explore(category: ExploreCategory) = pages(source.explore(category), category)
    override suspend fun exploreNext(category: ExploreCategory, key: String) = pages(source.exploreNext(category, key), category)
    override suspend fun exploreShelf(category: ExploreCategory, key: String): ExploreSection = keywordPages(source.exploreShelf(category, key),
        { it.nextKey }, { it.videos.isNotEmpty() || it.playlists.isNotEmpty() }, ::section,
        { a, b -> a.copy(videos = a.videos + b.videos, playlists = a.playlists + b.playlists, nextKey = b.nextKey) },
        { source.exploreShelf(category, it) })
    private fun section(value: ExploreSection) = if (KeywordFilters.blocks(value.title)) value.copy(title = null, videos = emptyList(), playlists = emptyList())
        else value.copy(videos = value.videos.filter(KeywordContent::allows), playlists = value.playlists.filter(KeywordContent::allows))
    private suspend fun pages(page: ExplorePage, category: ExploreCategory) = keywordPages(page, { it.nextKey },
        { it.videos.isNotEmpty() || it.playlists.isNotEmpty() || it.sections.any { section -> section.videos.isNotEmpty() || section.playlists.isNotEmpty() } },
        { it.copy(videos = it.videos.filter(KeywordContent::allows), playlists = it.playlists.filter(KeywordContent::allows),
            sections = it.sections.filterNot { section -> KeywordFilters.blocks(section.title) }.map(::section)) },
        { a, b -> a.copy(videos = a.videos + b.videos, playlists = a.playlists + b.playlists, sections = a.sections + b.sections, nextKey = b.nextKey) },
        { source.exploreNext(category, it) })
}

class FilteredChannelRepository(private val source: ChannelRepository) : ChannelRepository by source {
    private val profiles = Collections.synchronizedMap(object : LinkedHashMap<String, Pair<String, String>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, String>>?) = size > 128
    })
    override suspend fun channel(channelId: String): ChannelPage {
        val page = source.channel(channelId)
        val profile = page.profile
        if (KeywordFilters.blocks(profile.name, profile.handle, profile.description, profile.fullDescription, profile.subscribers,
                profile.country, profile.joined, profile.videoCount, profile.views, *profile.links.toTypedArray())) throw KeywordFilteredContentException()
        profiles[channelId] = profile.name to profile.handle
        profiles[profile.channelId] = profile.name to profile.handle
        return keywordPages(page, { it.videosNextKey },
            { it.videos.isNotEmpty() || it.playlists.isNotEmpty() || it.homeShelves.any { shelf -> shelf.videos.isNotEmpty() || shelf.playlists.isNotEmpty() } },
            { it.copy(videos = it.videos.filter { video -> !KeywordFilters.blocks(video.title, video.views, video.age, video.duration) },
                playlists = it.playlists.filter(KeywordContent::allows), homeShelves = it.homeShelves.mapNotNull(::shelf)) },
            { a, b -> a.copy(videos = a.videos + b.videos, videosNextKey = b.videosNextKey) }, { cursor ->
                source.videos(channelId, cursor).let { page.copy(videos = it.videos, videosNextKey = it.nextKey, homeShelves = emptyList(), playlists = emptyList()) }
            })
    }
    private fun shelf(value: ChannelHomeShelf) = value.takeUnless { KeywordFilters.blocks(it.title, it.description) }?.let {
        it.copy(videos = it.videos.filter { video -> !KeywordFilters.blocks(video.title, video.views, video.age, video.duration) },
            playlists = it.playlists.filter(KeywordContent::allows))
    }
    private fun checkAuthor(channelId: String) {
        profiles[channelId]?.let { if (KeywordFilters.blocks(it.first, it.second)) throw KeywordFilteredContentException() }
    }
    override suspend fun videos(channelId: String, continuation: String?) = videoPages(source.videos(channelId, continuation), channelId)
    override suspend fun videos(channelId: String, opened: ChannelPage) = videoPages(source.videos(channelId, opened), channelId)
    private suspend fun videoPages(page: ChannelVideosPage, id: String): ChannelVideosPage {
        checkAuthor(id)
        return keywordPages(page, { it.nextKey }, { it.videos.isNotEmpty() },
            { it.copy(videos = it.videos.filter { video -> !KeywordFilters.blocks(video.title, video.views, video.age, video.duration) }) },
            { a, b -> a.copy(videos = a.videos + b.videos, nextKey = b.nextKey) }, { source.videos(id, it) })
    }
    override suspend fun shorts(channelId: String) = shortPages(source.shorts(channelId), channelId)
    override suspend fun shorts(channelId: String, opened: ChannelPage) = shortPages(source.shorts(channelId, opened), channelId)
    override suspend fun shortsNext(channelId: String, cursor: String) = shortPages(source.shortsNext(channelId, cursor), channelId)
    private suspend fun shortPages(page: ChannelShortsPage, id: String): ChannelShortsPage {
        checkAuthor(id)
        return keywordPages(page, { it.nextKey }, { it.shorts.isNotEmpty() },
            { it.copy(shorts = it.shorts.filter { video -> !KeywordFilters.blocks(video.title, video.views) }) },
            { a, b -> a.copy(shorts = a.shorts + b.shorts, nextKey = b.nextKey) }, { source.shortsNext(id, it) })
    }
    override suspend fun live(channelId: String) = livePages(source.live(channelId), channelId)
    override suspend fun live(channelId: String, opened: ChannelPage) = livePages(source.live(channelId, opened), channelId)
    override suspend fun liveNext(channelId: String, cursor: String) = livePages(source.liveNext(channelId, cursor), channelId)
    private suspend fun livePages(page: ChannelLivePage, id: String): ChannelLivePage {
        checkAuthor(id)
        return keywordPages(page, { it.nextKey }, { it.all.isNotEmpty() },
            { it.copy(current = it.current.filter { video -> !KeywordFilters.blocks(video.title, video.views, video.time, video.duration) },
                past = it.past.filter { video -> !KeywordFilters.blocks(video.title, video.views, video.time, video.duration) }) },
            { a, b -> a.copy(current = a.current + b.current, past = a.past + b.past, nextKey = b.nextKey) }, { source.liveNext(id, it) })
    }
    override suspend fun searchVideos(channelId: String, query: String) = searchPages(source.searchVideos(channelId, query), channelId)
    override suspend fun searchVideos(channelId: String, query: String, opened: ChannelPage) = searchPages(source.searchVideos(channelId, query, opened), channelId)
    override suspend fun searchMusic(channelId: String, query: String, opened: ChannelPage?): List<MusicEntry> {
        checkAuthor(channelId)
        return source.searchMusic(channelId, query, opened)
            .filterNot { entry -> KeywordFilters.blocks(entry.title, entry.subtitle, entry.artists.joinToString(", ") { it.title }) }
    }
    override suspend fun searchNext(channelId: String, cursor: String) = searchPages(source.searchNext(channelId, cursor), channelId)
    private suspend fun searchPages(page: ChannelSearchResults, id: String): ChannelSearchResults {
        checkAuthor(id)
        return keywordPages(page, { it.nextKey }, { it.videos.isNotEmpty() || it.playlists.isNotEmpty() || it.music.isNotEmpty() },
            {
                it.copy(
                    videos = it.videos.filter { video -> !KeywordFilters.blocks(video.title, video.views, video.age, video.duration) },
                    playlists = it.playlists.filter(KeywordContent::allows),
                    music = it.music.filterNot { entry -> KeywordFilters.blocks(entry.title, entry.subtitle, entry.artists.joinToString(", ") { a -> a.title }) },
                )
            },
            { a, b ->
                a.copy(
                    videos = a.videos + b.videos,
                    playlists = a.playlists + b.playlists,
                    music = a.music + b.music,
                    nextKey = b.nextKey,
                )
            }, { source.searchNext(id, it) })
    }
    override suspend fun playlists(channelId: String) = playlistPages(source.playlists(channelId)) { source.playlistsNext(channelId, it) }
    override suspend fun playlists(channelId: String, opened: ChannelPage) = playlistPages(source.playlists(channelId, opened)) { source.playlistsNext(channelId, it) }
    override suspend fun playlistsNext(channelId: String, cursor: String) = playlistPages(source.playlistsNext(channelId, cursor)) { source.playlistsNext(channelId, it) }
    override suspend fun posts(channelId: String) = postPages(source.posts(channelId), channelId)
    override suspend fun posts(channelId: String, opened: ChannelPage) = postPages(source.posts(channelId, opened), channelId)
    override suspend fun postsNext(channelId: String, cursor: String) = postPages(source.postsNext(channelId, cursor), channelId)
    private suspend fun postPages(page: ChannelPostsPage, id: String) = keywordPages(page, { it.nextKey }, { it.posts.isNotEmpty() },
        { it.copy(posts = it.posts.filter(KeywordContent::allows)) },
        { a, b -> a.copy(posts = a.posts + b.posts, nextKey = b.nextKey) }, { source.postsNext(id, it) })
}

private suspend fun playlistPages(page: PlaylistCollectionPage, load: suspend (String) -> PlaylistCollectionPage) =
    keywordPages(page, { it.nextKey }, { it.playlists.isNotEmpty() }, { it.copy(playlists = it.playlists.filter(KeywordContent::allows)) },
        { a, b -> a.copy(playlists = a.playlists + b.playlists, nextKey = b.nextKey) }, load)
