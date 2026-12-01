package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.subscriptions.data.SubscriptionsRepository
import com.hhst.youtubelite.subscriptions.domain.*
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

class UnifiedSubscriptionsRepository(private val videos: SubscriptionsRepository,
    private val music: MusicRepository) : SubscriptionsRepository by videos {
    private enum class Source { YouTube, Artists, Podcasts }
    private data class Cursor(
        val generation: Long,
        val videos: String?,
        val artists: List<String>,
        val podcasts: List<String>,
        val failed: Set<Source>,
    )
    private val cursors = LinkedHashMap<String, Cursor>()
    override suspend fun subscribedChannels() = subscribedChannelsPage().channels
    override suspend fun subscribedChannelsPage(cursor: String?): ChannelDirectoryPage = coroutineScope {
        val startGeneration = MediaSession.snapshot().generation
        val current = cursor?.let { synchronized(cursors) { cursors[it] } ?: throw CancellationException("Following expired") }
        if (current != null && current.generation != startGeneration) throw CancellationException("Account changed")
        val failedSources = current?.failed.orEmpty()
        val signedIn = MediaSession.signedIn()
        fun canRead(source: Source, hasNext: Boolean) =
            current == null || source in failedSources || failedSources.isEmpty() && hasNext
        val channels = if (canRead(Source.YouTube, current?.videos != null)) async {
            optional { videos.subscribedChannelsPage(current?.videos) }
        } else null
        val artists = if (signedIn && canRead(Source.Artists, current?.artists.orEmpty().isNotEmpty())) async {
            optional { current?.artists?.firstOrNull()?.let { music.next(it) }
                ?: music.page(MusicRequest(library = "SUBSCRIPTIONS")) }
        } else null
        val podcasts = if (signedIn && canRead(Source.Podcasts, current?.podcasts.orEmpty().isNotEmpty())) async {
            optional { current?.podcasts?.firstOrNull()?.let { music.next(it) }
                ?: music.page(MusicRequest(library = "PLAYLISTS")) }
        } else null
        val videosResult = channels?.await()
        val artistsResult = artists?.await()
        val podcastsResult = podcasts?.await()
        if (MediaSession.snapshot().generation != startGeneration) throw CancellationException("Account changed")
        val attempted = listOfNotNull(videosResult, artistsResult, podcastsResult)
        if (attempted.isNotEmpty() && attempted.all { it.isFailure }) throw attempted.first().exceptionOrNull()!!
        val failures = buildSet {
            if (videosResult?.isFailure == true) add(Source.YouTube)
            if (artistsResult?.isFailure == true) add(Source.Artists)
            if (podcastsResult?.isFailure == true) add(Source.Podcasts)
        }
        val directory = videosResult?.getOrNull()
        val musicEntries = artistsResult?.getOrNull()?.entries.orEmpty().filter { it.kind == MusicKind.ARTIST } +
            podcastsResult?.getOrNull()?.entries.orEmpty().filter { it.kind == MusicKind.PODCAST }
        val byId = directory?.channels.orEmpty().associateByTo(linkedMapOf()) { it.key }
        musicEntries.forEach { entry ->
            val key = entry.browseId ?: return@forEach
            val existing = byId[key]
            byId[key] = existing?.copy(music = entry) ?: SubscribedChannel(
                entry.browseId.takeIf { it.startsWith("UC") } ?: entry.artists.firstOrNull()?.id.orEmpty(),
                entry.title, entry.artwork, entry.subtitle, music = entry)
        }
        fun remaining(keys: List<String>, page: MusicPage?): List<String> = if (page == null) keys
            else (keys.drop(1) + listOfNotNull(page.next) + page.sections.mapNotNull { it.next }).distinct()
        val next = Cursor(startGeneration, if (directory != null) directory.nextKey else current?.videos,
            remaining(current?.artists.orEmpty(), artistsResult?.getOrNull()),
            remaining(current?.podcasts.orEmpty(), podcastsResult?.getOrNull()), failures)
        ChannelDirectoryPage(byId.values.toList(), if (
            next.videos != null || next.artists.isNotEmpty() || next.podcasts.isNotEmpty() || failures.isNotEmpty())
            synchronized(cursors) { UUID.randomUUID().toString().also { key ->
                cursors[key] = next
                while (cursors.size > 64) cursors.remove(cursors.keys.first())
            } } else null, sourceRetryPending = failures.isNotEmpty())
    }
    private suspend fun <T> optional(read: suspend () -> T): Result<T> = try { Result.success(read()) }
        catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { Result.failure(error) }
}
