package com.hhst.youtubelite.data.media

import android.os.SystemClock
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.explore.data.ExploreRepository
import com.hhst.youtubelite.explore.domain.*
import com.hhst.youtubelite.home.domain.FeedItem
import com.hhst.youtubelite.home.domain.FeedMenuAction
import com.hhst.youtubelite.library.data.LibraryRepository
import com.hhst.youtubelite.library.domain.*
import com.hhst.youtubelite.shorts.data.ShortsRepository
import com.hhst.youtubelite.shorts.domain.*
import com.hhst.youtubelite.shorts.domain.ShortsPage
import com.hhst.youtubelite.subscriptions.data.*
import com.hhst.youtubelite.subscriptions.domain.*
import com.hhst.youtubelite.subscriptions.domain.ChannelDirectoryPage as DomainChannelDirectoryPage
import com.hhst.youtubelite.watch.domain.SignInRequiredException
import com.hhst.youtubelite.watch.domain.UnconfirmedActionException
import com.hhst.youtubelite.watch.domain.VideoRating
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import com.liskovsoft.youtubeapi.videoinfo.V2.ChannelDirectoryPage as MscChannelDirectoryPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

class MediaLibraryRepository(private val client: MediaClient, private val local: LocalLibraryStore? = null,
    private val session: () -> AccountSession = MediaSession::coreSession) : LibraryRepository {
    private val reads = MscCatalogReads(client, session)
    override val supportsLocal get() = local != null
    override val hasSavedAccounts get() = MediaSession.accounts().any { !it.disabled }
    private fun useDevice() = useDeviceLibrary(local)
    private suspend fun <T> device(block: (LocalLibraryStore) -> T): T {
        val operation = LibraryOperation(local)
        return withContext(Dispatchers.IO) {
            operation.local { block(requireNotNull(local)) }
        }
    }
    override suspend fun you(): YouPage = coroutineScope {
        val operation = LibraryOperation(local)
        if (useDevice()) return@coroutineScope device {
            YouPage(AccountProfile("", "", "", "", local = true), it.history().entries, it.playlists().playlists)
        }
        // Account is the primary read; history/playlists fail on their own so one rejection can't blank the page.
        val account = async {
            remote { context, http ->
                val accounts = session().accounts().ifEmpty { loadAccounts(context, http).requireValue() }
                val profile = accounts.firstOrNull { it.id == context.accountId && !it.disabled }
                    ?: accounts.firstOrNull { it.selected && !it.disabled }
                    ?: throw MediaException(RequestError(RequestFailure.AUTH, "account_unavailable"))
                val handle = profile.handle?.takeIf { it.startsWith("@") && it.length in 2..100 &&
                    it.none { character -> character.isWhitespace() || character.isISOControl() || character in "/\\?#&" } }
                AccountProfile(profile.name.orEmpty(), handle ?: profile.email.orEmpty(), profile.photo.orEmpty(), handle.orEmpty())
            }
        }
        val history = async { try { Result.success(history()) } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) } }
        val playlists = async { try { Result.success(playlists()) } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) } }
        val historyResult = history.await()
        val playlistResult = playlists.await()
        val profile = account.await()
        operation.check()
        YouPage(profile,
            historyResult.getOrDefault(HistoryPage(emptyList())).entries,
            playlistResult.getOrDefault(PlaylistCollectionPage(emptyList())).playlists,
            historyFailed = historyResult.isFailure,
            playlistsFailed = playlistResult.isFailure)
    }
    override suspend fun history(): HistoryPage = if (useDevice()) device { it.history() } else historyPage(null)
    override suspend fun historyNext(cursor: String): HistoryPage = if (useDevice()) HistoryPage(emptyList()) else historyPage(cursor)
    private suspend fun historyPage(cursor: String?): HistoryPage = catalog(LibrarySection.HISTORY, cursor) { page, next ->
        HistoryPage(page.items.filter { it.item.kind == "video" }.map { prepared ->
            val item = prepared.item
            HistoryEntry(item.id, item.id, item.title.orEmpty(), prepared.displayByline.author.name.orEmpty(),
                item.channelId.orEmpty(), item.thumbnail.orEmpty(), item.duration.orEmpty(), item.progressPercent?.div(100f), "History",
                removeToken = item.actions.firstNotNullOfOrNull { it.feedbackToken() })
        }, next)
    }
    override suspend fun removeFromHistory(feedbackToken: String): RemovedHistoryEntry? {
        if (useDevice()) return device { it.remove(feedbackToken) }
        historyWrite { context, http -> removeWatchHistory(feedbackToken, context, http).requireValue() }
        return null
    }

    override suspend fun restoreHistoryEntry(removed: RemovedHistoryEntry) {
        device { it.restore(removed) }
    }
    override suspend fun setHistoryPaused(paused: Boolean) {
        val operation = LibraryOperation(local)
        if (operation.device) return device { it.pause(paused) }
        try {
            client.desiredStateWrites.setState("history_recording", "paused", paused.toString(),
                retryUnknownState = false,
                invalidateKeys = { it.startsWith("music:") && !it.startsWith("music:lyrics:") },
                checkSource = operation::check,
                write = { context, http ->
                    operation.check()
                    DesiredStateAttempt(setWatchHistory(!paused, context, operation.transport(http)).requireValue(), Unit)
                },
                observe = { context, http ->
                    operation.check()
                    val result = loadWatchHistoryManagement(context, operation.transport(http))
                    if (result.ok) ReadResult(DesiredStateRead(result.value?.paused?.toString(), Unit))
                    else ReadResult(error = result.error)
                }, onConfirmed = { operation.check() })
        } catch (error: MediaException) {
            if (error.failure.kind == RequestFailure.AUTH) {
                if (error.failure.code == "session_changed") throw CancellationException("Library session changed")
                throw SignInRequiredException()
            }
            throw error
        }
    }
    override suspend fun clearHistory() {
        if (useDevice()) return device { it.clear() }
        historyWrite { context, http -> clearWatchHistory(context, http).requireValue() }
    }
    private suspend fun historyWrite(block: (RequestContext, HttpClient) -> ActionReply) {
        try {
            remote(writing = true) { context, http ->
                if (!context.signedIn) throw SignInRequiredException()
                block(context, http).requireConfirmation()
            }
        } catch (error: MediaException) {
            if (error.failure.kind == RequestFailure.AUTH) {
                if (error.failure.code == "session_changed") throw CancellationException("Library session changed")
                throw SignInRequiredException()
            }
            throw error
        }
    }
    override suspend fun playlists(): PlaylistCollectionPage {
        if (useDevice()) return device { it.playlists() }
        val page = client.readCached("library:playlists", ttlMs = 20_000L) {
            val operation = LibraryOperation(local)
            if (operation.device) throw CancellationException("Library source changed")
            reads.read { _, http, scope ->
                operation.check()
                scope.catalog.library(LibrarySection.PLAYLISTS, operation.transport(http)).requireValue()
                    .also { operation.check() }
            }
        }
        return reads.bind { scope ->
            scope.retireCursors(LibrarySection.PLAYLISTS)
            PlaylistCollectionPage(
                page.items.filter { it.item.kind == "playlist" }.map(PreparedMediaItem::playlistSummary),
                scope.issue(LibrarySection.PLAYLISTS, page.next),
            )
        }
    }
    override suspend fun playlistsNext(cursor: String): PlaylistCollectionPage =
        if (useDevice()) PlaylistCollectionPage(emptyList()) else playlistPage(cursor)
    private suspend fun playlistPage(cursor: String?): PlaylistCollectionPage = catalog(LibrarySection.PLAYLISTS, cursor) { page, next ->
        PlaylistCollectionPage(page.items.filter { it.item.kind == "playlist" }.map(PreparedMediaItem::playlistSummary), next)
    }
    private suspend fun <T> catalog(section: LibrarySection, cursor: String?, map: (CatalogPage, String?) -> T): T {
        val operation = LibraryOperation(local)
        if (operation.device) throw CancellationException("Library source changed")
        return reads.read { _, http, scope ->
            operation.check()
            val transport = operation.transport(http)
            val page = if (cursor == null) scope.catalog.library(section, transport).requireValue()
                else scope.catalog.next(scope.cursor(section, cursor, CatalogCursor::class.java), transport).requireValue()
            operation.check()
            if (cursor == null) scope.retireCursors(section)
            map(page, scope.issue(section, page.next))
        }
    }
    private suspend fun <T> remote(writing: Boolean = false, block: (RequestContext, HttpClient) -> T): T {
        val operation = LibraryOperation(local)
        if (operation.device) throw CancellationException("Library source changed")
        val execute: (RequestContext, HttpClient) -> T = { context, http ->
            operation.check()
            block(context, operation.transport(http)).also { operation.check() }
        }
        return if (writing) client.write({ it.startsWith("music:") && !it.startsWith("music:lyrics:") }, execute) else client.read(execute)
    }

}

