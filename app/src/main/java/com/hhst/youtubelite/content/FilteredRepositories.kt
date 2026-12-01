package com.hhst.youtubelite.content

import com.hhst.youtubelite.comments.domain.CommentActions
import com.hhst.youtubelite.comments.domain.CommentMutation
import com.hhst.youtubelite.comments.domain.CommentNavigationRequest
import com.hhst.youtubelite.comments.domain.CommentSort
import com.hhst.youtubelite.comments.domain.CommentTarget
import com.hhst.youtubelite.comments.domain.CommentThread
import com.hhst.youtubelite.comments.domain.CommentsPage
import com.hhst.youtubelite.comments.domain.CommentsRepository
import com.hhst.youtubelite.comments.domain.RepliesPage
import com.hhst.youtubelite.data.media.MediaCommentsRepository
import com.hhst.youtubelite.data.media.MediaPostRepository
import com.hhst.youtubelite.home.domain.HomePage
import com.hhst.youtubelite.home.domain.HomeRepository
import com.hhst.youtubelite.post.domain.ChannelPostsPage
import com.hhst.youtubelite.post.domain.PostActions
import com.hhst.youtubelite.post.domain.PostDetail
import com.hhst.youtubelite.post.domain.PostIdentity
import com.hhst.youtubelite.post.domain.PostRepository
import com.hhst.youtubelite.saves.domain.SaveRepository
import com.hhst.youtubelite.search.domain.SearchFilters
import com.hhst.youtubelite.search.domain.SearchPage
import com.hhst.youtubelite.search.domain.SearchRepository
import com.hhst.youtubelite.search.domain.SearchResult
import com.hhst.youtubelite.shorts.data.ShortsRepository
import com.hhst.youtubelite.shorts.domain.ShortsPage
import com.hhst.youtubelite.watch.domain.RelatedPage
import com.hhst.youtubelite.watch.domain.VideoRating
import com.hhst.youtubelite.watch.domain.WatchComment
import com.hhst.youtubelite.watch.domain.WatchCommentsStatus
import com.hhst.youtubelite.watch.domain.WatchPage
import com.hhst.youtubelite.watch.domain.WatchRepository

class FilteredHomeRepository(private val source: HomeRepository) : HomeRepository by source {
    override suspend fun loadHome(filter: String, continuation: String?): HomePage = pages(source.loadHome(filter, continuation), filter)
    private suspend fun pages(page: HomePage, selection: String) = keywordPages(page, { it.nextKey }, { it.items.isNotEmpty() },
        { it.copy(items = it.items.mapNotNull(KeywordContent::feed), messages = it.messages.filterNot { text -> KeywordFilters.blocks(text) }) },
        { a, b -> a.copy(items = a.items + b.items, nextKey = b.nextKey, messages = (a.messages + b.messages).distinct()) },
        { source.loadHome(selection, it) })
}

class FilteredSearchRepository(private val source: SearchRepository) : SearchRepository by source {
    override suspend fun search(query: String, filters: SearchFilters) = pages(source.search(query, filters), query, filters)
    override suspend fun next(query: String, filters: SearchFilters, cursor: String) = pages(source.next(query, filters, cursor), query, filters)
    override suspend fun selectFilter(query: String, optionId: String): SearchPage {
        val page = source.selectFilter(query, optionId)
        return pages(page, query, page.appliedFilters ?: SearchFilters())
    }
    override suspend fun metadata(result: SearchResult): SearchResult = source.metadata(result).also {
        if (!KeywordContent.allows(it)) throw KeywordFilteredContentException()
    }
    private suspend fun pages(page: SearchPage, query: String, filters: SearchFilters) = keywordPages(page, { it.nextCursor },
        { it.results.isNotEmpty() || it.shorts.isNotEmpty() || it.channels.isNotEmpty() || it.playlists.isNotEmpty() },
        { it.copy(results = it.results.filter(KeywordContent::allows), shorts = it.shorts.filter(KeywordContent::allows),
            channels = it.channels.filter(KeywordContent::allows), playlists = it.playlists.filter(KeywordContent::allows)) },
        { a, b -> a.copy(results = a.results + b.results, shorts = a.shorts + b.shorts, channels = a.channels + b.channels,
            playlists = a.playlists + b.playlists, nextCursor = b.nextCursor) },
        { source.next(query, page.appliedFilters ?: filters, it) })
}

class FilteredShortsRepository(private val source: ShortsRepository) : ShortsRepository by source {
    override suspend fun shorts() = pages(source.shorts())
    override suspend fun shortsNext(cursor: String) = pages(source.shortsNext(cursor))
    override suspend fun hydrate(itemId: String) = source.hydrate(itemId)?.also {
        if (!KeywordContent.allows(it.item) || KeywordFilters.blocks(it.description)) throw KeywordFilteredContentException()
    }
    private suspend fun pages(page: ShortsPage) = keywordPages(page, { it.nextKey }, { it.items.isNotEmpty() },
        { it.copy(items = it.items.filter(KeywordContent::allows)) },
        { a, b -> a.copy(items = a.items + b.items, nextKey = b.nextKey, readReference = a.readReference ?: b.readReference) },
        source::shortsNext)
}

