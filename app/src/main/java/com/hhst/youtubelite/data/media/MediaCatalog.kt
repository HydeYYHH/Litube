package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.home.domain.*
import com.hhst.youtubelite.playlist.domain.PlaylistSummary
import com.hhst.youtubelite.search.domain.*
import com.hhst.youtubelite.search.domain.SearchPage as AppSearchPage
import com.hhst.youtubelite.watch.domain.SignInRequiredException
import com.hhst.youtubelite.watch.domain.UnconfirmedActionException
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Blank halves are dropped so a missing part cannot leave an orphaned separator; a missing avatar is null (not "") — the signal the shared avatar directory enriches from.
internal fun MediaItem.feedVideo() = FeedItem.Video(id, title.orEmpty(), author.orEmpty(),
    listOfNotNull(viewCount, published).filter(String::isNotBlank).joinToString(" · "), thumbnail.orEmpty(),
    duration.orEmpty(), channelId.orEmpty(), live, progressPercent?.div(100f), avatar = authorThumbnail?.takeIf(String::isNotBlank),
    notInterestedToken = notInterestedToken(),
    dontRecommendToken = dontRecommendToken(),
    menuEndpoint = menuEndpoint?.let { FeedMenuEndpoint(it.panelId, it.params) }, short = kind == "short")

internal fun MediaItem.notInterestedToken(): String? =
    actions.firstOrNull { it.kind == MenuActionKind.NotInterested }?.kindToken
internal fun MediaItem.dontRecommendToken(): String? =
    actions.firstOrNull { it.kind == MenuActionKind.DontRecommendChannel }?.kindToken

internal fun MediaItem.playlistSummary() = PlaylistSummary(id.removePrefix("VL"), title.orEmpty(), author.orEmpty(),
    channelId.orEmpty(), null, thumbnail.orEmpty(), "", null, videoCountText = videoCountText)

internal fun PreparedMediaItem.feedVideo(): FeedItem.Video = item.feedVideo().copy(
    author = displayByline.author.name.orEmpty(),
    avatar = displayByline.author.avatar?.select(96, 96)?.url,
)

internal fun PreparedMediaItem.playlistSummary(): PlaylistSummary = item.playlistSummary().copy(
    owner = displayByline.author.name.orEmpty(),
)

/** LRU of resolved get_panel capabilities, partitioned by identity and card, 60s TTL; a lookup purges other identities so stale-session tokens can never be served to the current one. */
internal class DeferredMenuCache(private val now: () -> Long = System::currentTimeMillis) {
    data class Key(val account: String?, val channel: String?, val generation: Long, val videoId: String,
        val endpoint: FeedMenuEndpoint)
    data class Capabilities(val at: Long, val notInterested: String?, val dontRecommend: String?)
    private val entries = LinkedHashMap<Key, Capabilities>(32, 0.75f, true)

    fun get(key: Key): Capabilities? = synchronized(entries) {
        entries.entries.removeAll { it.key.account != key.account || it.key.channel != key.channel ||
            it.key.generation != key.generation || now() - it.value.at !in 0..60_000 }
        entries[key]
    }

    fun put(key: Key, capabilities: Capabilities) = synchronized(entries) {
        entries[key] = capabilities
        while (entries.size > 32) entries.remove(entries.keys.first())
    }
}

