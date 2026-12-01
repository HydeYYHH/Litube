package com.hhst.youtubelite.notifications

import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.watch.domain.UnconfirmedActionException
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class NotificationsRepositoryTest {
    @Test fun nativeRequestsKeepTheSelectedIdentityAndOnlyPublishConfirmedInteractions() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        var confirmed = false
        val account = RequestContext(accountId = "owner", onBehalfOfUser = "brand",
            webSession = WebSession("SAPISID=fixture", accountIndex = 1), generation = 4)
        val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val body = when (request.url.pathSegments.last()) {
                "get_unseen_count" -> """{"unseenCount":3}"""
                "browse" -> {
                    assertEquals("POST", request.method)
                    val fields = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
                    assertEquals("FEnotifications_inbox", fields["browseId"]?.jsonPrimitive?.content)
                    assertFalse(fields.containsKey("notificationsMenuRequestType"))
                    inbox
                }
                else -> if (confirmed) """{"success":true}""" else "{}"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toResponseBody()).build()
        }.build()) { account }
        val repository = MediaNotificationsRepository(client)
        assertEquals(3L, repository.count(4))
        val page = repository.page(4)
        val notice = page.notices.single()
        assertEquals(false, notice.read)
        assertNotNull(notice.readCommand)
        assertTrue(runCatching { repository.markRead(notice, 4) }.exceptionOrNull() is UnconfirmedActionException)
        assertTrue(runCatching { repository.hide(notice, 4) }.exceptionOrNull() is UnconfirmedActionException)
        confirmed = true
        repository.markRead(notice, 4)
        repository.hide(notice, 4)
        val calls = requests.size
        assertTrue(runCatching { repository.page(3) }.exceptionOrNull() is CancellationException)
        assertEquals(calls, requests.size)
        requests.forEach {
            assertEquals("1", it.header("X-Goog-AuthUser"))
            assertEquals("brand", it.header("X-Goog-PageId"))
            assertEquals("SAPISID=fixture", it.header("Cookie"))
        }
    }

    companion object {
        val inbox = """{"sections":[{"notificationSectionRenderer":{"items":[{"notificationRenderer":{
            "notificationId":"notice","read":false,"shortMessage":{"simpleText":"New video"},
            "navigationEndpoint":{"watchEndpoint":{"videoId":"aaaaaaaaaaa"}},
            "recordClickEndpoint":{"recordNotificationInteractionsEndpoint":{"serializedInteractionsRequest":"read-fixture"}},
            "contextualMenu":{"recordNotificationInteractionsEndpoint":{"serializedInteractionsRequest":"hide-fixture"}}
        }}]}}]}"""
    }
}