class MediaSubscriptionsRepository(private val client: MediaClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val avatars: MediaAvatarDirectory? = null,
    session: () -> AccountSession = MediaSession::coreSession) : SubscriptionsRepository {
    private val menus = DeferredMenuCache(now)
    private val initialBrowse = SharedSubscriptionsBrowse(now)
    private val reads = MscCatalogReads(client, session)
    private data class FeedRoute(val filter: SubscriptionsFilter, val channelId: String?)
    private data class DirectoryCursor(val key: String)
    // Today/Posts have no server-side lane, so they are hidden rather than offered and failed.
    override val supportedFilters = SubscriptionsFilter.entries.toSet() - SubscriptionsFilter.Today - SubscriptionsFilter.Posts
    override suspend fun subscriptions(filter: SubscriptionsFilter, continuation: String?): SubscriptionsPage =
        subscriptionPage(filter, continuation, null)

    override suspend fun channelSubscriptions(channel: SubscribedChannel, filter: SubscriptionsFilter,
                                             continuation: String?): SubscriptionsPage = subscriptionPage(filter, continuation, channel)

    private suspend fun subscriptionPage(filter: SubscriptionsFilter, continuation: String?,
                                         channel: SubscribedChannel?): SubscriptionsPage {
        if (filter == SubscriptionsFilter.Today || filter == SubscriptionsFilter.Posts)
            throw MediaException(RequestError(RequestFailure.UNSUPPORTED, "subscription_filter_unavailable"))
        val route = FeedRoute(filter, channel?.channelId)
        if (continuation != null) return reads.read { context, http, scope ->
            val page = scope.catalog.next(scope.cursor(route, continuation, CatalogCursor::class.java), http).requireValue()
            subscriptionPage(filter, channel, page, scope.issue(route, page.next), context.generation)
        }
        if (channel != null) return reads.read { context, http, scope ->
            val page = scope.catalog.channelSubscriptions(channel.channelId, channel.subscriptionParams, http).requireValue()
            scope.retireCursors(route)
            subscriptionPage(filter, channel, page, scope.issue(route, page.next), context.generation)
        }
        return initialRead(SharedSubscriptionsBrowse.Consumer.Feed) { context, http, opened, scope ->
            val result = if (opened == null) scope.catalog.library(LibrarySection.SUBSCRIPTIONS, http)
                else scope.catalog.subscriptions(opened, http)
            val failure = result.error
            if (opened != null && opened.channels.isEmpty() && failure?.kind == RequestFailure.PARSE &&
                failure.code == "unknown_browse_page") {
                // The directory can prove an unrecognized feed belongs to an empty account.
                val directory = loadSubscribedChannelsPage(context, opened, http = http)
                if (directory.ok && directory.value?.let { it.channels.isEmpty() && it.nextKey == null } == true) {
                    scope.retireCursors(route)
                    return@initialRead SubscriptionsPage(emptyList(), emptyList(), null)
                }
            }
            val page = result.requireValue()
            scope.retireCursors(route)
            subscriptionPage(filter, null, page, scope.issue(route, page.next), context.generation)
        }
    }

    private fun subscriptionPage(filter: SubscriptionsFilter, channel: SubscribedChannel?, page: CatalogPage,
        cursor: String?, generation: Long): SubscriptionsPage {
        val videos = page.items.filter { it.item.kind == "video" }.map { prepared ->
            val video = prepared.feedVideo().copy(feedbackGeneration = generation)
            if (channel != null && (video.channelId.isBlank() || video.channelId == channel.channelId)) video.copy(
                author = video.author.ifBlank { channel.name }, avatar = video.avatar ?: channel.avatar)
            else video
        }.filter { channel == null || it.channelId.isBlank() || it.channelId == channel.channelId }
        return SubscriptionsPage(when (filter) {
            SubscriptionsFilter.Live -> videos.filter { it.live }
            SubscriptionsFilter.Unwatched -> videos.filter { it.progress == null || it.progress == 0f }
            SubscriptionsFilter.ContinueWatching -> videos.filter { (it.progress ?: 0f) > 0f }
            else -> videos
        }, emptyList(), cursor)
    }

    // The channel guide is its own read: a rejected guide request must not erase a usable feed.
    override suspend fun subscribedChannelsPage(cursor: String?): DomainChannelDirectoryPage =
        if (cursor == null) initialRead(SharedSubscriptionsBrowse.Consumer.Directory) { context, http, opened, scope ->
            val page = if (opened == null) loadSubscribedChannelsPage(context, http = http).requireValue()
                else loadSubscribedChannelsPage(context, opened, http).requireValue()
            scope.retireCursors("subscription-directory")
            directoryPage(page, scope)
        } else reads.read { context, http, scope ->
            val key = scope.cursor("subscription-directory", cursor, DirectoryCursor::class.java).key
            directoryPage(loadSubscribedChannelsPage(context, key, http).requireValue(), scope)
        }

    private fun directoryPage(page: MscChannelDirectoryPage, scope: MscCatalogScope) =
        DomainChannelDirectoryPage(page.channels.map {
                SubscribedChannel(it.id, it.title.orEmpty(), it.thumbnail.orEmpty(), "", hasNewContent = it.hasNewContent,
                    subscriptionParams = it.params)
            }, scope.issue("subscription-directory", page.nextKey?.let(::DirectoryCursor)))

    private sealed interface InitialRead<out T> {
        data class Value<T>(val value: T) : InitialRead<T>
        data class Waiting(val ticket: SharedSubscriptionsBrowse.Ticket) : InitialRead<Nothing>
    }

    private suspend fun <T> initialRead(consumer: SharedSubscriptionsBrowse.Consumer,
        read: (RequestContext, HttpClient, SubscriptionsBrowse?, MscCatalogScope) -> T): T {
        val attempt = reads.read { context, http, scope ->
            if (!context.signedIn) throw MediaException(RequestError(RequestFailure.AUTH, "sign_in_required"))
            val ticket = initialBrowse.acquire(consumer, context)
            if (!ticket.owner) return@read InitialRead.Waiting(ticket)
            val opened = try {
                loadSubscriptionsBrowse(context, http).requireValue().also { page ->
                    avatars?.seed(page.channels.mapNotNull { channel ->
                        channel.thumbnail?.takeIf(String::isNotBlank)?.let { channel.id to it }
                    }.toMap())
                    initialBrowse.complete(ticket, page)
                }
            } catch (error: Throwable) {
                initialBrowse.failed(ticket)
                throw error
            }
            InitialRead.Value(read(context, http, opened, scope))
        }
        return when (attempt) {
            is InitialRead.Value -> attempt.value
            is InitialRead.Waiting -> {
                // Await outside MediaClient: the second consumer holds no bounded media worker while the shared response is on the wire.
                val opened = attempt.ticket.result.await()
                reads.read { context, http, scope ->
                    if (context != attempt.ticket.context)
                        throw MediaException(RequestError(RequestFailure.AUTH, "session_changed"))
                    read(context, http, opened ?: loadSubscriptionsBrowse(context, http).requireValue(), scope)
                }
            }
        }
    }

    override suspend fun menu(video: FeedItem.Video): FeedItem.Video {
        val endpoint = video.menuEndpoint ?: return video
        return client.readIdempotent { context, http ->
            if (!context.signedIn || video.feedbackGeneration != context.generation)
                throw CancellationException("Session changed")
            val key = DeferredMenuCache.Key(context.accountId, context.onBehalfOfUser, context.generation, video.id, endpoint)
            val capabilities = menus.get(key) ?: loadMenu(MenuEndpoint(endpoint.panelId, endpoint.params), context, http)
                .requireValue().let { actions ->
                    DeferredMenuCache.Capabilities(now(), actions.firstOrNull { it.kind == MenuActionKind.NotInterested }?.kindToken,
                        actions.firstOrNull { it.kind == MenuActionKind.DontRecommendChannel }?.kindToken)
                }.also { loaded -> menus.put(key, loaded) }
            video.copy(notInterestedToken = capabilities.notInterested, dontRecommendToken = capabilities.dontRecommend,
                feedbackGeneration = context.generation)
        }
    }

    override suspend fun feedback(video: FeedItem.Video, action: FeedMenuAction) {
        client.write(invalidateKeys = null) { context, http ->
            if (!context.signedIn) throw SignInRequiredException()
            val token = when (action) {
                FeedMenuAction.NotInterested -> video.notInterestedToken
                FeedMenuAction.DontRecommend -> video.dontRecommendToken
                else -> null
            }
            if (token.isNullOrBlank() || video.feedbackGeneration != context.generation)
                throw UnconfirmedActionException()
            sendFeedback(token, context, http).requireValue()
        }
    }
}