class MediaHomeRepository(private val client: MediaClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val session: () -> AccountSession = MediaSession::coreSession) : HomeRepository {
    constructor(client: MediaClient, now: () -> Long) : this(client, now, MediaSession::coreSession)
    private val menus = DeferredMenuCache(now)
    private val reads = MscCatalogReads(client, session)
    private val visitorPreparation = Mutex()
    override val filters = listOf("All", "Music", "Gaming", "Live", "News", "Sports")
    override suspend fun loadHome(filter: String, continuation: String?): HomePage {
        val snapshot = MediaSession.snapshot()
        if (continuation == null && session() === MediaSession.coreSession() &&
            !snapshot.signedIn && !MediaSession.anonymousHomeIdentityVerified(snapshot)) {
            visitorPreparation.withLock {
                val latest = MediaSession.snapshot()
                if (!latest.signedIn && !MediaSession.anonymousHomeIdentityVerified(latest)) {
                    val (generation, visitor) = client.readIdempotent { context, http ->
                        context.generation to MediaSession.prepareVisitor(context, http)
                    }
                    if (visitor != null) MediaSession.installVisitor(visitor, generation)
                }
            }
        }
        return reads.read { context, http, scope ->
        val section = when (filter) {
            "All" -> HomeSection.HOME
            "Music" -> HomeSection.MUSIC
            "Live" -> HomeSection.LIVE
            "Gaming" -> HomeSection.GAMING
            "News" -> HomeSection.NEWS
            "Sports" -> HomeSection.SPORTS
            else -> throw MediaException(RequestError(RequestFailure.UNSUPPORTED, "filter_unavailable"))
        }
        val page = if (continuation == null) scope.catalog.home(section, http).requireValue()
            else scope.catalog.next(scope.cursor(section, continuation, CatalogCursor::class.java), http).requireValue()
        if (continuation == null) scope.retireCursors(section)
        fun FeedItem.Video.owned() = if (context.signedIn) copy(feedbackGeneration = context.generation)
            else copy(notInterestedToken = null, dontRecommendToken = null, feedbackGeneration = null)
        val feed = preparedHomeFeed(page.items).map { item ->
            when (item) {
                is FeedItem.Video -> item.owned()
                is FeedItem.Shorts -> item.copy(videos = item.videos.map { it.owned() })
                else -> item
            }
        }
        HomePage(feed, page.messages, scope.issue(section, page.next))
        }
    }