class FilteredCommentsRepository(private val source: MediaCommentsRepository) : CommentsRepository by source, CommentActions by source {
    override suspend fun comments(target: CommentTarget, sort: CommentSort, cursor: String?): CommentsPage =
        keywordPages(source.comments(target, sort, cursor), { it.nextCursor }, { it.threads.isNotEmpty() },
            { it.copy(threads = it.threads.mapNotNull(KeywordContent::thread)) },
            { a, b -> a.copy(threads = a.threads + b.threads, nextCursor = b.nextCursor) },
            { source.comments(target, sort, it) })
    override suspend fun comments(videoId: String, sort: CommentSort, cursor: String?) = comments(CommentTarget.Video(videoId), sort, cursor)
    override suspend fun repliesPage(target: CommentTarget, thread: CommentThread, cursor: String?): RepliesPage {
        if (!KeywordContent.allows(thread)) throw KeywordFilteredContentException()
        return keywordPages(source.repliesPage(target, thread, cursor), { it.nextCursor }, { it.replies.isNotEmpty() },
            { it.copy(replies = it.replies.filter(KeywordContent::allows)) },
            { a, b -> a.copy(replies = a.replies + b.replies, nextCursor = b.nextCursor) },
            { source.repliesPage(target, thread, it) })
    }
    override suspend fun perform(request: CommentNavigationRequest): CommentMutation = source.perform(request).let {
        it.copy(comment = it.comment?.let(KeywordContent::thread))
    }
}

class FilteredSaveRepository(private val source: SaveRepository) : SaveRepository by source {
    override suspend fun choices(videoId: String) = source.choices(videoId).filterNot { KeywordFilters.blocks(it.title) }
}

class FilteredPostRepository(private val source: MediaPostRepository) : PostRepository by source, PostActions by source {
    override suspend fun post(identity: PostIdentity) = source.post(identity)?.checked()
    override suspend fun rate(identity: PostIdentity, rating: VideoRating, previous: VideoRating) = source.rate(identity, rating, previous).checked()
    override suspend fun vote(identity: PostIdentity, option: Int, selected: Boolean) = source.vote(identity, option, selected).checked()
    override suspend fun channelPosts(channelId: String) = pages(source.channelPosts(channelId), channelId)
    override suspend fun channelPostsNext(channelId: String, cursor: String) = pages(source.channelPostsNext(channelId, cursor), channelId)
    private suspend fun pages(page: ChannelPostsPage, channelId: String) = keywordPages(page, { it.nextKey }, { it.posts.isNotEmpty() },
        { it.copy(posts = it.posts.filter(KeywordContent::allows)) },
        { a, b -> a.copy(posts = a.posts + b.posts, nextKey = b.nextKey) }, { source.channelPostsNext(channelId, it) })
    private fun PostDetail.checked() = also { if (!KeywordContent.allows(it)) throw KeywordFilteredContentException() }
}

class FilteredWatchRepository(private val source: WatchRepository) : WatchRepository by source {
    override suspend fun watch(videoId: String) = pages(source.watch(videoId), videoId)
    override suspend fun watchFresh(videoId: String) = pages(source.watchFresh(videoId), videoId)
    override suspend fun next(videoId: String, cursor: String): RelatedPage = keywordPages(source.next(videoId, cursor),
        { it.nextKey }, { it.items.isNotEmpty() }, { it.copy(items = it.items.filter(KeywordContent::allows)) },
        { a, b -> a.copy(items = a.items + b.items, nextKey = b.nextKey) }, { source.next(videoId, it) })
    private suspend fun pages(page: WatchPage, videoId: String): WatchPage {
        val video = page.video
        if (KeywordFilters.blocks(video.title, video.channel, video.handle, video.description, video.likes, video.views,
                video.age, video.commentCount)) throw KeywordFilteredContentException()
        val top = video.topComment
        val visibleVideo = if (KeywordFilters.blocks(top.author, top.text)) video.copy(topComment = WatchComment("", "", ""),
            commentsStatus = WatchCommentsStatus.Empty) else video
        return keywordPages(page.copy(video = visibleVideo), { it.nextKey }, { it.related.isNotEmpty() },
            { it.copy(related = it.related.filter(KeywordContent::allows)) },
            { a, b -> a.copy(related = a.related + b.related, nextKey = b.nextKey) }, { cursor ->
                source.next(videoId, cursor).let { page.copy(video = visibleVideo, related = it.items, nextKey = it.nextKey) }
            })
    }
}
