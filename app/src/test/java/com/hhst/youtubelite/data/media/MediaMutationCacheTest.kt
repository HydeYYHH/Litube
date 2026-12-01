package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.watch.domain.VideoRating
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaMutationCacheTest {
    private val channel = "UC" + "a".repeat(22)
    private val otherChannel = "UC" + "b".repeat(22)
    private val video = "abcdefghijk"
    private fun client(ambiguous: Boolean = false) = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val body = when {
            request.url.encodedPath.endsWith("/next") ->
                """{"videoDetails":{"videoId":"$video","title":"Video"},"likeStatusEntity":{"likeStatus":"LIKE"}}"""
            ambiguous -> """{"responseContext":{},"frameworkUpdates":{}}"""
            else -> """{"success":true}"""
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody()).build()
    }.build()) { RequestContext(accountId = "test", webSession = WebSession("SAPISID=test"), generation = 1) }

    @Test fun ratingPreservesUnrelatedPagesAndLyricsButRefreshesDependentState() = runBlocking {
        val client = client()
        val retained = listOf("channel:$channel", "explore:Trending", "music:lyrics:track", "votes:other")
        val changed = listOf("votes:$video", "playlist:LL", "library:playlists", "music:page:LIKED:library:")
        for (key in retained + changed) client.readCached(key) { "old" }
        MediaVideoActions(client).rate(video, VideoRating.Like, VideoRating.None)
        for (key in retained) assertEquals(key, "old", client.readCached(key) { "unnecessary read" })
        for (key in changed) assertEquals(key, "fresh", client.readCached(key) { "fresh" })
    }

    @Test fun subscriptionRefreshesCanonicalAndAliasPagesWithoutEvictingOtherChannels() = runBlocking {
        val client = client()
        val retained = listOf("channel:$otherChannel", "explore:Trending", "music:lyrics:track", "playlist:PL1")
        val changed = listOf("channel:$channel", "channel:@alias", "music:page:ARTISTS:library:")
        for (key in retained + changed) client.readCached(key) { "old" }
        MediaVideoActions(client).subscribe(channel, true)
        for (key in retained) assertEquals(key, "old", client.readCached(key) { "unnecessary read" })
        for (key in changed) assertEquals(key, "fresh", client.readCached(key) { "fresh" })
    }

    @Test fun anAmbiguousWritesReadbackDoesNotEvictAnUnrelatedFlight() = runBlocking {
        val client = client(ambiguous = true)
        val release = CompletableDeferred<Unit>()
        var loads = 0
        val owner = async(start = CoroutineStart.UNDISPATCHED) {
            client.readCached("explore:Trending") { loads++; release.await(); "page" }
        }
        MediaVideoActions(client).rate(video, VideoRating.Like, VideoRating.None)
        val waiter = async(start = CoroutineStart.UNDISPATCHED) {
            client.readCached("explore:Trending") { loads++; "duplicate" }
        }
        release.complete(Unit)
        assertEquals("page", owner.await())
        assertEquals("page", waiter.await())
        assertEquals(1, loads)
    }

    @Test fun scopedInvalidationFencesOnlyTheAffectedOwners() = runBlocking {
        for (oldFinishesFirst in listOf(true, false)) {
            val cache = MediaReadCache()
            val oldRelease = CompletableDeferred<Unit>()
            val freshRelease = CompletableDeferred<Unit>()
            val old = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(1, "account", "votes:$video", 60_000) { oldRelease.await(); "old" }
            }
            cache.invalidate { it == "votes:$video" }
            val fresh = async(start = CoroutineStart.UNDISPATCHED) {
                cache.getOrLoad(1, "account", "votes:$video", 60_000) { freshRelease.await(); "new" }
            }
            if (oldFinishesFirst) { oldRelease.complete(Unit); old.await(); freshRelease.complete(Unit) }
            else { freshRelease.complete(Unit); fresh.await(); oldRelease.complete(Unit) }
            old.await(); fresh.await()
            assertEquals("new", cache.getOrLoad(1, "account", "votes:$video", 60_000) { "stale" })
        }
    }
}
