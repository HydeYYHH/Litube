package com.hhst.youtubelite.search.domain

import com.hhst.youtubelite.core.VerificationRequired
import com.hhst.youtubelite.home.domain.FeedMenuEndpoint
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.playlist.domain.PlaylistSummary
import kotlinx.coroutines.flow.flow


data class SearchPage(val query: String, val results: List<SearchResult>,
    val playlists: List<PlaylistSummary> = emptyList(),
    val channels: List<SearchChannel> = emptyList(),
    val shorts: List<SearchResult> = emptyList(),
    val nextCursor: String? = null,
    val filterGroups: List<SearchFilterGroup> = emptyList(),
    val appliedFilters: SearchFilters? = null,
    val music: List<MusicEntry> = emptyList(),
    val sources: List<SearchSource> = emptyList(), val accumulated: Boolean = false)

data class SearchSource(
    val id: String,
    val failed: Boolean,
    val retry: String?,
    val loading: Boolean = false,
    val verification: VerificationRequired? = null,
)

data class SearchFilterOption(val id: String?, val title: String, val selected: Boolean, val available: Boolean,
    val kind: SearchItemKind? = null, val selection: SearchSelection? = null, val feature: SearchFeature? = null)
enum class SearchDimension { TYPE, UPLOAD_DATE, DURATION, FEATURES, ORDER }
data class SearchFilterGroup(val title: String, val options: List<SearchFilterOption>, val dimension: SearchDimension? = null)

data class SearchChannel(val id: String, val name: String, val handle: String, val subscribers: String, val artwork: String)

/** Completes partial renderers without rolling back resolved fields or menu capabilities. */
fun SearchResult.withMissingDisplayFrom(other: SearchResult): SearchResult = copy(
    title = title.ifBlank { other.title }, channel = channel.ifBlank { other.channel },
    channelId = channelId.ifBlank { other.channelId }, views = views.ifBlank { other.views },
    age = age.ifBlank { other.age }, duration = duration.ifBlank { other.duration },
    artwork = artwork.ifBlank { other.artwork },
    avatar = avatar?.takeIf(String::isNotBlank) ?: other.avatar?.takeIf(String::isNotBlank),
    viewCount = viewCount ?: other.viewCount,
)

data class SearchResult(
    val id: String,
    val title: String,
    val channel: String,
    val channelId: String,
    val views: String,
    val age: String,
    val duration: String,
    val artwork: String,
    val badge: String? = null,
    val progress: Float? = null,
    /** Fixture-only age used by the upload-date filter; production data would carry this separately. */
    val uploadedDays: Int? = null,
    val avatar: String? = null,
    /** Blank until a signed-in session maps the feedback tokens for this generation. */
    val notInterestedToken: String? = null,
    val dontRecommendToken: String? = null,
    /** Deferred get_panel endpoint; read on menu open, never preloaded. */
    val menuEndpoint: FeedMenuEndpoint? = null,
    /** Identity generation the feedback tokens were captured for; guards writes against switches. */
    val feedbackGeneration: Long? = null,
    val viewCount: Long? = null,
)

enum class SearchResultType(val label: String) { All("All"), Videos("Videos"), Songs("Songs"), Albums("Albums"), Artists("Artists"), Channels("Channels"), Playlists("Playlists"), Podcasts("Podcasts"), Episodes("Episodes"), Shorts("Shorts") }

enum class SearchUploadDate(val label: String, val maxAgeDays: Int?) {
    Anytime("Anytime", null),
    Today("Today", 1),
    ThisWeek("This week", 7),
    ThisMonth("This month", 31),
    ThisYear("This year", 365),
}

data class SearchFilters(
    val type: SearchResultType = SearchResultType.All,
    val uploaded: SearchUploadDate = SearchUploadDate.Anytime,
    val selection: SearchSelection? = null,
)

enum class SearchItemKind { ALL, VIDEO, CHANNEL, PLAYLIST, MOVIE, SHORTS }
enum class SearchDuration { ANY, UNDER_THREE_MINUTES, THREE_TO_TWENTY_MINUTES, OVER_TWENTY_MINUTES }
enum class SearchOrder { RELEVANCE, POPULARITY }
enum class SearchFeature { LIVE, HD, FOUR_K, SUBTITLES, CREATIVE_COMMONS, THREE_D, THREE_SIXTY, VR180, LOCATION, HDR, PURCHASED }
data class SearchSelection(val type: SearchItemKind = SearchItemKind.ALL,
    val uploaded: SearchUploadDate = SearchUploadDate.Anytime,
    val duration: SearchDuration = SearchDuration.ANY,
    val features: Set<SearchFeature> = emptySet(),
    val order: SearchOrder = SearchOrder.RELEVANCE)

