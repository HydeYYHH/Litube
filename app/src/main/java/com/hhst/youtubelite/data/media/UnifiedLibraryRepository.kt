package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.library.data.LibraryRepository
import com.hhst.youtubelite.library.domain.*
import com.hhst.youtubelite.music.domain.*
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

class UnifiedLibraryRepository(private val videos: LibraryRepository,
    private val music: MusicRepository) : LibraryRepository by videos {
    private enum class Source { YouTube, Music }
    private data class Cursor(
        val generation: Long,
        val videos: String?,
        val music: List<String>,
        val failed: Set<Source>,
    )
    private val cursors = LinkedHashMap<String, Cursor>()
    override suspend fun you(): YouPage = coroutineScope {
        val owner = MediaSession.snapshot().generation
        val signedIn = MediaSession.signedIn()
        val songs = async { optional { if (signedIn) music.page(MusicRequest(library = "HISTORY")) else null } }
        val page = videos.you()
        val added = songs.await()
        if (owner != MediaSession.snapshot().generation) throw CancellationException("Account changed")
        page.copy(history = combine(page.history, added.getOrNull()?.historyEntries().orEmpty()),
            historyFailed = page.historyFailed || added.isFailure)
    }
    override suspend fun history(): HistoryPage = read(null)
    override suspend fun historyNext(cursor: String): HistoryPage = read(cursor)

    override suspend fun removeFromHistory(feedbackToken: String): RemovedHistoryEntry? {
        if (!feedbackToken.startsWith(MUSIC_REMOVAL)) return videos.removeFromHistory(feedbackToken)
        if (!MediaSession.signedIn()) throw CancellationException("Account changed")
        music.perform(feedbackToken.removePrefix(MUSIC_REMOVAL))
        return null
    }

    private suspend fun read(key: String?): HistoryPage = coroutineScope {
        if (!MediaSession.signedIn()) return@coroutineScope if (key == null) videos.history() else videos.historyNext(key)
        val owner = MediaSession.snapshot().generation
        val current = key?.let { synchronized(cursors) { cursors[it] } ?: throw CancellationException("History expired") }
        if (current != null && current.generation != owner) throw CancellationException("Account changed")
        val retrying = current?.failed.orEmpty()
        val readVideo = current == null || Source.YouTube in retrying || retrying.isEmpty() && current.videos != null
        val readMusic = current == null || Source.Music in retrying || retrying.isEmpty() && current.music.isNotEmpty()
        val video = if (readVideo) async { optional {
            current?.videos?.let { videos.historyNext(it) } ?: videos.history()
        } } else null
        val songs = if (readMusic) async { optional {
            current?.music?.firstOrNull()?.let { music.next(it) } ?: music.page(MusicRequest(library = "HISTORY"))
        } } else null
        val a = video?.await()
        val b = songs?.await()
        if (owner != MediaSession.snapshot().generation) throw CancellationException("Account changed")
        if (a?.isFailure == true && b?.isFailure == true) throw a.exceptionOrNull()!!
        val failure = buildSet {
            if (a?.isFailure == true) add(Source.YouTube)
            if (b?.isFailure == true) add(Source.Music)
        }
        val page = b?.getOrNull()
        val musicKeys = if (page == null) current?.music.orEmpty() else current?.music.orEmpty().drop(1) +
            listOfNotNull(page.next) + page.sections.mapNotNull { it.next }
        val videoKey = if (a?.isSuccess == true) a.getOrThrow().nextKey else current?.videos
        val next = Cursor(owner, videoKey, musicKeys.distinct(), failure)
        HistoryPage(combine(a?.getOrNull()?.entries.orEmpty(), page?.historyEntries().orEmpty()),
            if (next.videos == null && next.music.isEmpty() && failure.isEmpty()) null else synchronized(cursors) {
                UUID.randomUUID().toString().also { token -> cursors[token] = next
                    while (cursors.size > 64) cursors.remove(cursors.keys.first()) }
            }, sourceRetryPending = failure.isNotEmpty())
    }
    private fun combine(videos: List<HistoryEntry>, music: List<HistoryEntry>): List<HistoryEntry> {
        val byId = music.associateBy { it.videoId }
        return (videos.map { entry -> byId[entry.videoId]?.let(entry::withMusicDetails) ?: entry } + music)
            .distinctBy { it.videoId }
    }
    private fun MusicPage.historyEntries() = sections.flatMap { section -> section.entries.mapNotNull { entry ->
        val id = entry.videoId ?: return@mapNotNull null
        HistoryEntry(id, id, entry.title, entry.artists.joinToString { it.title }, entry.artists.firstOrNull()?.id.orEmpty(),
            entry.artwork, entry.durationSeconds?.let { "%d:%02d".format(it / 60, it % 60) }.orEmpty(),
            section = section.title.ifBlank { "Music" }, music = entry.queueItem()?.music,
            removeToken = entry.historyRemovalKey?.let { MUSIC_REMOVAL + it })
    } }
    private suspend fun <T> optional(read: suspend () -> T): Result<T> = try { Result.success(read()) }
        catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { Result.failure(error) }

    companion object { private const val MUSIC_REMOVAL = "history:music:" }
}
