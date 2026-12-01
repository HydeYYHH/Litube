package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.R
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MusicLibraryRepository(private val remote: MusicRepository, private val local: LocalLibraryStore,
    private val text: (Int, String) -> String = { _, fallback -> fallback }) : MusicRepository by remote {
    private data class Action(val entry: MusicEntry, val generation: Long, val save: Boolean)
    private val actions = LinkedHashMap<String, Action>()

    override suspend fun page(request: MusicRequest): MusicPage {
        val operation = LibraryOperation(local)
        if (!operation.device) {
            if (request.browseId.startsWith("local:")) throw CancellationException("Library source changed")
            return remote.page(request).also { page ->
                operation.check()
                withContext(Dispatchers.IO) {
                    page.sections.forEach { section ->
                        section.entries.forEach { entry ->
                            if (entry.videoId != null && entry.musicContext) local.rememberMusic(entry)
                        }
                    }
                }
            }
        }
        return when {
            request.browseId == "FEmusic_library_landing" -> deviceLibrary(operation)
            request.browseId.startsWith("local:") -> withContext(Dispatchers.IO) { operation.local {
                val playlist = local.playlist(request.browseId) ?: error("Playlist unavailable")
                MusicPage(playlist.summary.title, description = playlist.description, artwork = playlist.summary.artwork,
                    sections = listOf(MusicSection("", playlist.entries.map { entry -> MusicEntry(
                        entry.music?.kind ?: MusicKind.VIDEO, entry.title, entry.videoId, artwork = entry.artwork,
                        artists = entry.music?.artists.orEmpty(), album = entry.music?.album, subtitle = entry.channel,
                        entryId = entry.id, musicContext = entry.music != null,
                        playlistId = entry.music?.playlistId) })))
            } }
            else -> decorate(operation, { remote.page(request) }) { page ->
                val kind = when {
                    request.browseId.startsWith("UC") -> MusicKind.ARTIST
                    request.browseId.startsWith("MPSP") -> MusicKind.PODCAST
                    request.browseId.startsWith("MPRE") -> MusicKind.ALBUM
                    request.browseId.startsWith("VL") -> MusicKind.PLAYLIST
                    else -> null
                }
                if (kind == null || page.title.isBlank()) page else page.copy(commands = listOf(command(MusicEntry(
                    kind, page.title, browseId = request.browseId, params = request.params,
                    artwork = page.artwork, subtitle = page.subtitle))))
            }
        }
    }
    override suspend fun next(cursor: String) = decorate(LibraryOperation(local), { remote.next(cursor) })
    override suspend fun search(query: String, kind: MusicKind?) = decorate(LibraryOperation(local), { remote.search(query, kind) })
    override suspend fun related(track: String) = decorate(LibraryOperation(local), { remote.related(track) })
    override suspend fun filter(key: String): MusicPage = if (key.startsWith("device-filter:")) {
        val operation = LibraryOperation(local)
        val generation = key.substringAfter(':').substringBefore(':').toLongOrNull()
        if (!operation.device || generation != MediaSession.snapshot().generation) throw CancellationException("Library changed")
        deviceLibrary(operation, key.substringAfterLast(':').takeUnless { it == "ALL" }?.let(MusicKind::valueOf))
    } else decorate(LibraryOperation(local), { remote.filter(key) })

    override suspend fun perform(key: String) {
        val action = synchronized(actions) { actions[key] }
        if (action == null) {
            if (key.startsWith("device-action:")) error("Library command expired")
            remote.perform(key)
            return
        }
        val operation = LibraryOperation(local)
        if (!operation.device || MediaSession.snapshot().generation != action.generation) throw CancellationException("Library changed")
        withContext(Dispatchers.IO) { operation.local {
            val saved = local.savedMusic().any { it.key == action.entry.key }
            if (saved != action.save) local.saveMusic(action.entry, action.save)
        } }
        LibraryChanges.changed()
    }

    private suspend fun decorate(
        operation: LibraryOperation,
        read: suspend () -> MusicPage,
        header: (MusicPage) -> MusicPage = { it },
    ): MusicPage {
        val page = read()
        withContext(Dispatchers.IO) {
            page.sections.forEach { section ->
                section.entries.forEach { entry ->
                    if (entry.videoId != null && entry.musicContext) local.rememberMusic(entry)
                }
            }
        }
        if (!operation.device) return page.also { operation.check() }
        return withContext(Dispatchers.IO) {
            operation.local {
                header(page.copy(sections = page.sections.map { section -> section.copy(entries = section.entries.map { entry ->
                    entry.copy(commands = listOf(command(entry)))
                }) }))
            }
        }
    }
    private fun command(entry: MusicEntry): MusicCommand {
        val saved = local.savedMusic().any { it.key == entry.key }
        val key = synchronized(actions) {
            "device-action:${UUID.randomUUID()}".also {
                actions[it] = Action(entry, MediaSession.snapshot().generation, save = !saved)
                while (actions.size > 2048) actions.remove(actions.keys.first())
            }
        }
        val follow = entry.kind == MusicKind.ARTIST || entry.kind == MusicKind.PODCAST
        val resource = if (follow) {
            if (saved) R.string.unsubscribe else R.string.subscribe
        } else if (saved) R.string.music_remove_library else R.string.music_save_library
        val fallback = if (follow) {
            if (saved) "Unfollow" else "Follow"
        } else if (saved) "Remove from library" else "Save to library"
        return MusicCommand(text(resource, fallback), key, saved)
    }

    private suspend fun deviceLibrary(operation: LibraryOperation, kind: MusicKind? = null): MusicPage = withContext(Dispatchers.IO) {
        operation.local {
            val saved = local.savedMusic()
            val history = local.history().entries.filter { it.music != null }.map { entry -> MusicEntry(entry.music!!.kind,
                entry.title, entry.videoId, artists = entry.music.artists, album = entry.music.album,
                artwork = entry.artwork, subtitle = entry.author) }
            val playlists = local.musicPlaylists().map { MusicEntry(MusicKind.PLAYLIST, it.title,
                browseId = it.id, artwork = it.artwork, subtitle = it.owner) }
            val categories = listOf(MusicKind.PLAYLIST, MusicKind.SONG, MusicKind.VIDEO, MusicKind.ALBUM,
                MusicKind.ARTIST, MusicKind.PODCAST, MusicKind.EPISODE)
            val entries = (playlists + saved).filter { kind == null || it.kind == kind }
            MusicPage(sections = listOf(MusicSection("", entries.map { if (it.browseId?.startsWith("local:") == true) it else it.copy(commands = listOf(command(it))) })) +
                if (kind == null) listOf(MusicSection(text(R.string.download_history, "History"), history)) else emptyList(),
                filters = (listOf<MusicKind?>(null) + categories).map { filter -> MusicCommand(
                    text(when (filter) {
                        MusicKind.PLAYLIST -> R.string.ui_playlists
                        MusicKind.SONG -> R.string.music_songs
                        MusicKind.VIDEO -> R.string.home_music_videos
                        MusicKind.ALBUM -> R.string.music_albums
                        MusicKind.ARTIST -> R.string.music_artists
                        MusicKind.PODCAST -> R.string.music_podcasts
                        MusicKind.EPISODE -> R.string.music_episodes
                        else -> R.string.download_filter_all
                    }, filter?.name?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "All"),
                    "device-filter:${MediaSession.snapshot().generation}:${filter?.name ?: "ALL"}", filter == kind,
                    selectionId = "device-filter:${filter?.name ?: "ALL"}") })
        }
    }
}
