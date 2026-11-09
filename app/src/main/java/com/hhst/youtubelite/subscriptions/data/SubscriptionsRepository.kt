package com.hhst.youtubelite.subscriptions.data

import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.home.domain.AppendState
import com.hhst.youtubelite.home.domain.FeedItem
import com.hhst.youtubelite.home.domain.FeedMenuAction
import com.hhst.youtubelite.library.data.SignedOutPrompts
import com.hhst.youtubelite.library.domain.SignInPrompt
import com.hhst.youtubelite.subscriptions.domain.*

interface SubscriptionsRepository {
    /** Filters the backend can actually serve; fixture builds serve everything. */
    val supportedFilters: Set<SubscriptionsFilter> get() = SubscriptionsFilter.entries.toSet()
    suspend fun subscriptions(filter: SubscriptionsFilter, continuation: String? = null): SubscriptionsPage

    /** Channel-scoped subscription feed. Production uses the channel's server filter and cursor. */
    suspend fun channelSubscriptions(channel: SubscribedChannel, filter: SubscriptionsFilter,
                                     continuation: String? = null): SubscriptionsPage {
        val page = subscriptions(filter, continuation)
        return page.copy(items = page.items.filter { it.channelId == channel.channelId })
    }

    /** Independent channel read so a guide failure cannot erase the feed. */
    suspend fun subscribedChannels(): List<SubscribedChannel> = emptyList()

    /** Paged subscribed-channel directory: the guide read first, then cursor continuations. */
    suspend fun subscribedChannelsPage(cursor: String? = null): ChannelDirectoryPage =
        ChannelDirectoryPage(subscribedChannels(), null)

    /** Resolves one card's deferred get_panel capabilities when it carries an endpoint; cards with inline tokens return unchanged. */
    suspend fun menu(video: FeedItem.Video): FeedItem.Video = video

    /** Sends the card's own feedback token for a server-classified menu operation. */
    suspend fun feedback(video: FeedItem.Video, action: FeedMenuAction) {}
}

enum class SubscriptionsFilter(val chip: SubscriptionsChip) {
    All(SubscriptionsChip.All), Today(SubscriptionsChip.Today), ContinueWatching(SubscriptionsChip.ContinueWatching),
    Unwatched(SubscriptionsChip.Unwatched), Live(SubscriptionsChip.Live), Posts(SubscriptionsChip.Posts);

    companion object { fun from(chip: SubscriptionsChip) = entries.firstOrNull { it.chip == chip } ?: All }
}

enum class SubscriptionsScenario(val argument: String) {
    Content("content"), Loading("loading"), Error("error"), PaginationLoading("pagination-loading"), PaginationError("pagination-error");

    fun initialContent(prompt: SignInPrompt): SubscriptionsContent = when (this) {
        Loading -> SubscriptionsContent.Loading
        Error -> SubscriptionsContent.Failed
        PaginationLoading -> SubscriptionsContent.Feed(page(null), AppendState.Loading)
        PaginationError -> SubscriptionsContent.Feed(page(null), AppendState.Failed)
        Content -> SubscriptionsContent.Feed(page("fixture-page-2"))
    }

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.argument == value } ?: Content
        fun page(nextKey: String?) = ContentSource.fixtureCatalog?.subscriptionsSamplePage(nextKey)
            ?: SubscriptionsPage(emptyList(), emptyList(), nextKey = nextKey)
    }
}

fun subscriptionsSignedOutPrompt(): SignInPrompt = SignedOutPrompts.forContent("subscriptions")
