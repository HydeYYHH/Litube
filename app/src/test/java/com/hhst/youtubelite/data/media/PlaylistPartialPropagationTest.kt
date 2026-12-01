package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.*
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

/** Exercises the public Core mapper and the actual app recovery adapter, not a constructed partial value. */
class PlaylistPartialPropagationTest {
    @Test fun editKeepsItsAcknowledgementAndTheRequiredFollowupFailure() = verifyCore("browse/edit_playlist") {
        editPlaylist("PLone", listOf(PlaylistChange.RemoveByVideoId("abcdefghijk")), it.context, it.transport)
    }
    @Test fun createKeepsItsAcknowledgedPlaylistAndTheRequiredFollowupFailure() = verifyCore("playlist/create") {
        createPlaylist("Fixture", "abcdefghijk", it.context, http=it.transport)
    }
    @Test fun deleteKeepsItsAcknowledgementAndTheRequiredFollowupFailure() = verifyCore("playlist/delete") {
        deletePlaylist("PLone", it.context, it.transport)
    }
    @Test fun saveKeepsItsAcknowledgementAndTheRequiredFollowupFailure() = verifyCore("like/like") {
        savePlaylist("PLone", true, it.context, it.transport)
    }
    private fun verifyCore(endpoint:String, operation:(Wire)->ReadResult<PlaylistActionReply>) {
        Wire(endpoint).use { wire ->
            val result=operation(wire)
            assertFalse(result.ok)
            assertEquals("transport_timeout",result.error!!.code)
            assertNotNull("The required followup error must retain the mutation acknowledgement",result.value)
            assertTrue(result.value!!.action.confirmed)
            assertEquals("pending",result.value!!.action.metadata["attestation"])
            assertEquals(1,wire.paths.count{it==endpoint})
            assertEquals(listOf(endpoint,"att/get","att/log"),wire.paths.toList())
        }
    }
    @Test fun anOldReadbackCannotAuthorizeRepeatingAnAcknowledgedRemoval()=verifyRecovery("ALL")
    @Test fun aChangedReadbackCannotHideTheRequiredFollowupFailure()=verifyRecovery("NONE")
    private fun verifyRecovery(readback:String)=runBlocking {
        Wire("browse/edit_playlist",readback).use { wire ->
            val failure=runCatching {MediaSaveRepository(wire.client).setContaining("PLone","abcdefghijk",false)}.exceptionOrNull()
            assertTrue("The actual public playlist mapper must preserve PartialActionException",failure is PartialActionException)
            assertEquals("transport_timeout",(failure as PartialActionException).failure.code)
            assertTrue(failure.acknowledgement.confirmed)
            assertEquals(1,wire.paths.count{it=="browse/edit_playlist"})
            assertEquals(1,wire.paths.count{it=="att/log"})
            assertEquals(2,wire.paths.count{it=="browse"})
        }
    }
    private class Wire(private val endpoint:String,private val readback:String="NONE"):AutoCloseable {
        val paths=CopyOnWriteArrayList<String>()
        val context=RequestContext(accountId="owner",generation=7,webSession=WebSession("SAPISID=fixture"),
            actionAttestationProvider=ActionAttestationProvider {"operation-proof"})
        val transport=object:HttpClient {
            override fun execute(request:HttpRequest):HttpReply {
                val path=java.net.URI(request.url).path.removePrefix("/youtubei/v1/")
                paths+=path
                val body=when(path) {
                    endpoint -> """{"success":true,"playlistId":"PLone","actions":[{"runAttestationCommand":{
                        "engagementType":"ENGAGEMENT_TYPE_VIDEO_LIKE","ids":[{"encryptedVideoId":"abcdefghijk"}]}}]}"""
                    "att/get" -> """{"challenge":"operation-bound-challenge","botguardData":{
                        "program":"program","interpreterScript":"globalThis.trayride={};"}}"""
                    "att/log" -> throw SocketTimeoutException("Required proof response timed out")
                    "browse" -> """{"contents":{"playlistVideoListRenderer":{"playlistId":"PLone","contents":[${if(readback=="ALL") """{"playlistVideoRenderer":{"videoId":"abcdefghijk","setVideoId":"one"}}""" else ""}]}}}"""
                    else -> error("Unexpected owned fixture endpoint: $path")
                }
                return HttpReply(200,body)
            }
        }
        private val http=OkHttpClient.Builder().addInterceptor {chain ->
            val request=chain.request()
            val reply=transport.execute(HttpRequest(method=request.method,url=request.url.toString()))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(reply.status)
                .message("fixture").body(reply.body.toResponseBody()).build()
        }.build()
        val client=MediaClient(http) {context}
        override fun close() {http.connectionPool.evictAll();http.dispatcher.executorService.shutdown()}
    }
}