    override suspend fun menu(video: FeedItem.Video): FeedItem.Video {
        val endpoint = video.menuEndpoint ?: video.feedbackGeneration?.let { recommendationMenuEndpoint(video.id) } ?: return video
        return client.readIdempotent { context, http ->
            if (!context.signedIn || video.feedbackGeneration != context.generation)
                throw CancellationException("Session changed")
            val key = DeferredMenuCache.Key(context.accountId, context.onBehalfOfUser, context.generation, video.id, endpoint)
            val cached = menus.get(key)
            val capabilities = cached ?: loadMenu(MenuEndpoint(endpoint.panelId, endpoint.params), context, http)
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

/** Server order, shelf by shelf: consecutive shorts fold into one inline rail identified by its first video so rails keep identity across refreshes and appended rails cannot collide; Mix/Post containers appear only when the parse produced one. */
internal fun homeFeed(items: List<MediaItem>): List<FeedItem> {
    val feed = ArrayList<FeedItem>()
    var rail = ArrayList<FeedItem.Video>()
    fun flushRail() {
        if (rail.isNotEmpty()) {
            feed += FeedItem.Shorts("shorts-" + rail.first().id, rail.toList())
            rail = ArrayList()
        }
    }
    for (item in items) when (item.kind) {
        "short" -> rail += item.feedVideo()
        "video" -> {
            flushRail()
            feed += item.feedVideo()
        }
        else -> Unit
    }
    flushRail()
    return feed
}

internal fun preparedHomeFeed(items: List<PreparedMediaItem>): List<FeedItem> {
    val byId = items.associateBy { it.item.id }
    return homeFeed(items.map { it.item }).map { card ->
        when (card) {
            is FeedItem.Video -> byId.getValue(card.id).feedVideo()
            is FeedItem.Shorts -> card.copy(videos = card.videos.map { video ->
                byId.getValue(video.id).feedVideo()
            })
            else -> card
        }
    }
}

class MediaSearchRepository(private val client: MediaClient,
    private val now: () -> Long = System::currentTimeMillis,
    session: () -> AccountSession = MediaSession::coreSession) : SearchRepository {
    constructor(client: MediaClient, now: () -> Long) : this(client, now, MediaSession::coreSession)
    private val menus = DeferredMenuCache(now)
    private val reads = MscCatalogReads(client, session)
    private data class SearchRoute(val query: String, val filters: SearchFilterState)
    private data class FilterRoute(val query: String)
    private data class FilterPanel(val owner: MscCatalogScope, val query: String, val applied: SearchFilters,
        val filters: List<CatalogFilter>, val active: CatalogFilter?, val at: Long,
        val featureLabels: Map<Pair<String?, String?>, SearchFeature>)
    private val searchLock = Any()
    private var filterPanel: FilterPanel? = null
    private var searchRevision = 0L

    override suspend fun metadata(result: SearchResult): SearchResult = client.readBackgroundIdempotent { context, http ->
        val details = loadPlayerDetails(result.id, context.anonymous(), http).requireValue()
        val seconds = details.durationSeconds?.takeIf { it > 0 && !details.live }
        val duration = seconds?.let {
            if (it >= 3600) "%d:%02d:%02d".format(Locale.ROOT, it / 3600, it / 60 % 60, it % 60)
            else "%d:%02d".format(Locale.ROOT, it / 60, it % 60)
        }.orEmpty()
        result.copy(channel = result.channel.ifBlank { details.author.orEmpty() },
            channelId = result.channelId.ifBlank { details.channelId.orEmpty() },
            viewCount = result.viewCount ?: details.viewCount?.takeIf { it >= 0 },
            duration = result.duration.ifBlank { duration },
            age = result.age.ifBlank { details.published?.substringBefore('T').orEmpty() })
    }
    override suspend fun search(query: String, filters: SearchFilters): AppSearchPage {
        val revision = synchronized(searchLock) { ++searchRevision }
        return reads.read { context, http, scope ->
            val target = filters.coreState()
            val cached = synchronized(searchLock) {
                filterPanel?.takeIf { it.owner === scope && it.query == query && now() - it.at in 0..60_000 }
            }
            var active = cached?.let { panel ->
                if (panel.applied.coreState() == target) panel.active
                else panel.filters.firstOrNull { it.available && it.state == target }
            }
            var page = (active?.let { scope.catalog.filter(it, http) } ?: scope.catalog.search(query, http)).requireValue()
            val featureLabels = cached?.featureLabels.orEmpty().toMutableMap()
            var current = page.searchState ?: throw MediaException(RequestError(RequestFailure.UNSUPPORTED, "unknown_search_filter_state"))
            var steps = 0
            while (current != target) {
                featureLabels.putAll(page.featureLabels())
                if (++steps > 20) throw MediaException(RequestError(RequestFailure.UNSUPPORTED, "filter_unavailable"))
                val option = page.filters.firstOrNull { it.available && it.state == target }
                    ?: page.filters.firstOrNull { it.available && it.state?.advances(current, target) == true }
                    ?: throw MediaException(RequestError(RequestFailure.UNSUPPORTED, "filter_unavailable"))
                page = scope.catalog.filter(option, http).requireValue()
                active = option
                current = page.searchState ?: throw MediaException(RequestError(RequestFailure.UNSUPPORTED, "unknown_search_filter_state"))
            }
            publishSearch(revision, query, target.appFilters(), page, active, context, scope, featureLabels)
        }
    }

    override suspend fun selectFilter(query: String, optionId: String): AppSearchPage {
        val revision = synchronized(searchLock) { ++searchRevision }
        return reads.read { context, http, scope ->
            val option = scope.cursor(FilterRoute(query), optionId, CatalogFilter::class.java)
            val selection = option.state ?: throw MediaException(RequestError(RequestFailure.UNSUPPORTED, "unknown_search_filter_state"))
            val page = scope.catalog.filter(option, http).requireValue()
            publishSearch(revision, query, selection.appFilters(), page, option, context, scope)
        }
    }

    private fun publishSearch(revision: Long, query: String, filters: SearchFilters, page: CatalogPage,
        active: CatalogFilter?, context: RequestContext, scope: MscCatalogScope,
        knownFeatures: Map<Pair<String?, String?>, SearchFeature> = emptyMap()): AppSearchPage = synchronized(searchLock) {
        if (revision != searchRevision || Thread.currentThread().isInterrupted) throw CancellationException("Search changed")
        val previous = filterPanel?.takeIf { it.owner === scope && it.query == query }
        val features = previous?.featureLabels.orEmpty() + knownFeatures + page.featureLabels()
        filterPanel = FilterPanel(scope, query, filters, page.filters, active, now(), features)
        scope.retireCursors { it is SearchRoute || it is FilterRoute }
        val groups = page.filters.groupBy { it.groupIndex }.values.map { group ->
            val dimension = page.searchState?.let { current ->
                group.mapNotNull { it.state?.differences(current)?.singleOrNull() }.distinct().singleOrNull()
            }
            val known = if (dimension == SearchFilterDimension.FEATURES) {
                group.associateWith { features[it.group to it.title] }
            } else emptyMap()
            val unknownSelected = group.filter { it.selected && known[it] == null }.singleOrNull()
            val missingFeature = if (dimension == SearchFilterDimension.FEATURES) {
                (filters.selection?.features.orEmpty() -
                    group.filter { it.selected }.mapNotNull { known[it] }.toSet()).singleOrNull()
            } else null
            SearchFilterGroup(group.first().group.orEmpty(), group.map { option ->
                val available = option.available && option.state != null
                SearchFilterOption(if (available) scope.issue(FilterRoute(query), option) else null,
                    option.title.orEmpty(), option.selected, available,
                    if (dimension == SearchFilterDimension.TYPE) (option.state ?: page.searchState)?.type?.let { SearchItemKind.valueOf(it.name) } else null,
                    (option.state ?: page.searchState.takeIf { option.selected })?.appSelection(),
                    known[option] ?: missingFeature.takeIf { option == unknownSelected })
            }, dimension?.let { SearchDimension.valueOf(it.name) })
        }
        page.toSearchPage(query, context, scope.issue(SearchRoute(query, filters.coreState()), page.next))
            .copy(filterGroups = groups, appliedFilters = filters)
    }

    private fun CatalogPage.featureLabels(): Map<Pair<String?, String?>, SearchFeature> {
        val current = searchState ?: return emptyMap()
        return filters.mapNotNull { option ->
            val target = option.state ?: return@mapNotNull null
            if (target.differences(current) != setOf(SearchFilterDimension.FEATURES)) return@mapNotNull null
            val feature = ((target.features - current.features) + (current.features - target.features)).singleOrNull()
                ?: return@mapNotNull null
            (option.group to option.title) to SearchFeature.valueOf(feature.name)
        }.toMap()
    }

    override suspend fun next(query: String, filters: SearchFilters, cursor: String): AppSearchPage {
        val revision = synchronized(searchLock) { searchRevision }
        return reads.read { context, http, scope ->
            val route = SearchRoute(query, filters.coreState())
            val page = scope.catalog.next(scope.cursor(route, cursor, CatalogCursor::class.java), http).requireValue()
            synchronized(searchLock) {
                if (revision != searchRevision || Thread.currentThread().isInterrupted) throw CancellationException("Search changed")
                page.toSearchPage(query, context, scope.issue(route, page.next))
            }
        }
    }

    override suspend fun menu(result: SearchResult): SearchResult {
        val endpoint = result.menuEndpoint ?: return result
        return client.readIdempotent { context, http ->
            if (!context.signedIn || result.feedbackGeneration != context.generation)
                throw CancellationException("Session changed")
            val key = DeferredMenuCache.Key(context.accountId, context.onBehalfOfUser, context.generation, result.id, endpoint)
            val capabilities = menus.get(key) ?: loadMenu(MenuEndpoint(endpoint.panelId, endpoint.params), context, http)
                .requireValue().let { actions ->
                    DeferredMenuCache.Capabilities(now(), actions.firstOrNull { it.kind == MenuActionKind.NotInterested }?.kindToken,
                        actions.firstOrNull { it.kind == MenuActionKind.DontRecommendChannel }?.kindToken)
                }.also { loaded -> menus.put(key, loaded) }
            result.copy(notInterestedToken = capabilities.notInterested, dontRecommendToken = capabilities.dontRecommend,
                feedbackGeneration = context.generation)
        }
    }

    override suspend fun feedback(result: SearchResult, action: SearchVideoMenuAction) {
        client.write(invalidateKeys = null) { context, http ->
            if (!context.signedIn) throw SignInRequiredException()
            val token = when (action) {
                SearchVideoMenuAction.NotInterested -> result.notInterestedToken
                SearchVideoMenuAction.DontRecommend -> result.dontRecommendToken
                else -> null
            }
            if (token.isNullOrBlank() || result.feedbackGeneration != context.generation)
                throw UnconfirmedActionException()
            sendFeedback(token, context, http).requireValue()
        }
    }
}

private fun SearchFilters.coreState(): SearchFilterState {
    val selected = selection
    return SearchFilterState(
        selected?.type?.let { SearchFilterType.valueOf(it.name) } ?: when (type) {
            SearchResultType.All -> SearchFilterType.ALL
            SearchResultType.Channels -> SearchFilterType.CHANNEL
            SearchResultType.Playlists -> SearchFilterType.PLAYLIST
            SearchResultType.Shorts -> SearchFilterType.SHORTS
            SearchResultType.Videos -> SearchFilterType.VIDEO
            else -> SearchFilterType.ALL
        },
        when (selected?.uploaded ?: uploaded) {
            SearchUploadDate.Anytime -> SearchFilterDate.ANYTIME
            SearchUploadDate.Today -> SearchFilterDate.TODAY
            SearchUploadDate.ThisWeek -> SearchFilterDate.THIS_WEEK
            SearchUploadDate.ThisMonth -> SearchFilterDate.THIS_MONTH
            SearchUploadDate.ThisYear -> SearchFilterDate.THIS_YEAR
        },
        selected?.duration?.let { SearchFilterDuration.valueOf(it.name) } ?: SearchFilterDuration.ANY,
        selected?.features.orEmpty().mapTo(mutableSetOf()) { SearchFilterFeature.valueOf(it.name) },
        selected?.order?.let { SearchFilterOrder.valueOf(it.name) } ?: SearchFilterOrder.RELEVANCE)
}

private fun SearchFilterState.appFilters(): SearchFilters {
    val selected = appSelection()
    val date = selected.uploaded
    val legacy = type in setOf(SearchFilterType.ALL, SearchFilterType.CHANNEL, SearchFilterType.PLAYLIST, SearchFilterType.SHORTS) &&
        duration == SearchFilterDuration.ANY && features.isEmpty() && order == SearchFilterOrder.RELEVANCE
    return SearchFilters(when (type) {
        SearchFilterType.CHANNEL -> SearchResultType.Channels
        SearchFilterType.PLAYLIST -> SearchResultType.Playlists
        SearchFilterType.SHORTS -> SearchResultType.Shorts
        else -> SearchResultType.All
    }, date, if (legacy) null else selected)
}

private fun SearchFilterState.appSelection(): SearchSelection = SearchSelection(
    SearchItemKind.valueOf(type.name), when (uploaded) {
        SearchFilterDate.ANYTIME -> SearchUploadDate.Anytime
        SearchFilterDate.TODAY -> SearchUploadDate.Today
        SearchFilterDate.THIS_WEEK -> SearchUploadDate.ThisWeek
        SearchFilterDate.THIS_MONTH -> SearchUploadDate.ThisMonth
        SearchFilterDate.THIS_YEAR -> SearchUploadDate.ThisYear
    }, SearchDuration.valueOf(duration.name), features.mapTo(mutableSetOf()) { SearchFeature.valueOf(it.name) }, SearchOrder.valueOf(order.name))

private fun SearchFilterState.distance(other: SearchFilterState): Int =
    differences(other).count { it != SearchFilterDimension.FEATURES } +
        (features - other.features).size + (other.features - features).size

private fun SearchFilterState.advances(current: SearchFilterState, target: SearchFilterState): Boolean =
    differences(current).size == 1 && distance(target) < current.distance(target) &&
        (type == current.type || type == target.type) && (uploaded == current.uploaded || uploaded == target.uploaded) &&
        (duration == current.duration || duration == target.duration) && (order == current.order || order == target.order) &&
        features.containsAll(current.features intersect target.features) && (features - current.features - target.features).isEmpty()

private fun CatalogPage.toSearchPage(query: String, context: RequestContext, cursor: String?): AppSearchPage {
    val signedIn = context.signedIn
    fun PreparedMediaItem.result(): SearchResult {
        val source = item
        return SearchResult(source.id, source.title.orEmpty(), displayByline.author.name.orEmpty(),
            source.channelId.orEmpty(), source.viewCount.orEmpty(), source.published.orEmpty(),
            source.duration.orEmpty(), source.thumbnail.orEmpty(), if (source.live) "LIVE" else null,
            source.progressPercent?.div(100f), avatar = displayByline.author.avatar?.select(96, 96)?.url,
            notInterestedToken = source.notInterestedToken()?.takeIf { signedIn },
            dontRecommendToken = source.dontRecommendToken()?.takeIf { signedIn },
            menuEndpoint = source.menuEndpoint?.takeIf { signedIn }?.let { FeedMenuEndpoint(it.panelId, it.params) },
            feedbackGeneration = context.generation.takeIf { signedIn })
    }
    val blockedIds = if (groups.isEmpty()) emptySet() else buildSet {
        val keepIds = HashSet<String>()
        groups.forEach { group ->
            val irrelevant = SearchRelevance.isIrrelevantShelfTitle(group.title)
            val matchesQuery = SearchRelevance.relevanceScore(query, group.title) > 0f ||
                group.items.any { SearchRelevance.relevanceScore(query, it.item.title, it.displayByline.author.name) > 0f }
            val onlyShorts = group.items.isNotEmpty() && group.items.all { it.item.kind == "short" }
            if (!irrelevant && (group.title.isNullOrBlank() || matchesQuery || onlyShorts)) {
                group.items.forEach { keepIds += it.item.id }
            }
        }
        groups.forEach { group ->
            if (SearchRelevance.isIrrelevantShelfTitle(group.title)) {
                group.items.forEach { if (it.item.id !in keepIds) add(it.item.id) }
            } else if (!group.title.isNullOrBlank()) {
                val matchesQuery = SearchRelevance.relevanceScore(query, group.title) > 0f ||
                    group.items.any { SearchRelevance.relevanceScore(query, it.item.title, it.displayByline.author.name) > 0f }
                val onlyShorts = group.items.isNotEmpty() && group.items.all { it.item.kind == "short" }
                if (!matchesQuery && !onlyShorts) {
                    group.items.forEach { if (it.item.id !in keepIds) add(it.item.id) }
                }
            }
        }
    }
    val visibleItems = if (blockedIds.isEmpty()) items else items.filterNot { it.item.id in blockedIds }
    return AppSearchPage(query, visibleItems.filter { it.item.kind == "video" }.map { it.result() },
        visibleItems.filter { it.item.kind == "playlist" }.map(PreparedMediaItem::playlistSummary),
        visibleItems.filter { it.item.kind == "channel" }.map { SearchChannel(it.item.id, it.item.title.orEmpty(), "", "", it.item.thumbnail.orEmpty()) },
        visibleItems.filter { it.item.kind == "short" }.map { it.result() }, cursor)
}