class MediaExploreRepository(private val client: MediaClient,
    session: () -> AccountSession = MediaSession::coreSession) : ExploreRepository {
    private val reads = MscCatalogReads(client, session)
    override suspend fun explore(category: ExploreCategory): ExplorePage {
        val page = client.readCached("explore:${category.name}", ttlMs = 30_000L) {
            reads.read { _, http, scope ->
                scope.catalog.home(section(category), http).requireValue()
            }
        }
        return reads.bind { scope ->
            scope.retireCursors(category)
            page.toExplorePage(category, scope)
        }
    }
    override suspend fun exploreNext(category: ExploreCategory, key: String): ExplorePage = read(category, key)
    private suspend fun read(category: ExploreCategory, cursor: String?): ExplorePage = reads.read { _, http, scope ->
        val page = if (cursor == null) scope.catalog.home(section(category), http).requireValue()
            else scope.catalog.next(scope.cursor(category, cursor, CatalogCursor::class.java), http).requireValue()
        if (cursor == null) scope.retireCursors(category)
        page.toExplorePage(category, scope)
    }
    override suspend fun exploreShelf(category: ExploreCategory, key: String): ExploreSection = reads.read { _, http, scope ->
        val page = scope.catalog.next(scope.cursor(category, key, CatalogCursor::class.java), http).requireValue()
        ExploreSection(null, page.items.filter { it.item.kind == "video" }.map(PreparedMediaItem::feedVideo),
            scope.issue(category, page.next), playlists = page.items.filter { it.item.kind == "playlist" }.map(PreparedMediaItem::playlistSummary))
    }
    private fun section(category: ExploreCategory) = HomeSection.valueOf(category.name.uppercase())
    private fun CatalogPage.toExplorePage(category: ExploreCategory, scope: MscCatalogScope): ExplorePage {
        val sections = groups.mapNotNull { group ->
            val videos = group.items.filter { it.item.kind == "video" }.map(PreparedMediaItem::feedVideo)
            val playlists = group.items.filter { it.item.kind == "playlist" }.map(PreparedMediaItem::playlistSummary)
            ExploreSection(group.title, videos, scope.issue(category, group.next), playlists = playlists)
                .takeIf { videos.isNotEmpty() || playlists.isNotEmpty() || group.next != null }
        }
        return ExplorePage(category,
            sections.flatMap { it.videos }.ifEmpty { items.filter { it.item.kind == "video" }.map(PreparedMediaItem::feedVideo) },
            sections, scope.issue(category, next), sections.flatMap { it.playlists }
                .ifEmpty { items.filter { it.item.kind == "playlist" }.map(PreparedMediaItem::playlistSummary) })
    }
}