/** Menu rows measured on the ordinary-video action sheet. Non-share rows stay typed requests. */
enum class SearchVideoMenuAction(val label: String) {
    Queue("Add to queue"), Download("Download"),
    WatchLater("Save to Watch later"),
    SaveToPlaylist("Save to playlist"),
    Share("Share"),
    NotInterested("Not interested"),
    DontRecommend("Don't recommend channel"),
}

sealed interface SearchOverlay {
    data object None : SearchOverlay
    data object Search : SearchOverlay
    data class ItemMenu(val videoId: String) : SearchOverlay
    data class PlaylistMenu(val playlistId: String) : SearchOverlay
}

interface SearchRepository {
    /** Display metadata for cards whose search renderer omitted fields. */
    suspend fun metadata(result: SearchResult): SearchResult = result
    suspend fun next(query: String, filters: SearchFilters, cursor: String): SearchPage = SearchPage(query, emptyList())
    suspend fun search(query: String, filters: SearchFilters = SearchFilters()): SearchPage
    fun searchUpdates(query: String, filters: SearchFilters) = flow { emit(search(query, filters)) }
    /** Selects only a capability issued by this repository for this query and session. */
    suspend fun selectFilter(query: String, optionId: String): SearchPage = throw UnsupportedOperationException("search_filters_unavailable")
    suspend fun selectFilter(query: String, optionId: String, expected: SearchFilters): SearchPage =
        selectFilter(query, optionId)

    /** Resolves menu feedback capabilities for one card; results without an endpoint return unchanged. */
    suspend fun menu(result: SearchResult): SearchResult = result

    suspend fun feedback(result: SearchResult, action: SearchVideoMenuAction) {}
}

sealed interface SearchContent {
    data object Loading : SearchContent
    data class Results(val page: SearchPage, val loadingMore: Boolean = false, val loadMoreFailed: Boolean = false,
        val emptyAutoLoads: Int = 0) : SearchContent {
        val automaticPagingPaused: Boolean get() = emptyAutoLoads >= 3
    }
    data class Empty(val query: String) : SearchContent
    data object Failed : SearchContent
}

data class SearchUiState(
    val query: String = "",
    val content: SearchContent = SearchContent.Loading,
    val signedInPreview: Boolean = true,
    val overlay: SearchOverlay = SearchOverlay.None,
    val draftQuery: String = query,
    val filters: SearchFilters = SearchFilters(),
    val filtersOpen: Boolean = false,
    /** Production mode: account writes run in the ViewModel and the feedback-only menu rows hide. */
    val live: Boolean = false,
    /** Deferred get_panel read in flight. */
    val menuLoading: Boolean = false,
    /** The get_panel read failed; the sheet offers one retry row. */
    val menuFailed: Boolean = false,
    /** Confirmed subscription state per channel, applied only after the server confirms. */
    val subscriptions: Map<String, Boolean> = emptyMap(),
    val subscriptionsPending: Set<String> = emptySet(),
    /** Read returned a `/sorry` traffic challenge; loaded rows stay visible. */
    val verification: VerificationRequired? = null,
    val filterGroups: List<SearchFilterGroup> = emptyList(),
    val refreshing: Boolean = false,
) {
    val searchOpen: Boolean get() = overlay == SearchOverlay.Search
}

enum class SearchDestination(val label: String) {
    Home("Home"), Music("Music"), Shorts("Shorts"), Subscriptions("Subscriptions"), You("You"),
}

sealed interface SearchNavigationRequest {
    data class Music(val entry: MusicEntry, val menu: Boolean = false) : SearchNavigationRequest
    data class Watch(val videoId: String) : SearchNavigationRequest
    data class Shorts(val itemId: String) : SearchNavigationRequest
    data class Subscribe(val channelId: String) : SearchNavigationRequest
    data class Channel(val channelId: String) : SearchNavigationRequest
    data class Destination(val destination: SearchDestination) : SearchNavigationRequest
    data class ItemMenu(val videoId: String) : SearchNavigationRequest
    data class MenuAction(val videoId: String, val action: SearchVideoMenuAction) : SearchNavigationRequest
    data class Share(val videoId: String) : SearchNavigationRequest
    data class Playlist(val playlistId: String) : SearchNavigationRequest
    data class SharePlaylist(val playlistId: String) : SearchNavigationRequest
    data class OpenVerification(val challengeUrl: String) : SearchNavigationRequest
    data object Filters : SearchNavigationRequest
    data object VoiceSearch : SearchNavigationRequest
    data object PageMenu : SearchNavigationRequest
}

