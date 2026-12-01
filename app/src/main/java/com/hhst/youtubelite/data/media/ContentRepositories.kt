package com.hhst.youtubelite.data.media

import android.content.Intent
import com.hhst.youtubelite.BuildConfig
import com.hhst.youtubelite.content.FilteredChannelRepository
import com.hhst.youtubelite.content.FilteredCommentsRepository
import com.hhst.youtubelite.content.FilteredExploreRepository
import com.hhst.youtubelite.content.FilteredHomeRepository
import com.hhst.youtubelite.content.FilteredLibraryRepository
import com.hhst.youtubelite.content.FilteredPlaylistRepository
import com.hhst.youtubelite.content.FilteredPostRepository
import com.hhst.youtubelite.content.FilteredSaveRepository
import com.hhst.youtubelite.content.FilteredSearchRepository
import com.hhst.youtubelite.content.FilteredShortsRepository
import com.hhst.youtubelite.content.FilteredSubscriptionsRepository
import com.hhst.youtubelite.content.FilteredWatchRepository
import com.hhst.youtubelite.core.ContentSnapshots
import com.hhst.youtubelite.core.JsonCache
import com.hhst.youtubelite.core.PreferenceJsonCache
import com.hhst.youtubelite.core.PreferenceStore
import com.hhst.youtubelite.search.data.UnifiedSearchRepository
import com.hhst.youtubelite.shorts.data.ShortsEntryPreparation
import com.hhst.youtubelite.shorts.data.ShortsRepository
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import kotlinx.coroutines.CancellationException

class ContentRepositories(val client: MediaClient,
    kv: PreferenceStore? = null,
    val snapshots: ContentSnapshots? = null,
    private val sharedWatchReads: SharedWatchReads? = null,
    private val coreSession: () -> AccountSession = MediaSession::coreSession,
    private val onlineSuggestions: () -> Boolean = { true },
    private val musicText: (Int, String) -> String = { _, fallback -> fallback },
    private val avatarCache: JsonCache? = null,
) {
    private val authKv = object : AuthStore {
        private val storage = kv ?: error("device_library_store_missing")
        override fun read(key: String) = storage.readString(key)
        override fun write(key: String, value: String?) {
            storage.writeStringDurably(key, value)
        }
    }
    val localLibrary by lazy { LocalLibraryStore(authKv, writer = LocalLibraryStore.backgroundWriter()) }
    val music by lazy { MusicLibraryRepository(MediaMusicRepository(client, coreSession), localLibrary, musicText) }
    fun home() = FilteredHomeRepository(MediaHomeRepository(client, session = coreSession))
    fun search() = UnifiedSearchRepository(
        FilteredSearchRepository(MediaSearchRepository(client, session = coreSession)), music,
        generation = { coreSession().snapshot().generation })
    private val watchRemote by lazy { MediaWatchRepository(client, sharedWatchReads) }
    private val watchCache by lazy { CachedWatchRepository(watchRemote, identity = { MediaSession.snapshot().generation }) }
    val watch by lazy { FilteredWatchRepository(watchCache) }
    fun prefetchWatch(videoId: String) {
        if (!ContentSource.fixtures) watchRemote.prefetchWatch(videoId)
    }
    fun playlist() = FilteredPlaylistRepository(UnifiedPlaylistRepository(
        MediaPlaylistRepository(client, localLibrary, session = coreSession), music, localLibrary))
    fun posts() = FilteredPostRepository(MediaPostRepository(client, coreSession))
    fun channel() = FilteredChannelRepository(MediaChannelRepository(client, MediaPostRepository(client, coreSession), session = coreSession))
    val votes by lazy { MediaVoteRepository(client) }
    fun clearWatchMemory() {
        LibraryChanges.changed()
        watchCache.clearMemory()
        sharedWatchReads?.clear()
    }
    val videoActions by lazy {
        MediaVideoActions(
            client = client,
            onRated = { videoId, rating ->
                watchCache.patchVideo(videoId) { it.copy(rating = rating) }
                sharedWatchReads?.evictVideo(videoId)
            },
            onSubscribed = { channelId, subscribed ->
                watchCache.patchChannelSubscription(channelId, subscribed)
                sharedWatchReads?.evictWatchPages()
                LibraryChanges.changed()
            },
            onConfirmed = ::clearWatchMemory,
        )
    }
    val saves by lazy { FilteredSaveRepository(MediaSaveRepository(client, localLibrary)) }
    fun library() = FilteredLibraryRepository(UnifiedLibraryRepository(
        MediaLibraryRepository(client, localLibrary, session = coreSession), music))
    fun subscriptions() = FilteredSubscriptionsRepository(UnifiedSubscriptionsRepository(
        MediaSubscriptionsRepository(client, avatars = avatars, session = coreSession), music))
    fun explore() = FilteredExploreRepository(MediaExploreRepository(client, session = coreSession))
    val avatars by lazy { MediaAvatarDirectory(client, disk = avatarCache ?: kv?.let { PreferenceJsonCache(it) }) }
    val suggestions by lazy { MediaSearchSuggestions(client, kv ?: error("search_history_store_missing"),
        privateBrowsing = MediaSession::privateBrowsing, onlineEnabled = onlineSuggestions, music = music::suggestions) }
    val shortsEntry by lazy { ShortsEntryPreparation(
        load = { MediaShortsRepository(client, session = coreSession).shorts() },
        identity = { MediaSession.snapshot().generation }, enabled = { !MediaSession.privateBrowsing() }) }
    fun shorts(startId: String?, channelId: String?): ShortsRepository {
        if (startId != null || channelId != null) return FilteredShortsRepository(MediaShortsRepository(client, startId, channelId, session = coreSession))
        return FilteredShortsRepository(object : ShortsRepository {
            private var reader: ShortsRepository? = null
            override suspend fun shorts() = shortsEntry.read().also { page ->
                reader = (page.readReference as? MediaShortsReadReference)?.repository
                    ?: throw CancellationException("Shorts reader changed")
            }
            override suspend fun shortsNext(cursor: String) =
                (reader ?: throw CancellationException("Shorts reader is not open")).shortsNext(cursor)
            override suspend fun hydrate(itemId: String) = reader?.hydrate(itemId)
        })
    }
    fun comments() = FilteredCommentsRepository(MediaCommentsRepository(client, sharedWatchReads, coreSession))

    companion object {
        /** Debug-only marker a navigation intent carries so the destination screen stays in fixtures too. */
        const val EXTRA_FIXTURE_SCENE = "fixture_scene"

        fun fixtures(intent: Intent): Boolean = BuildConfig.DEBUG && (ContentSource.fixtures ||
            intent.getBooleanExtra(EXTRA_FIXTURE_SCENE, false) ||
            intent.extras?.keySet()?.any { it.endsWith("_scenario") } == true)
    }
}