internal class MediaShortsReadReference(val repository: ShortsRepository) : ShortsReadReference

class MediaShortsRepository(private val client: MediaClient, private val startId: String? = null, private val channelId: String? = null,
    session: () -> AccountSession = MediaSession::coreSession) : ShortsRepository {
    private val reads = MscCatalogReads(client, session)
    private data class ShortsCursor(val cursor: CatalogCursor?)
    private val route = channelId ?: HomeSection.SHORTS
    override suspend fun shorts(): ShortsPage {
        val started = SystemClock.elapsedRealtime()
        // A known id can attach its video surface immediately; metadata failure must not hold it nor replace the seed.
        val page = reads.read { _, http, scope ->
            if (startId != null) {
                scope.retireCursors(route)
                ShortsPage(listOf(ShortItem(startId, "", "", "", "https://i.ytimg.com/vi/$startId/hqdefault.jpg", "", "", "")),
                    scope.issue(route, ShortsCursor(null)))
            } else shortsPage(scope, http, null)
        }
        AppLog.event(AppLog.Category.PLAYER,
            "shorts_seed_read", mapOf("ms" to (SystemClock.elapsedRealtime() - started),
                "seeded" to (startId != null), "items" to page.items.size))
        return page.copy(readReference = MediaShortsReadReference(this))
    }

    override suspend fun shortsNext(cursor: String): ShortsPage = reads.read { _, http, scope ->
        shortsPage(scope, http, scope.cursor(route, cursor, ShortsCursor::class.java).cursor)
    }

    /** One watch read per item; the ViewModel bounds and cancels these. */
    override suspend fun hydrate(itemId: String): ShortDetail? = client.read { context, http ->
        val page = loadWatchMetadata(itemId, context, http = http).value ?: return@read null
        // Feed artwork stays with the item; a complete watch read needs no second player request.
        val details = if (listOf(page.title, page.author, page.channelId, page.viewCount).any { it.isNullOrBlank() })
            loadPlayerDetails(itemId, context, http).value else null
        val title = page.title?.takeIf { it.isNotBlank() } ?: details?.title?.takeIf { it.isNotBlank() }
            ?: return@read null
        ShortDetail(
            ShortItem(itemId, title, page.author?.takeIf { it.isNotBlank() } ?: details?.author.orEmpty(),
                page.channelId?.takeIf { it.isNotBlank() } ?: details?.channelId.orEmpty(), details?.thumbnail.orEmpty(),
                page.viewCount.orEmpty(), page.likeCount.orEmpty(), page.commentCount.orEmpty(), page.authorThumbnail.orEmpty(),
                viewCount = details?.viewCount?.takeIf { it >= 0 }),
            page.description?.takeIf { it.isNotBlank() },
            page.subscribed,
            details?.tracking,
            context.generation,
            when (page.rating) {
                "LIKE" -> VideoRating.Like
                "DISLIKE" -> VideoRating.Dislike
                "INDIFFERENT" -> VideoRating.None
                else -> null
            },
        )
    }

    private fun shortsPage(scope: MscCatalogScope, http: HttpClient, cursor: CatalogCursor?): ShortsPage {
        val page = when {
            cursor != null -> scope.catalog.next(cursor, http).requireValue()
            channelId == null -> scope.catalog.home(HomeSection.SHORTS, http).requireValue()
            else -> {
                val handle = scope.channels.open(channelId, http).requireValue()
                if (ChannelTabKind.SHORTS !in handle.availableTabs) return ShortsPage(emptyList())
                scope.catalog.channel(handle, ChannelTabKind.SHORTS, http).requireValue()
            }
        }
        if (cursor == null) scope.retireCursors(route)
        return ShortsPage(page.items.filter { it.item.kind in setOf("video", "short") }.map { prepared ->
            val item = prepared.item
            ShortItem(item.id, item.title.orEmpty(), prepared.displayByline.author.name.orEmpty(), item.channelId.orEmpty(),
                item.thumbnail.orEmpty(), "", "", "", prepared.displayByline.author.avatar?.select(96, 96)?.url.orEmpty())
        }, scope.issue(route, page.next?.let(::ShortsCursor)))
    }
}
