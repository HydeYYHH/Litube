package com.hhst.youtubelite.content

import com.hhst.youtubelite.comments.domain.CommentReply
import com.hhst.youtubelite.comments.domain.CommentThread
import com.hhst.youtubelite.home.domain.FeedItem
import com.hhst.youtubelite.library.domain.HistoryEntry
import com.hhst.youtubelite.playlist.domain.PlaylistEntry
import com.hhst.youtubelite.playlist.domain.PlaylistSummary
import com.hhst.youtubelite.post.domain.PostDetail
import com.hhst.youtubelite.post.domain.PostSummary
import com.hhst.youtubelite.search.domain.SearchChannel
import com.hhst.youtubelite.search.domain.SearchResult
import com.hhst.youtubelite.shorts.domain.ShortItem
import com.hhst.youtubelite.subscriptions.domain.SubscribedChannel
import com.hhst.youtubelite.watch.domain.WatchRelated

object KeywordContent {
    fun allows(value: FeedItem.Video) = !KeywordFilters.blocks(value.title, value.author, value.metadata, value.age, value.duration)
    fun allows(value: PlaylistSummary) = !KeywordFilters.blocks(value.title, value.owner, value.views, value.videoCountText)
    fun allows(value: PlaylistEntry) = !KeywordFilters.blocks(value.title, value.channel, value.views, value.age, value.duration)
    fun allows(value: HistoryEntry) = !KeywordFilters.blocks(value.title, value.author, value.views, value.section, value.duration)
    fun allows(value: SearchResult) = !KeywordFilters.blocks(value.title, value.channel, value.views, value.age, value.duration, value.badge)
    fun allows(value: SearchChannel) = !KeywordFilters.blocks(value.name, value.handle, value.subscribers)
    fun allows(value: ShortItem) = !KeywordFilters.blocks(value.title, value.author, value.views, value.likes, value.comments)
    fun allows(value: SubscribedChannel) = !KeywordFilters.blocks(value.name, value.metadata)
    fun allows(value: WatchRelated) = !KeywordFilters.blocks(value.title, value.channel, value.views, value.age, value.duration, value.badge)
    fun allows(value: CommentThread) = !KeywordFilters.blocks(value.body, value.author.displayName, value.author.handle,
        value.age, value.likes, value.translation?.text)
    fun allows(value: CommentReply) = !KeywordFilters.blocks(value.body, value.author.displayName, value.author.handle,
        value.age, value.likes, value.translation?.text)
    fun allows(value: PostSummary) = !KeywordFilters.blocks(value.text, value.author.name, value.age, value.likes, value.comments,
        value.poll?.total, *value.poll?.options?.flatMap { listOf(it.text, it.percentage) }.orEmpty().toTypedArray())
    fun allows(value: PostDetail) = !KeywordFilters.blocks(value.text, value.author.name, value.age, value.likes, value.comments,
        value.poll?.total, *value.poll?.options?.flatMap { listOf(it.text, it.percentage) }.orEmpty().toTypedArray())

    fun feed(value: FeedItem): FeedItem? = when (value) {
        is FeedItem.Video -> value.takeIf(::allows)
        is FeedItem.Playlist -> value.takeIf { allows(it.summary) }
        is FeedItem.Mix -> value.takeUnless { KeywordFilters.blocks(it.title, it.authors) }
        is FeedItem.Post -> value.takeUnless { KeywordFilters.blocks(it.text, it.author, it.age, it.likes, it.comments) }
        is FeedItem.Shorts -> value.copy(videos = value.videos.filter(::allows)).takeIf { it.videos.isNotEmpty() }
    }

    fun thread(value: CommentThread): CommentThread? {
        if (!allows(value)) return null
        if (value.replies.all(::allows)) return value
        return value.copy(replies = value.replies.filter(::allows))
    }
}

/** Empty filtered pages consume a bounded number of real cursors, then retain the next cursor. */
internal suspend fun <P> keywordPages(initial: P, next: (P) -> String?, visible: (P) -> Boolean,
    filter: (P) -> P, append: (P, P) -> P, load: suspend (String) -> P): P {
    var raw = initial
    if (!KeywordFilters.state.value.rules.active) return filter(raw)
    val consumed = HashSet<String>()
    repeat(3) {
        if (visible(filter(raw))) return filter(raw)
        val cursor = next(raw) ?: return filter(raw)
        if (!consumed.add(cursor)) return filter(raw)
        raw = append(raw, load(cursor))
    }
    return filter(raw)
}
