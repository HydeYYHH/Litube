package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.channel.domain.*
import com.hhst.youtubelite.channel.domain.ChannelPage as AppChannelPage
import com.hhst.youtubelite.library.domain.PlaylistCollectionPage
import com.hhst.youtubelite.post.domain.ChannelPostsPage
import com.hhst.youtubelite.post.domain.PostRepository
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import kotlinx.coroutines.CancellationException
import com.hhst.youtubelite.music.domain.MusicEntry

class MediaChannelRepository(private val client: MediaClient, private val posts: PostRepository,
    session: () -> AccountSession = MediaSession::coreSession) : ChannelRepository {
    private val reads = MscCatalogReads(client, session)
    private class Landing(val owner: MediaChannelRepository, val scope: MscCatalogScope,
        val requestedId: String, val handle: ChannelHandle) : ChannelReadReference
    private data class Route(val channelId: String, val kind: ChannelTabKind)
    private data class SearchRoute(val channelId: String)
    private data class SearchCursor(val handle: ChannelHandle, val cursor: ChannelSearchCursor)

    override suspend fun channel(channelId: String): AppChannelPage {
        val (handle, videos) = client.readCached("channel:$channelId", ttlMs = 15_000L) {
            reads.read { _, http, scope ->
                val opened = scope.channels.open(channelId, http).requireValue()
                val selected = opened.channel.page.tabs.singleOrNull { it.selected }?.kind
                val inlineVideos = if (selected == ChannelTabKind.VIDEOS) {
                    scope.catalog.channel(opened, ChannelTabKind.VIDEOS, http).requireValue()
                } else null
                opened to inlineVideos
            }
        }
        return reads.bind { scope ->
            val page = handle.channel
            val resolved = page.id!!
            val videosInline = videos != null
            val shelves = page.page.groups.mapNotNull { group ->
                val entries = group.items.filter { it.kind == "video" }.map(MediaItem::channelVideo)
                val playlists = group.items.filter { it.kind == "playlist" }.map(MediaItem::playlistSummary)
                if (entries.isEmpty() && playlists.isEmpty()) null
                else ChannelHomeShelf(group.title.orEmpty(), videos = entries, playlists = playlists)
            }.ifEmpty {
                val entries = page.page.items.filter { it.kind == "video" }.map(MediaItem::channelVideo)
                val playlists = page.page.items.filter { it.kind == "playlist" }.map(MediaItem::playlistSummary)
                if (entries.isEmpty() && playlists.isEmpty()) emptyList()
                else listOf(ChannelHomeShelf("", videos = entries, playlists = playlists))
            }
            scope.retireCursors { route ->
                route is Route && route.channelId in setOf(channelId, resolved) ||
                    route is SearchRoute && route.channelId in setOf(channelId, resolved)
            }
            AppChannelPage(ChannelProfile(resolved, page.title.orEmpty(), page.handle.orEmpty(), page.thumbnail.orEmpty(),
                page.banner, page.subscriberCount.orEmpty(), page.description.orEmpty(), videoCount = page.videoCount.orEmpty(),
                canonicalUrl = "https://www.youtube.com/channel/$resolved", subscribed = page.subscribed),
                videos?.items.orEmpty().filter { it.item.kind == "video" }.map { it.item.channelVideo() },
                page.page.items.filter { it.kind == "playlist" }.map(MediaItem::playlistSummary), shelves,
                videosNextKey = scope.issue(Route(resolved, ChannelTabKind.VIDEOS), videos?.next),
                videosDeferred = ChannelTabKind.VIDEOS in handle.availableTabs && !videosInline,
                playlistsDeferred = ChannelTabKind.PLAYLISTS in handle.availableTabs,
                readReference = Landing(this, scope, channelId, handle))
        }
    }

    override suspend fun playlists(channelId: String): PlaylistCollectionPage = playlistPage(channelId, null, null)
    override suspend fun playlists(channelId: String, opened: AppChannelPage): PlaylistCollectionPage = playlistPage(channelId, opened, null)
    override suspend fun playlistsNext(channelId: String, cursor: String): PlaylistCollectionPage = playlistPage(channelId, null, cursor)
    private suspend fun playlistPage(channelId: String, opened: AppChannelPage?, cursor: String?): PlaylistCollectionPage =
        tab(channelId, ChannelTabKind.PLAYLISTS, opened, cursor) { page, next ->
            PlaylistCollectionPage(page?.items.orEmpty().filter { it.item.kind == "playlist" }.map(PreparedMediaItem::playlistSummary), next)
        }

    override suspend fun videos(channelId: String, continuation: String?): ChannelVideosPage = videoPage(channelId, null, continuation)
    override suspend fun videos(channelId: String, opened: AppChannelPage): ChannelVideosPage = videoPage(channelId, opened, null)
    private suspend fun videoPage(channelId: String, opened: AppChannelPage?, cursor: String?): ChannelVideosPage =
        tab(channelId, ChannelTabKind.VIDEOS, opened, cursor) { page, next ->
            ChannelVideosPage(page?.items.orEmpty().filter { it.item.kind == "video" }.map { it.item.channelVideo() }, next)
        }

    override suspend fun shorts(channelId: String): ChannelShortsPage = shortsPage(channelId, null, null)
    override suspend fun shorts(channelId: String, opened: AppChannelPage): ChannelShortsPage = shortsPage(channelId, opened, null)
    override suspend fun shortsNext(channelId: String, cursor: String): ChannelShortsPage = shortsPage(channelId, null, cursor)
    private suspend fun shortsPage(channelId: String, opened: AppChannelPage?, cursor: String?): ChannelShortsPage =
        tab(channelId, ChannelTabKind.SHORTS, opened, cursor) { page, next ->
            ChannelShortsPage(page?.items.orEmpty().map { it.item }.filter { it.kind in setOf("video", "short") }.mapIndexed { index, item ->
                ChannelShort(item.id, item.title.orEmpty(), item.viewCount.orEmpty(), item.thumbnail.orEmpty(), index, viewMagnitude(item.viewCount))
            }, next)
        }

    override suspend fun live(channelId: String): ChannelLivePage = livePage(channelId, null, null)
    override suspend fun live(channelId: String, opened: AppChannelPage): ChannelLivePage = livePage(channelId, opened, null)
    override suspend fun liveNext(channelId: String, cursor: String): ChannelLivePage = livePage(channelId, null, cursor)
    private suspend fun livePage(channelId: String, opened: AppChannelPage?, cursor: String?): ChannelLivePage =
        tab(channelId, ChannelTabKind.LIVE, opened, cursor) { page, next ->
            val videos = page?.items.orEmpty().map { it.item }.filter { it.kind == "video" }.mapIndexed { index, item ->
                ChannelLiveVideo(item.id, item.title.orEmpty(), item.viewCount.orEmpty(), item.published.orEmpty(), item.duration.orEmpty(),
                    item.thumbnail.orEmpty(), item.live, index, viewMagnitude(item.viewCount))
            }
            ChannelLivePage(videos.filter { it.liveNow }, videos.filterNot { it.liveNow }, next)
        }

    private suspend fun <T> tab(channelId: String, kind: ChannelTabKind, opened: AppChannelPage?, cursor: String?,
        map: (CatalogPage?, String?) -> T): T = reads.read { _, http, scope ->
        val route = Route(channelId, kind)
        val page = if (cursor != null) {
            scope.catalog.next(scope.cursor(route, cursor, CatalogCursor::class.java), http).requireValue()
        } else {
            val handle = handle(channelId, opened, scope, http)
            if (kind !in handle.availableTabs) {
                scope.retireCursors(route)
                return@read map(null, null)
            }
            scope.catalog.channel(handle, kind, http).requireValue()
        }
        if (cursor == null) scope.retireCursors(route)
        map(page, scope.issue(route, page.next))
    }

    private fun handle(channelId: String, opened: AppChannelPage?, scope: MscCatalogScope, http: HttpClient): ChannelHandle {
        val landing = opened?.readReference as? Landing
        if (landing != null) {
            if (landing.owner !== this || landing.scope !== scope ||
                channelId !in setOf(landing.requestedId, landing.handle.channel.id))
                throw CancellationException("Channel session changed")
            return landing.handle
        }
        return scope.channels.open(channelId, http).requireValue()
    }

    override val serverSearch: Boolean get() = true
    override suspend fun searchVideos(channelId: String, query: String): ChannelSearchResults = search(channelId, query, null)
    override suspend fun searchVideos(channelId: String, query: String, opened: AppChannelPage): ChannelSearchResults =
        search(channelId, query, opened)
    private suspend fun search(channelId: String, query: String, opened: AppChannelPage?): ChannelSearchResults = reads.read { _, http, scope ->
        val trimmed = query.trim()
        val handle = handle(channelId, opened, scope, http)
        val page = handle.search(trimmed, http).requireValue()
        scope.retireCursors(SearchRoute(channelId))
        val videos = page.page.items.filter { it.kind in setOf("video", "short") }.map(MediaItem::channelVideo)
        val playlists = page.page.items.filter { it.kind == "playlist" }.map(MediaItem::playlistSummary)
        ChannelSearchResults(
            videos = videos,
            nextKey = scope.issue(SearchRoute(channelId), page.next?.let { SearchCursor(handle, it) }),
            playlists = playlists,
        )
    }

    override suspend fun searchMusic(
        channelId: String,
        query: String,
        opened: AppChannelPage?,
    ): List<MusicEntry> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()
        val resolvedId = opened?.profile?.channelId?.ifBlank { channelId } ?: channelId
        val channelName = opened?.profile?.name.orEmpty().trim()
        val ytmQuery = if (channelName.isNotBlank() && !trimmed.contains(channelName, ignoreCase = true)) {
            "$channelName $trimmed"
        } else trimmed
        return try {
            reads.read { _, http, scope ->
                val musicPage = scope.music.search(ytmQuery, MusicSearchFilter.ALL, http).requireValue()
                (musicPage.page.items + musicPage.sections.flatMap { it.section.items })
                    .map { it.entry() }
                    .filter { entry ->
                        entry.browseId == resolvedId ||
                            entry.artists.any { artist ->
                                artist.id == resolvedId ||
                                    (channelName.isNotBlank() && artist.title.equals(channelName, ignoreCase = true))
                            } ||
                            (channelName.isNotBlank() && entry.subtitle.contains(channelName, ignoreCase = true))
                    }
                    .distinctBy { it.key }
                    .take(15)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun searchNext(channelId: String, cursor: String): ChannelSearchResults = reads.read { _, http, scope ->
        val route = SearchRoute(channelId)
        val issued = scope.cursor(route, cursor, SearchCursor::class.java)
        val page = issued.handle.nextSearch(issued.cursor, http).requireValue()
        ChannelSearchResults(
            videos = page.page.items.filter { it.kind in setOf("video", "short") }.map(MediaItem::channelVideo),
            nextKey = scope.issue(route, page.next?.let { SearchCursor(issued.handle, it) }),
            playlists = page.page.items.filter { it.kind == "playlist" }.map(MediaItem::playlistSummary),
        )
    }

    override suspend fun posts(channelId: String): ChannelPostsPage = posts.channelPosts(channelId)
    override suspend fun posts(channelId: String, opened: AppChannelPage): ChannelPostsPage {
        val reader = posts as? OpenedChannelPostsReader ?: return posts.channelPosts(channelId)
        val handle = reads.read { _, http, scope -> handle(channelId, opened, scope, http) }
        if (ChannelTabKind.POSTS !in handle.availableTabs) return ChannelPostsPage(emptyList())
        return reader.channelPosts(channelId, handle)
    }
    override suspend fun postsNext(channelId: String, cursor: String): ChannelPostsPage = posts.channelPostsNext(channelId, cursor)
}

private fun MediaItem.channelVideo() = ChannelVideo(id, title.orEmpty(), viewCount.orEmpty(), published.orEmpty(),
    duration.orEmpty(), thumbnail.orEmpty(), live)
