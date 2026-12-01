package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.watch.domain.SignInRequiredException
import com.hhst.youtubelite.watch.domain.VideoActions
import com.hhst.youtubelite.watch.domain.VideoRating
import com.liskovsoft.youtubeapi.videoinfo.V2.ReadResult
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import com.liskovsoft.youtubeapi.videoinfo.V2.VideoVote
import com.liskovsoft.youtubeapi.videoinfo.V2.loadChannelSubscriptionState
import com.liskovsoft.youtubeapi.videoinfo.V2.loadVideoRatingState
import com.liskovsoft.youtubeapi.videoinfo.V2.subscribeChannel
import com.liskovsoft.youtubeapi.videoinfo.V2.voteVideo

class MediaVideoActions(
    private val client: MediaClient,
    private val onRated: ((String, VideoRating) -> Unit)? = null,
    private val onSubscribed: ((String, Boolean) -> Unit)? = null,
    private val onConfirmed: () -> Unit = {},
) : VideoActions {
    override suspend fun rate(videoId: String, rating: VideoRating, previous: VideoRating) = authorized {
        val vote = when (rating) {
            VideoRating.Like -> VideoVote.LIKE
            VideoRating.Dislike -> VideoVote.DISLIKE
            VideoRating.None -> if (previous == VideoRating.Dislike) VideoVote.UNDISLIKE else VideoVote.UNLIKE
        }
        val expected = when (rating) {
            VideoRating.Like -> "LIKE"
            VideoRating.Dislike -> "DISLIKE"
            VideoRating.None -> "INDIFFERENT"
        }
        client.desiredStateWrites.setState("video:$videoId", "rating", expected,
            invalidateKeys = { key -> key == "votes:$videoId" || key.startsWith("playlist:") ||
                key == "library:playlists" || key.startsWith("music:") && !key.startsWith("music:lyrics:") },
            write = { context, http -> DesiredStateAttempt(voteVideo(videoId, vote, context, http).requireValue(), Unit) },
            observe = { context, http ->
                val result = loadVideoRatingState(videoId, context, http = http)
                if (result.ok) ReadResult(DesiredStateRead(result.value?.takeIf { it in RATINGS }, Unit))
                else ReadResult(error = result.error)
            }, onConfirmed = {
                onRated?.invoke(videoId, rating) ?: onConfirmed()
            })
    }

    override suspend fun subscribe(channelId: String, subscribed: Boolean) = authorized {
        client.desiredStateWrites.setState("channel:$channelId", "subscribed", subscribed.toString(),
            invalidateKeys = { key ->
                val cachedChannel = key.removePrefix("channel:")
                key.startsWith("channel:") && (cachedChannel == channelId || !CANONICAL_CHANNEL.matches(cachedChannel)) ||
                    key.startsWith("music:") && !key.startsWith("music:lyrics:")
            },
            write = { context, http -> DesiredStateAttempt(subscribeChannel(channelId, subscribed, context, http = http).requireValue(), Unit) },
            observe = { context, http ->
                val result = loadChannelSubscriptionState(channelId, context, http = http)
                if (result.ok) ReadResult(DesiredStateRead(result.value?.toString(), Unit))
                else ReadResult(error = result.error)
            }, onConfirmed = {
                onSubscribed?.invoke(channelId, subscribed) ?: onConfirmed()
            })
    }

    private suspend fun <T> authorized(block: suspend () -> T): T = try {
        block()
    } catch (error: MediaException) {
        if (error.failure.kind == RequestFailure.AUTH) throw SignInRequiredException()
        throw error
    }

    private companion object {
        val RATINGS = setOf("LIKE", "DISLIKE", "INDIFFERENT")
        val CANONICAL_CHANNEL = Regex("UC[A-Za-z0-9_-]{22}")
    }
}
