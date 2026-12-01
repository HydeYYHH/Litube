package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.playlist.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

class UnifiedPlaylistRepository(private val videos: PlaylistRepository, private val music: MusicRepository,
    private val local: LocalLibraryStore) : PlaylistRepository {
    private data class Context(val generation: Long, val entries: MutableMap<String, MusicEntry>, var next: String?)
    private val pages = LinkedHashMap<String, Context>()

    override suspend fun playlist(id: String): PlaylistPage? = coroutineScope {
        val generation = MediaSession.snapshot().generation
        val musicBrowseId = musicBrowseIdForPlaylist(id)
        val musical = async { musicBrowseId?.let { optional { music.page(MusicRequest(it)) } } }
        val page = videos.playlist(id)
        val source = musical.await()
        if (MediaSession.snapshot().generation != generation) throw CancellationException("Account changed")
        source?.entries.orEmpty().forEach { entry ->
            if (entry.videoId != null && entry.musicContext) local.rememberMusic(entry)
        }
        val context = Context(
            generation,
            source?.entries.orEmpty().mapNotNull { entry -> entry.videoId?.let { it to entry } }.toMap().toMutableMap(),
            source?.next,
        )
        synchronized(pages) {
            pages[id] = context
            while (pages.size > 16) pages.remove(pages.keys.first())
        }
        page?.copy(entries = enrich(id, page.entries, context))
    }

    override suspend fun playlistNext(id: String, cursor: String): PlaylistAppendPage? = coroutineScope {
        val context = synchronized(pages) { pages[id] }
        if (context != null && context.generation != MediaSession.snapshot().generation) throw CancellationException("Account changed")
        val musical = async { context?.next?.let { optional { music.next(it) } } }
        val page = videos.playlistNext(id, cursor)
        musical.await()?.let { next -> context?.let { current ->
            next.entries.forEach { entry ->
                if (entry.videoId != null && entry.musicContext) local.rememberMusic(entry)
                entry.videoId?.let { current.entries[it] = entry }
            }
            current.next = next.next
        } }
        if (context != null && context.generation != MediaSession.snapshot().generation) throw CancellationException("Account changed")
        page?.copy(entries = enrich(id, page.entries, context))
    }

    private fun musicBrowseIdForPlaylist(id: String): String? = when {
        id == "WL" || id.startsWith("local:") -> null
        id.startsWith("VL") || id.startsWith("OLAK") || id.startsWith("RDCLAK") || id.startsWith("MPRE") -> id
        else -> "VL$id"
    }

    private fun enrich(playlistId: String, entries: List<PlaylistEntry>, context: Context?): List<PlaylistEntry> {
        val savedMusicByVideoId = local.savedMusic().mapNotNull { m -> m.videoId?.let { it to m } }.toMap()
        val historyMusicByVideoId = local.history().entries.mapNotNull { h -> h.music?.let { h.videoId to it } }.toMap()
        val normalizedPlaylistId = playlistId.removePrefix("VL").takeIf { it.isNotBlank() && it != "WL" && !it.startsWith("local:") }
        val nativeMusicPlaylist = isMusicNativePlaylist(playlistId)
        return entries.map { entry ->
            if (entry.music != null) return@map entry
            val known = local.knownMusic(entry.videoId)?.music
                ?: savedMusicByVideoId[entry.videoId]?.queueItem()?.music
                ?: historyMusicByVideoId[entry.videoId]
            val musical = context?.entries?.get(entry.videoId)
                ?.takeIf { it.kind in setOf(MusicKind.SONG, MusicKind.VIDEO, MusicKind.EPISODE) }
                ?.queueItem()?.music
            val inferred = if (known == null && musical == null &&
                (nativeMusicPlaylist || isTopicChannel(entry.channel) || isMusicArtworkUrl(entry.artwork))
            ) {
                val artistName = entry.channel.trim().removeSuffix(" - Topic").removeSuffix("- Topic").trim()
                val artists = if (artistName.isNotBlank()) {
                    listOf(MusicArtist(artistName, entry.channelId.takeIf { it.isNotBlank() }))
                } else emptyList()
                MusicMetadata(
                    kind = MusicKind.SONG,
                    artists = artists,
                    playlistId = normalizedPlaylistId,
                )
            } else null
            entry.copy(music = known ?: musical ?: inferred)
        }
    }

    private fun isMusicNativePlaylist(id: String): Boolean {
        val clean = id.removePrefix("VL")
        return clean == "LM" ||
            clean.startsWith("OLAK5uy_") ||
            clean.startsWith("RDCLAK5uy_") ||
            clean.startsWith("RDAMVM") ||
            clean.startsWith("RDAMPL")
    }

    private fun isTopicChannel(channel: String): Boolean =
        channel.trim().endsWith(" - Topic", ignoreCase = true)

    private fun isMusicArtworkUrl(url: String): Boolean =
        url.contains("lh3.googleusercontent.com", ignoreCase = true) ||
            url.contains("music.youtube.com", ignoreCase = true)

    private suspend fun <T> optional(read: suspend () -> T): T? = try { read() }
        catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
}