sealed interface SearchAction {
    /** Visible rows plus a small look-ahead window, scoped to their search. */
    data class VisibleResults(val query: String, val filters: SearchFilters, val videoIds: List<String>) : SearchAction
    data object OpenSearch : SearchAction
    data object CloseSearch : SearchAction
    data class QueryChanged(val query: String) : SearchAction
    data class SubmitSearch(val query: String) : SearchAction
    data class OpenResult(val videoId: String) : SearchAction
    data class OpenPlaylist(val playlistId: String) : SearchAction
    data class OpenPlaylistMenu(val playlistId: String) : SearchAction
    data object SharePlaylist : SearchAction
    data class Subscribe(val channelId: String) : SearchAction
    data class OpenChannel(val channelId: String) : SearchAction
    data class SelectDestination(val destination: SearchDestination) : SearchAction
    data class OpenItemMenu(val videoId: String) : SearchAction
    data class MenuAction(val action: SearchVideoMenuAction) : SearchAction
    data object CloseItemMenu : SearchAction
    data object OpenFilters : SearchAction
    data object CloseFilters : SearchAction
    data class SelectResultType(val type: SearchResultType) : SearchAction
    data class SelectUploadDate(val date: SearchUploadDate) : SearchAction
    data class RemoveFeature(val feature: SearchFeature) : SearchAction
    data class SelectFilter(val optionId: String) : SearchAction
    data object ResetFilters : SearchAction
    data object VoiceSearch : SearchAction
    data object OpenPageMenu : SearchAction
    data object DismissVerification : SearchAction
    data class OpenVerification(val challengeUrl: String) : SearchAction
    data class RetrySource(val cursor: String) : SearchAction
    data class OpenMusic(val entry: MusicEntry) : SearchAction
    data class MusicMenu(val entry: MusicEntry) : SearchAction
    data object LoadMore : SearchAction
    data object AutomaticLoadMore : SearchAction
    data object Retry : SearchAction
}

object SearchResultsLayout {
    const val TOP_BAR_HEIGHT = 48f
    const val NAVIGATION_HEIGHT = 56f

    const val FILTER_BAR_PADDING = 12f
    const val FILTER_BAR_HEIGHT = 48f
    const val FILTER_GROUP_HEIGHT = 32f
    const val FILTER_TYPE_MIN_WIDTH = 0f
    const val FILTER_DATE_MIN_WIDTH = 0f
    const val FILTER_GROUP_GAP = 8f
    const val FILTER_GROUP_RADIUS = 8f
    const val FILTER_GROUP_PADDING = 10f
    const val FILTER_ICON_SIZE = 24f
    const val FILTER_TEXT_SIZE = 14f
    const val FILTER_LINE_HEIGHT = 48f
    const val FILTER_DIVIDER_ALPHA = 0.2f

    const val COLUMN_MAX_WIDTH = 840f

    const val FULL_BLEED_MAX_WIDTH = 550f

    const val LIST_THUMBNAIL_WIDTH = 200f
    const val LIST_THUMBNAIL_HEIGHT = 112f
    const val LIST_ITEM_SPACING = 12f
    const val STACKED_ITEM_SPACING = 24f

    const val DETAILS_MIN_HEIGHT = 51f

    const val BADGE_INSET = 8f
    const val LIST_BADGE_INSET = 5f

    fun listLockup(width: Float, height: Float): Boolean =
        width >= 416f && width > height && (width * 9f >= height * 13f || width >= 931f)

    fun columnWidth(width: Float): Float = minOf(width, COLUMN_MAX_WIDTH)

    fun columnInset(width: Float): Float = ((width - columnWidth(width)) / 2f).coerceAtLeast(0f)

    fun fullBleed(width: Float): Boolean = width < FULL_BLEED_MAX_WIDTH

    fun stackedThumbnailInset(width: Float, height: Float = Float.MAX_VALUE): Float =
        if (width < 300f) 8f else if (width <= 330f || !fullBleed(width) || width > height) 12f else 0f

    fun stackedThumbnailWidth(width: Float, height: Float = Float.MAX_VALUE): Float =
        columnWidth(width) - stackedThumbnailInset(width, height) * 2f

    fun detailsStart(width: Float): Float = if (width in 300f..330f) 24f else 12f

    fun detailsEnd(width: Float, height: Float): Float =
        if (width in 331f..<FULL_BLEED_MAX_WIDTH && width <= height) 0f else 12f

    fun stackedThumbnailHeight(width: Float, height: Float = Float.MAX_VALUE): Float =
        if (width < 300f) (width - 16f) * 9f / 16f
        else (columnWidth(width) - if (width > height && width > 330f) 48f else 24f) * 9f / 16f +
            if (fullBleed(width) && width <= height) 13f else 0f

    fun stackedThumbnailRadius(width: Float, height: Float = Float.MAX_VALUE): Float =
        if (fullBleed(width) || width > height) 0f else 12f

    fun stackedMenuSize(width: Float, height: Float = Float.MAX_VALUE): Float =
        if (fullBleed(width) || width > height && width < 931f) 48f else 40f

    fun menuSize(width: Float, height: Float): Float =
        stackedMenuSize(width, height)

    fun listTopInset(width: Float): Float = if (fullBleed(width)) 0f else 12f

    fun itemSpacing(width: Float, height: Float): Float =
        if (listLockup(width, height)) LIST_ITEM_SPACING else STACKED_ITEM_SPACING
}
