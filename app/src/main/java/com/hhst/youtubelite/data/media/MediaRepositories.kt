package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.home.domain.FeedMenuEndpoint
import com.hhst.youtubelite.watch.domain.*
import com.hhst.youtubelite.watch.domain.WatchPage as AppWatchPage
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import com.liskovsoft.youtubeapi.videoinfo.V2.WatchPage as CoreWatchPage
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MediaWatchRepository(
    private val client: MediaClient,
    private val shared: SharedWatchReads? = null,
    private val privateBrowsing: () -> Boolean = MediaSession::privateBrowsing,
    private val prefetchScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : WatchRepository {
    private val menus = DeferredMenuCache()
    private val prefetchLock = Any()
    private var prefetchVideoId: String? = null
    private var prefetchJob: Job? = null
    private data class RelatedCursor(val videoId: String, val scope: String, val generation: Long, val token: String)
    private val relatedCursors = LinkedHashMap<String, RelatedCursor>(16, .75f, true)
    override suspend fun watch(videoId: String): AppWatchPage = readWatch(videoId, fresh = false)
    override suspend fun watchFresh(videoId: String): AppWatchPage = readWatch(videoId, fresh = true)

    /** Speculative single-flight `/next` warm-up on video card ACTION_DOWN; reuses [SharedWatchReads] so opening WatchActivity joins the in-flight read instead of starting a cold `/next` 150-250 ms later. */
    fun prefetchWatch(videoId: String) {
        val reads = shared ?: return
        if (videoId.isBlank() || privateBrowsing()) return
        synchronized(prefetchLock) {
            if (prefetchVideoId == videoId && prefetchJob?.isActive == true) return
            prefetchJob?.cancel()
            prefetchVideoId = videoId
            prefetchJob = prefetchScope.launch {
                try {
                    client.readBackgroundIdempotent { context, http ->
                        if (privateBrowsing()) return@readBackgroundIdempotent
                        if (reads.joinOrRecent(videoId, context, windowMs = 15_000L) != null) return@readBackgroundIdempotent
                        reads.prepare(videoId, context, http, fresh = false) { id, ctx, transport ->
                            loadWatchLight(id, ctx, http = transport)
                        }
                    }
                } catch (_: CancellationException) {
                } catch (_: Throwable) {
                    // Speculative only; WatchViewModel loads normally on open.
                }
            }
        }
    }

    internal suspend fun awaitPrefetch() {
        val job = synchronized(prefetchLock) { prefetchJob }
        job?.join()
    }

    private suspend fun readWatch(videoId: String, fresh: Boolean): AppWatchPage = try {
        readWatchOnce(videoId, fresh)
    } catch (error: MediaException) {
        if (!client.isRetryableTransport(error.failure)) throw error
        delay(250L)
        readWatchOnce(videoId, fresh = true)
    }

    private suspend fun readWatchOnce(videoId: String, fresh: Boolean): AppWatchPage {
        val (page, preparedDetails) = client.readTogether(
            { context, http ->
                if (shared != null)
                    shared.prepare(videoId, context, http, fresh) { id, ctx, httpClient ->
                        loadWatchLight(id, ctx, http = httpClient)
                    }
                else SharedWatchReads.Prepared.Ready(loadWatchLight(videoId, context, http = http))
            },
            { context, http ->
                shared?.preparePlayerDetails(videoId, context, fresh)
                    ?: SharedWatchReads.PreparedDetails.Ready(loadPlayerDetails(videoId, context, http).value)
            },
            { pending, context ->
                val result = if (shared == null) (pending as SharedWatchReads.Prepared.Ready).result
                else shared.await(pending,
                    retry = { client.requestInSession(context) { ctx, http ->
                        shared.prepare(videoId, ctx, http, fresh) { id, captured, transport ->
                            loadWatchLight(id, captured, http = transport)
                        }
                    } },
                    validate = { client.publishInSession(context) { Unit } })
                result.requireValue() to context
            },
        )
        val (core, context) = page
        // Joining a playback resolve never occupies an HTTP worker or owns its cancellation.
        val initialDetails = when (preparedDetails) {
            is SharedWatchReads.PreparedDetails.Ready -> preparedDetails.value
            is SharedWatchReads.PreparedDetails.Waiting -> preparedDetails.response.await()?.let { details ->
                client.publishInSession(context) { details }
            } ?: client.requestInSession(context) { captured, http -> loadPlayerDetails(videoId, captured, http).value }
        }
        return core.toAppWatchPage(videoId, initialDetails, context.generation, context.signedIn)
            .copy(nextKey = issueCursor(videoId, context, core.nextKey))
    }
    override suspend fun menu(video: WatchRelated): WatchRelated {
        val endpoint = video.menuEndpoint ?: video.feedbackGeneration?.let { recommendationMenuEndpoint(video.id) } ?: return video
        return client.readIdempotent { context, http ->
            if (!context.signedIn || video.feedbackGeneration != context.generation)
                throw CancellationException("Session changed")
            val key = DeferredMenuCache.Key(context.accountId, context.onBehalfOfUser, context.generation, video.id, endpoint)
            val capabilities = menus.get(key) ?: loadMenu(MenuEndpoint(endpoint.panelId, endpoint.params), context, http)
                .requireValue().let { actions ->
                    DeferredMenuCache.Capabilities(System.currentTimeMillis(),
                        actions.firstOrNull { it.kind == MenuActionKind.NotInterested }?.kindToken,
                        actions.firstOrNull { it.kind == MenuActionKind.DontRecommendChannel }?.kindToken)
                }.also { menus.put(key, it) }
            video.copy(notInterestedToken = capabilities.notInterested, dontRecommendToken = capabilities.dontRecommend,
                feedbackGeneration = context.generation)
        }
    }
    override suspend fun next(videoId: String, cursor: String): RelatedPage = client.read { context, http ->
        val continuation = synchronized(relatedCursors) {
            val issued = relatedCursors[cursor]
                ?: throw MediaException(RequestError(RequestFailure.INVALID, "related_cursor_invalid"))
            if (issued.videoId != videoId)
                throw MediaException(RequestError(RequestFailure.INVALID, "related_cursor_invalid"))
            if (issued.generation != context.generation || issued.scope != context.ledgerScope())
                throw CancellationException("Session changed")
            issued.token
        }
        val page = loadWatch(videoId, context, continuation = continuation, http = http).requireValue()
        RelatedPage(page.related.filter { it.kind == "video" }.map { it.watchRelated(context.generation.takeIf { context.signedIn }) },
            issueCursor(videoId, context, page.nextKey))
    }

    private fun issueCursor(videoId: String, context: RequestContext, token: String?): String? {
        if (token == null) return null
        return synchronized(relatedCursors) {
            val cursor = "watch-next:${UUID.randomUUID()}"
            relatedCursors[cursor] = RelatedCursor(videoId, context.ledgerScope(), context.generation, token)
            while (relatedCursors.size > 128) relatedCursors.remove(relatedCursors.keys.first())
            cursor
        }
    }
    override suspend fun feedback(video: WatchRelated, action: WatchVideoMenuAction) = client.write(invalidateKeys = null) { context, http ->
        if (!context.signedIn) throw SignInRequiredException()
        val token = when (action) {
            WatchVideoMenuAction.NotInterested -> video.notInterestedToken
            WatchVideoMenuAction.DontRecommend -> video.dontRecommendToken
            else -> null
        }
        if (token.isNullOrBlank() || video.feedbackGeneration != context.generation) throw UnconfirmedActionException()
        sendFeedback(token, context, http).requireValue()
        shared?.clear()
        Unit
    }
}

private val CANONICAL_CHANNEL_PATTERN = Regex("UC[A-Za-z0-9_-]{22}")
private val VIEW_MAGNITUDE_PATTERN = Regex("([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*([KMB]?)", RegexOption.IGNORE_CASE)

internal fun CoreWatchPage.toAppWatchPage(id: String, details: PlayerDetails?, generation: Long? = null, feedbackAllowed: Boolean = false): AppWatchPage {
    fun String?.present() = this?.takeIf { it.isNotBlank() }
    val title = title.present() ?: details?.title.present()
        ?: throw MediaException(RequestError(RequestFailure.PARSE, "missing_video_details"))
    val ownerId = channelId.present()
    val playerOwnerId = details?.channelId.present()
    val broadcaster = ownerId?.takeIf(CANONICAL_CHANNEL_PATTERN::matches)
        ?: playerOwnerId?.takeIf(CANONICAL_CHANNEL_PATTERN::matches) ?: ownerId ?: playerOwnerId.orEmpty()
    return AppWatchPage(WatchVideo(id, title,
        author.present() ?: details?.author.orEmpty(), "", broadcaster,
        details?.thumbnail.orEmpty(), "", viewCount.orEmpty(),
        published.present() ?: details?.published?.substringBefore('T').orEmpty(), commentCount.orEmpty(), WatchComment("", "", ""),
        description.present() ?: details?.description.orEmpty(), details?.live == true,
        rating = when (rating) { "LIKE" -> VideoRating.Like; "DISLIKE" -> VideoRating.Dislike; else -> VideoRating.None },
        subscribed = subscribed == true, avatar = authorThumbnail.orEmpty(), commentsStatus = WatchCommentsStatus.Loading,
        tracking = details?.tracking, chatKey = chatKey, sessionGeneration = generation,
        viewCount = details?.viewCount?.takeIf { it >= 0 }),
        related.filter { it.kind == "video" }.map { it.watchRelated(generation.takeIf { feedbackAllowed }) }, nextKey)

}

private fun MediaItem.watchRelated(generation: Long? = null) = WatchRelated(id, title.orEmpty(), author.orEmpty(),
    channelId.orEmpty(), viewCount.orEmpty(), published.orEmpty(), duration.orEmpty(), thumbnail.orEmpty(),
    progress = progressPercent?.div(100f), avatar = authorThumbnail.orEmpty(),
    notInterestedToken = notInterestedToken().takeIf { generation != null },
    dontRecommendToken = dontRecommendToken().takeIf { generation != null }, feedbackGeneration = generation,
    menuEndpoint = menuEndpoint?.takeIf { generation != null }?.let {
        FeedMenuEndpoint(it.panelId, it.params)
    }, live = live)

class MediaVoteRepository(private val client: MediaClient) : VoteCountRepository {
    override suspend fun counts(videoId: String): VoteCounts = client.readCached("votes:$videoId", ttlMs = 120_000L) {
        client.read { _, http ->
            val votes = loadDislikes(videoId, http).requireValue()
            if (votes.deleted) VoteCounts(null, null)
            else VoteCounts(votes.likes?.takeIf { it >= 0 }, votes.dislikes?.takeIf { it >= 0 })
        }
    }
}

internal fun viewMagnitude(label: String?): Long {
    val match = VIEW_MAGNITUDE_PATTERN.find(label.orEmpty()) ?: return 0
    val amount = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return 0
    val scale = when (match.groupValues[2].uppercase()) { "K" -> 1e3; "M" -> 1e6; "B" -> 1e9; else -> 1.0 }
    return (amount * scale).coerceAtMost(Long.MAX_VALUE.toDouble()).toLong()
}
