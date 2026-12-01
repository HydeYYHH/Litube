package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MediaWatchPaginationTest {
    private companion object {
        const val VIDEO = "aqz-KE-bpKQ"
        const val OTHER_VIDEO = "dQw4w9WgXcQ"
        const val FIRST = "server-continuation-first"
        const val SECOND = "server-continuation-second"
        val initialOrder = listOf("jNQXAC9IVRw", "M7lc1UVf-VE")
        val nextOrder = listOf("ScMzIvxBSi4", "dQw4w9WgXcQ")
    }

    private class Fixture {
        val identity = AtomicReference(RequestContext(accountId = "owner", generation = 7,
            webSession = WebSession("SAPISID=fixture")))
        data class Call(val path: String, val continuation: String?, val cookie: String?)
        val calls = Collections.synchronizedList(mutableListOf<Call>())
        private val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            val payload = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            val continuation = payload["continuation"]?.jsonPrimitive?.contentOrNull
            val path = request.url.encodedPath.substringAfterLast('/')
            calls += Call(path, continuation, request.header("Cookie"))
            val response = when {
                path == "player" -> """{"videoDetails":{"videoId":"$VIDEO","title":"Film","author":"Maker"}}"""
                continuation == null -> opening()
                continuation == FIRST -> continuationPage(nextOrder, SECOND)
                continuation == SECOND -> continuationPage(listOf("M7lc1UVf-VE"), null)
                else -> error("Unexpected server continuation")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(response.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val client = MediaClient(http) { identity.get() }
        val repository = MediaWatchRepository(client)

        private fun cards(ids: List<String>) = ids.joinToString(",") {
            """{"compactVideoRenderer":{"videoId":"$it","title":{"simpleText":"Film"}}}"""
        }
        private fun continuationRow(token: String?) = token?.let {
            """,{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"$it"}}}}"""
        }.orEmpty()
        private fun opening() = """{"videoDetails":{"videoId":"$VIDEO","title":"Film","author":"Maker"},
            "contents":{"twoColumnWatchNextResults":{"secondaryResults":{"secondaryResults":{
            "results":[${cards(initialOrder)}${continuationRow(FIRST)}]}}}}}"""
        private fun continuationPage(ids: List<String>, token: String?) = """{"continuationContents":{
            "horizontalListContinuation":{"items":[${cards(ids)}${continuationRow(token)}]}}}"""
    }

    @Test fun opaqueHandlesResolveOnlyTheirServerContinuationAndPreserveItsOrder() = runBlocking {
        val fixture = Fixture()
        val opening = fixture.repository.watch(VIDEO)
        assertEquals(initialOrder, opening.related.map { it.id })
        val cursor = requireNotNull(opening.nextKey)
        assertFalse(cursor.contains(FIRST))
        val next = fixture.repository.next(VIDEO, cursor)
        assertEquals(nextOrder, next.items.map { it.id })
        val following = requireNotNull(next.nextKey)
        assertNotEquals(cursor, following)
        assertFalse(following.contains(SECOND))
        val last = fixture.repository.next(VIDEO, following)
        assertEquals(listOf("M7lc1UVf-VE"), last.items.map { it.id })
        assertNull(last.nextKey)
        assertEquals(listOf(null, FIRST, SECOND), fixture.calls.filter { it.path == "next" }.map { it.continuation })
        assertEquals(4, fixture.calls.size)
    }

    @Test fun rawTokensAndAnotherVideosHandleFailBeforeAnyHttpRequest() = runBlocking {
        val fixture = Fixture()
        val issued = requireNotNull(fixture.repository.watch(VIDEO).nextKey)
        val count = fixture.calls.size
        for ((video, cursor) in listOf(VIDEO to FIRST, OTHER_VIDEO to issued, VIDEO to "unissued-handle")) {
            val failure = runCatching { fixture.repository.next(video, cursor) }.exceptionOrNull()
            assertTrue(failure is MediaException)
            assertEquals(RequestFailure.INVALID, (failure as MediaException).failure.kind)
            assertEquals(count, fixture.calls.size)
        }
        assertEquals(nextOrder, fixture.repository.next(VIDEO, issued).items.map { it.id })
    }

    @Test fun staleGenerationAccountIndexAndBrandCannotReuseThePreviousHandle() = runBlocking {
        val mutations: List<(RequestContext) -> RequestContext> = listOf(
            { it.copy(generation = it.generation + 1) },
            { it.copy(accountId = "other") },
            { it.copy(webSession = WebSession("SAPISID=fixture", 1)) },
            { it.copy(onBehalfOfUser = "brand") },
        )
        for (change in mutations) {
            val fixture = Fixture()
            val cursor = requireNotNull(fixture.repository.watch(VIDEO).nextKey)
            fixture.identity.updateAndGet { change(it) }
            val count = fixture.calls.size
            val failure = runCatching { fixture.repository.next(VIDEO, cursor) }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertEquals(count, fixture.calls.size)
        }
    }

    @Test fun handlesBelongToTheirIssuingRepository() = runBlocking {
        val fixture = Fixture()
        val cursor = requireNotNull(fixture.repository.watch(VIDEO).nextKey)
        val otherRepository = MediaWatchRepository(fixture.client)
        val count = fixture.calls.size
        val failure = runCatching { otherRepository.next(VIDEO, cursor) }.exceptionOrNull()
        assertTrue(failure is MediaException)
        assertEquals(count, fixture.calls.size)
    }

    @Test fun renewingCookiesForTheSameVerifiedIdentityKeepsTheHandleUsable() = runBlocking {
        val fixture = Fixture()
        val cursor = requireNotNull(fixture.repository.watch(VIDEO).nextKey)
        fixture.identity.updateAndGet { it.copy(webSession = WebSession("SAPISID=renewed")) }
        assertEquals(nextOrder, fixture.repository.next(VIDEO, cursor).items.map { it.id })
        assertEquals("SAPISID=renewed", fixture.calls.last().cookie)
    }
}
