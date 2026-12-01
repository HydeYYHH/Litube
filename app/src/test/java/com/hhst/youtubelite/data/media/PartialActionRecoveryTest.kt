package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.watch.domain.VideoRating
import com.liskovsoft.youtubeapi.videoinfo.V2.ActionAttestationProvider
import com.liskovsoft.youtubeapi.videoinfo.V2.ActionReply
import com.liskovsoft.youtubeapi.videoinfo.V2.ActionState
import com.liskovsoft.youtubeapi.videoinfo.V2.CommentActionReply
import com.liskovsoft.youtubeapi.videoinfo.V2.PlaylistActionReply
import com.liskovsoft.youtubeapi.videoinfo.V2.ReadResult
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestError
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class PartialActionRecoveryTest {
    @Test fun aFailedProofNeverReplaysAnAcknowledgedVoteEvenWhileReadbackRemainsOld() = runBlocking {
        verifyVote("INDIFFERENT")
    }

    @Test fun aChangedReadbackDoesNotHideAnIncompleteRequiredProof() = runBlocking {
        verifyVote("LIKE")
    }

    private suspend fun verifyVote(observed: String) {
        val wire = Wire("like/like", """{"videoDetails":{"videoId":"abcdefghijk","title":"Video"},
            "likeStatusEntity":{"likeStatus":"$observed"}}""", "next")
        var confirmed = 0
        try {
            val failure = runCatching {
                MediaVideoActions(wire.client, onConfirmed = { confirmed++ })
                    .rate("abcdefghijk", VideoRating.Like, VideoRating.None)
            }.exceptionOrNull()
            wire.assertIncompleteProof(failure)
            assertEquals(0, confirmed)
        } finally { wire.close() }
    }

    @Test fun subscriptionRecoveryAlsoKeepsThePostMutationFailureOneShot() = runBlocking {
        val wire = Wire("subscription/subscribe", """{"metadata":{"channelMetadataRenderer":{
            "externalId":"UCabcdefghijk","title":"Channel"}},"subscribeButtonRenderer":{"subscribed":false}}""", "browse")
        try {
            val failure = runCatching { MediaVideoActions(wire.client).subscribe("UCabcdefghijk", true) }.exceptionOrNull()
            wire.assertIncompleteProof(failure)
        } finally { wire.close() }
    }

    @Test fun wrappedCommentAndPlaylistResultsRetainTheirAcknowledgementAtTheAppBoundary() {
        val action = ActionReply("SUCCESS", "{}", ActionState.CONFIRMED,
            metadata = mapOf("attestation" to "pending", "mutation_confirmed" to "true"))
        val failure = RequestError(RequestFailure.TRANSPORT, "transport_timeout")
        for (value in listOf(action, CommentActionReply(null, action), PlaylistActionReply(null, emptyList(), action))) {
            val thrown = runCatching { ReadResult(value, failure).requireValue() }.exceptionOrNull()
            assertTrue(thrown is PartialActionException)
            assertSame(action, (thrown as PartialActionException).acknowledgement)
            assertSame(failure, thrown.failure)
        }
    }

    private class Wire(private val mutation: String, private val readback: String, private val readEndpoint: String) : AutoCloseable {
        private val paths = CopyOnWriteArrayList<String>()
        private val proofs = AtomicInteger()
        private val http = OkHttpClient.Builder().addInterceptor { chain ->
            val endpoint = chain.request().url.encodedPath.removePrefix("/youtubei/v1/")
            paths += endpoint
            if (endpoint == "att/log") throw SocketTimeoutException("Proof response timed out")
            val body = when (endpoint) {
                mutation -> """{"success":true,"actions":[{"runAttestationCommand":{
                    "engagementType":"ENGAGEMENT_TYPE_VIDEO_LIKE","ids":[{"encryptedVideoId":"abcdefghijk"}]}}]}"""
                "att/get" -> """{"challenge":"operation-bound-challenge","botguardData":{
                    "program":"program","interpreterScript":"globalThis.trayride={};"}}"""
                readEndpoint -> readback
                else -> error("Unexpected test endpoint")
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(body.toResponseBody()).build()
        }.build()
        val client = MediaClient(http) {
            RequestContext(accountId = "account", webSession = WebSession("SAPISID=fixture"), generation = 7,
                actionAttestationProvider = ActionAttestationProvider { proofs.incrementAndGet(); "operation-proof" })
        }

        fun assertIncompleteProof(failure: Throwable?) {
            assertTrue(failure is PartialActionException)
            val partial = failure as PartialActionException
            assertEquals(RequestFailure.TRANSPORT, partial.failure.kind)
            assertEquals("transport_timeout", partial.failure.code)
            assertTrue(partial.acknowledgement.confirmed)
            assertEquals("pending", partial.acknowledgement.metadata["attestation"])
            assertEquals("true", partial.acknowledgement.metadata["mutation_confirmed"])
            assertEquals(1, proofs.get())
            assertEquals(listOf(mutation, "att/get", "att/log", readEndpoint, readEndpoint), paths.toList())
        }

        override fun close() {
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
    }
}
