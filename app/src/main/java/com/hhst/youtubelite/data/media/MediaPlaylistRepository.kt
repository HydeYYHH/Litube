package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.playlist.domain.*
import com.hhst.youtubelite.playlist.domain.PlaylistAppendPage as AppAppendPage
import com.hhst.youtubelite.playlist.domain.PlaylistPage as AppPlaylistPage
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MediaPlaylistRepository(private val client: MediaClient, private val local: LocalLibraryStore? = null,
    session: () -> AccountSession = MediaSession::coreSession) : PlaylistRepository {
    private val reads = MscCatalogReads(client, session)
    private data class PlaylistCursor(val key: String)

    // First page only: painting requires just the head, so the page paints immediately and appends from [playlistNext] instead of draining every continuation before first paint.
    override suspend fun playlist(id: String): AppPlaylistPage? {
        if (id.startsWith("local:") || id == "WL" && useDeviceLibrary(local)) return withContext(Dispatchers.IO) {
            local?.playlist(if (id == "WL") LocalLibraryStore.WATCH_LATER else id)
        }
        val first = client.readCached("playlist:$id", ttlMs = 15_000L) {
            reads.read { context, http, _ ->
                loadPlaylistLight(id, context, http = http).requireValue()
            }
        }
        return reads.bind { scope ->
            scope.retireCursors(id)
            if (first.title == null && first.videos.isEmpty()) return@bind null
            playlistPage(id, first.title, first.owner, first.videos, scope.issue(id, first.nextKey?.let(::PlaylistCursor)), first.ownerInfo)
        }
    }

    override suspend fun playlistNext(id: String, cursor: String): AppAppendPage? = reads.read { context, http, scope ->
        val page = loadPlaylist(id, context, scope.cursor(id, cursor, PlaylistCursor::class.java).key, http = http).requireValue()
        AppAppendPage(playlistEntries(page.videos), scope.issue(id, page.nextKey?.let(::PlaylistCursor)))
    }

    /** The loaded count is only stated once enumeration made it the whole truth. */
    internal fun playlistPage(id: String, title: String?, owner: String?, videos: List<PlaylistVideo>,
        nextKey: String?, ownerInfo: AuthorInfo? = null): AppPlaylistPage {
        val entries = playlistEntries(videos)
        val summary = PlaylistSummary(id, title.orEmpty(), ownerInfo?.name ?: owner.orEmpty(), ownerInfo?.channelId.orEmpty(), null,
            entries.firstOrNull()?.artwork.orEmpty(), "", null, ownerAvatar = ownerInfo?.avatar?.select(24, 24)?.url)
        return AppPlaylistPage(summary, "", entries, nextKey)
    }

    private fun playlistEntries(videos: List<PlaylistVideo>) = videos.take(PlaylistLimits.MAX_ENTRIES).mapIndexed { index, it ->
        PlaylistEntry(it.setVideoId ?: "${it.videoId}:$index", it.videoId,
            it.title.orEmpty(), it.author.orEmpty(), "", it.thumbnail.orEmpty(), it.length.orEmpty(), "", "")
    }
}
