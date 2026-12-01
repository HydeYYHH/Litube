package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.music.domain.MusicSection
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import com.liskovsoft.youtubeapi.videoinfo.V2.MusicTrack as CoreTrack
import com.hhst.youtubelite.music.domain.MusicPage as AppPage
import com.hhst.youtubelite.music.domain.MusicTrack as AppTrack
import com.hhst.youtubelite.music.domain.MusicLyrics as AppLyrics

class MediaMusicRepository(private val client: MediaClient,
    session: () -> AccountSession = MediaSession::coreSession) : MusicRepository {
    private val reads = MscCatalogReads(client, session)
    private data class PageHandle(val cursor: MusicCursor, val history: Boolean)

    override suspend fun page(request: MusicRequest): AppPage {
        val isHistory = request.library == "HISTORY" || request.browseId == "FEmusic_history"
        val cacheKey = "music:page:${request.library.orEmpty()}:${request.browseId}:${request.params.orEmpty()}"
        return client.readCached(cacheKey, ttlMs = if (isHistory) 0L else 20_000L) {
            reads.read { _, http, scope ->
                val result = if (request.library != null) scope.music.library(MusicLibrarySection.valueOf(request.library), http)
                else scope.music.browse(request.browseId, request.params, http)
                scope.page(result.requireValue(), history = isHistory)
            }
        }
    }
    override suspend fun next(cursor: String): AppPage = reads.read { _, http, scope ->
        val handle = scope.cursor("music-page", cursor, PageHandle::class.java)
        scope.page(scope.music.next(handle.cursor, http).requireValue(), handle.history)
    }
    override suspend fun filter(key: String): AppPage = reads.read { _, http, scope ->
        scope.page(scope.music.filter(scope.cursor("music-filter", key, MusicFilterHandle::class.java), http).requireValue())
    }
    override suspend fun search(query: String, kind: MusicKind?): AppPage = reads.read { _, http, scope ->
        val filter = when (kind) {
            MusicKind.SONG -> MusicSearchFilter.SONGS
            MusicKind.VIDEO -> MusicSearchFilter.VIDEOS
            MusicKind.ALBUM -> MusicSearchFilter.ALBUMS
            MusicKind.ARTIST -> MusicSearchFilter.ARTISTS
            MusicKind.PLAYLIST -> MusicSearchFilter.PLAYLISTS
            MusicKind.PODCAST -> MusicSearchFilter.PODCASTS
            MusicKind.EPISODE -> MusicSearchFilter.EPISODES
            else -> MusicSearchFilter.ALL
        }
        scope.page(scope.music.search(query, filter, http).requireValue())
    }
    override suspend fun suggestions(query: String): List<String> = reads.read { _, http, scope ->
        scope.music.suggestions(query, http).requireValue()
    }
    override suspend fun track(videoId: String, playlistId: String?): AppTrack =
        client.readCached("music:track:$videoId:${playlistId.orEmpty()}", ttlMs = 20_000L) {
            reads.read { _, http, scope ->
                scope.track(scope.music.details(videoId, playlistId, http).requireValue())
            }
        }
    override suspend fun radio(videoId: String): AppTrack = reads.read { _, http, scope ->
        scope.track(scope.music.radio(videoId, http).requireValue())
    }
    override suspend fun nextQueue(cursor: String): AppTrack = reads.read { _, http, scope ->
        scope.track(scope.music.nextQueue(scope.cursor("music-queue", cursor, MusicCursor::class.java), http).requireValue())
    }
    override suspend fun lyrics(track: String): AppLyrics =
        client.readCached("music:lyrics:$track", ttlMs = 120_000L) {
            reads.read { _, http, scope ->
                val result = scope.music.lyrics(scope.cursor("music-track", track, CoreTrack::class.java), http).requireValue()
                AppLyrics(result.text, result.source, result.lines.map { LyricLine(it.text, it.startMs, it.endMs) })
            }
        }
    override suspend fun related(track: String): AppPage =
        client.readCached("music:related:$track", ttlMs = 30_000L) {
            reads.read { _, http, scope ->
                scope.page(scope.music.related(scope.cursor("music-track", track, CoreTrack::class.java), http).requireValue())
            }
        }
    override suspend fun perform(key: String) {
        reads.write(invalidateKeys = { it.startsWith("music:") && !it.startsWith("music:lyrics:") }) { _, http, scope ->
            scope.music.perform(scope.cursor("music-action", key, MusicAction::class.java), http).requireValue().requireConfirmation()
        }
        LibraryChanges.changed()
    }

    private fun MscCatalogScope.page(value: MusicCatalogPage, history: Boolean = false): AppPage {
        val page = value.page
        val headerArtists = page.header?.artists.orEmpty().mapNotNull { artist ->
            artist.title?.takeIf { it.isNotBlank() }?.let { MusicArtist(it, artist.browseId) }
        }
        fun command(action: MusicAction) = MusicCommand(action.title.orEmpty(), issue("music-action", action)!!, action.selected)
        fun dedupActions(actions: List<MusicAction>): List<MusicCommand> {
            val subscriptionActions = actions.filter { it.isSubscriptionAction }
            val chosenSub = subscriptionActions.firstOrNull { !it.isUnsubscribeAction || subscriptionActions.size == 1 }
            var subKept = false
            return actions.mapNotNull { action ->
                if (!action.isSubscriptionAction) command(action)
                else if (action === chosenSub && !subKept) {
                    subKept = true
                    command(action)
                } else null
            }
        }
        fun continuation(cursor: MusicCursor?) = issue("music-page", cursor?.let { PageHandle(it, history) })
        fun allowed(items: List<MusicItem>) = items.mapNotNull { item ->
            val rawEntry = item.entry()
            val entry = if (rawEntry.videoId != null && rawEntry.artists.isEmpty() && headerArtists.isNotEmpty()) {
                rawEntry.copy(artists = headerArtists)
            } else rawEntry
            if (entry.isBlocked()) null else {
                val actions = music.actions(value, item)
                // Only a unique, owned feedback capability on the history route can remove its row.
                val removal = if (history) actions.singleOrNull { it.historyRemovalCandidate } else null
                entry.copy(commands = dedupActions(actions.filterNot { it === removal }),
                    historyRemovalKey = removal?.let { command(it).key })
            }
        }
        val direct = page.items.dropLast(page.sections.sumOf { it.items.size })
        val primaryShelf = value.primaryShelfIndex
        val sections = buildList {
            if (direct.isNotEmpty()) add(MusicSection("", allowed(direct)))
            value.sections.forEachIndexed { index, section -> add(MusicSection(section.section.title.orEmpty(), allowed(section.section.items),
                if (index == primaryShelf) null else continuation(section.next),
                section.section.more?.let { link -> link.browseId?.let { MusicRequest(it, link.params) } })) }
            if (isEmpty()) add(MusicSection("", emptyList()))
        }
        return AppPage(page.header?.title.orEmpty(), page.header?.subtitle.orEmpty(), page.header?.description.orEmpty(),
            page.header?.thumbnail.orEmpty(), sections, continuation(value.next), music.filters(value).map {
                MusicCommand(it.title.orEmpty(), issue("music-filter", it)!!, it.selected, it.selectionId) },
            dedupActions(music.actions(value)), page.messages.filterNot { KeywordFilters.blocks(it) },
            primaryShelfIndex = primaryShelf?.let { it + if (direct.isNotEmpty()) 1 else 0 },
            headerArtists = headerArtists)
    }
    private fun MscCatalogScope.track(value: CoreTrack): AppTrack = AppTrack(issue("music-track", value)!!,
        value.queue.items.filter { it.available }.mapIndexedNotNull { index, item ->
            item.entry().takeUnless { it.isBlocked() }
                ?.queueItem(item.setVideoId ?: "${value.queue.current?.videoId}:$index:${java.util.UUID.randomUUID()}") },
        value.queue.alternatives.map { it.entry() }.filter { it.available && !it.isBlocked() },
        issue("music-queue", value.next))
}

internal fun MusicItem.entry() = MusicEntry(MusicKind.valueOf(kind.name), title.orEmpty(), videoId, browseId, playlistId, params,
    artists.map { MusicArtist(it.title.orEmpty(), it.browseId) }, album?.let { MusicArtist(it.title.orEmpty(), it.browseId) },
    thumbnail.orEmpty(), subtitle.orEmpty(), durationSeconds, available, explicit, setVideoId)
