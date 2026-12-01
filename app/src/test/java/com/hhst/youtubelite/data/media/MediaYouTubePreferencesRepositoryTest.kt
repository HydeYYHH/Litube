package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.settings.domain.YouTubePreference
import com.hhst.youtubelite.settings.domain.YouTubePreferencesPage
import com.hhst.youtubelite.settings.domain.YouTubePreferencesSection
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaYouTubePreferencesRepositoryTest {
    @Test fun selectingAnIssuedStringChoiceWritesOnceAndPublishesServerReadback() = runBlocking {
        val owner = signedIn(0)
        val language = AtomicReference("en")
        val writes = AtomicInteger()
        val reads = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
            val reply = if (request.url.encodedPath.endsWith("account/set_setting")) {
                assertEquals(setOf("context", "settingItemId", "newValue"), body.keys)
                assertEquals("opaque-language-item", body.getValue("settingItemId").jsonPrimitive.content)
                language.set(body.getValue("newValue").jsonObject.getValue("stringValue").jsonPrimitive.content)
                writes.incrementAndGet()
                """{"status":"SUCCESS"}"""
            } else {
                reads.incrementAndGet()
                fun choice(value: String, label: String) = """{"dropdownItemRenderer":{"label":{"simpleText":"$label"},
                    "isSelected":${value == language.get()},"onSelectCommand":{"commandMetadata":{"webCommandMetadata":{
                    "apiUrl":"/youtubei/v1/account/set_setting"}},"setSettingEndpoint":{"settingItemId":"opaque-language-item",
                    "settingItemIdForClient":"email-language","stringValue":"$value"}}}}"""
                """{"contents":{"settingsOptionsRenderer":{"options":[{"dropdownRenderer":{"label":{"simpleText":"Email language"},
                    "entries":[${choice("en", "English")},${choice("es", "Español")}]}}]}}}"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(reply.toResponseBody()).build()
        }.build()
        val repository = MediaYouTubePreferencesRepository(MediaClient(http, owner::snapshot)) { owner }
        val current = repository.load(YouTubePreferencesSection.Notifications).groups.single().preferences.single() as YouTubePreference.Selection
        val selected = repository.select(current.key, current.choices.single { it.label == "Español" }.key)
            .groups.single().preferences.single() as YouTubePreference.Selection
        assertEquals("Español", selected.choices.single { it.selected }.label)
        assertEquals(1, writes.get())
        assertEquals(2, reads.get())
    }

    @Test fun outOfOrderSectionsKeepBothServerCapabilitiesUsable() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val fixture = PreferenceServer(blockFirstPrivacy = true)
            server.dispatcher = fixture
            val owner = AtomicReference(signedIn(0))
            val repository = repository(server, owner)
            val privacy = async(start = CoroutineStart.UNDISPATCHED) { repository.load(YouTubePreferencesSection.Privacy) }
            try {
                assertTrue(fixture.privacyEntered.await(5, TimeUnit.SECONDS))
                val notifications = repository.load(YouTubePreferencesSection.Notifications)
                fixture.releasePrivacy.countDown()
                val privacyPage = privacy.await()

                val notificationReadback = repository.setToggle(notifications.toggle().key, false)
                assertFalse(notificationReadback.toggle().enabled)
                assertFalse(fixture.enabled.getValue("notifications"))
                val privacyReadback = repository.setToggle(privacyPage.toggle().key, false)
                assertFalse(privacyReadback.toggle().enabled)
                assertFalse(fixture.enabled.getValue("privacy"))
                assertEquals(2, fixture.writes.get())
            } finally {
                fixture.releasePrivacy.countDown()
            }
        }
    }

    @Test fun signOutDuringSentMutationRetiresItsResponseAndSameAccountNeedsNewCapabilities() = runBlocking<Unit> {
        MockWebServer().use { server ->
            val fixture = PreferenceServer(blockFirstWrite = true)
            server.dispatcher = fixture
            val owner = AtomicReference(signedIn(0))
            val repository = repository(server, owner)
            val old = repository.load(YouTubePreferencesSection.Privacy).toggle()
            val mutation = async(start = CoroutineStart.UNDISPATCHED) { runCatching { repository.setToggle(old.key, false) } }
            try {
                assertTrue(fixture.writeEntered.await(5, TimeUnit.SECONDS))
                owner.get().invalidate(1)
                owner.set(AccountSession(RequestContext(generation = 1)))
                fixture.releaseWrite.countDown()
                val retired = mutation.await().exceptionOrNull() as MediaException
                assertEquals(RequestFailure.AUTH, retired.failure.kind)
                assertEquals(1, fixture.writes.get())
                assertEquals(1, fixture.reads.get()) // No old-account readback was sent after sign-out.

                val signedOut = runCatching { repository.setToggle(old.key, true) }.exceptionOrNull() as MediaException
                assertEquals("account_preference_expired", signedOut.failure.code)
                owner.set(signedIn(2))
                val relogged = runCatching { repository.setToggle(old.key, true) }.exceptionOrNull() as MediaException
                assertEquals("account_preference_expired", relogged.failure.code)
                assertEquals(1, fixture.writes.get())

                val current = repository.load(YouTubePreferencesSection.Privacy).toggle()
                assertFalse(current.enabled) // The already-sent write reached the previous session's server.
                assertFalse("A new account session must receive a different capability", old.key == current.key)
                val rebound = runCatching { repository.setToggle(old.key, true) }.exceptionOrNull() as MediaException
                assertEquals("account_preference_expired", rebound.failure.code)
                assertEquals("Reloading the same account must not rebind an old DTO", 1, fixture.writes.get())
                assertTrue(repository.setToggle(current.key, true).toggle().enabled)
                assertEquals(2, fixture.writes.get())
            } finally {
                fixture.releaseWrite.countDown()
            }
        }
    }

    private fun signedIn(generation: Long) = AccountSession(RequestContext(accountId = "fixture",
        generation = generation, webSession = WebSession("SAPISID=fixture")))

    private fun repository(server: MockWebServer, owner: AtomicReference<AccountSession>): MediaYouTubePreferencesRepository {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build())
        }.build()
        return MediaYouTubePreferencesRepository(MediaClient(http, { owner.get().snapshot() }), owner::get)
    }

    private fun YouTubePreferencesPage.toggle() = groups.flatMap { it.preferences }.single() as YouTubePreference.Toggle

    private class PreferenceServer(blockFirstPrivacy: Boolean = false, blockFirstWrite: Boolean = false) : Dispatcher() {
        val enabled = ConcurrentHashMap(mapOf("privacy" to true, "notifications" to true))
        val writes = AtomicInteger()
        val reads = AtomicInteger()
        val privacyEntered = CountDownLatch(1)
        val releasePrivacy = CountDownLatch(1)
        val writeEntered = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        private val blockedPrivacy = AtomicBoolean(blockFirstPrivacy)
        private val blockedWrite = AtomicBoolean(blockFirstWrite)

        override fun dispatch(request: RecordedRequest): MockResponse {
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            if (request.path?.endsWith("account/set_setting") == true) {
                val newValue = body["newValue"]?.jsonObject
                if (body.keys != setOf("context", "settingItemId", "newValue") || newValue?.keys != setOf("boolValue")) {
                    return MockResponse().setResponseCode(400).setBody("""{"error":{"code":400}}""")
                }
                writes.incrementAndGet()
                val key = body.getValue("settingItemId").jsonPrimitive.content
                enabled[key] = !requireNotNull(newValue).getValue("boolValue").jsonPrimitive.boolean
                if (blockedWrite.compareAndSet(true, false)) {
                    writeEntered.countDown()
                    check(releaseWrite.await(10, TimeUnit.SECONDS))
                }
                return MockResponse().setBody("""{"status":"SUCCESS"}""")
            }
            reads.incrementAndGet()
            val section = body.getValue("browseId").jsonPrimitive.content.removePrefix("SPaccount_")
            if (section == "privacy" && blockedPrivacy.compareAndSet(true, false)) {
                privacyEntered.countDown()
                check(releasePrivacy.await(10, TimeUnit.SECONDS))
            }
            fun endpoint(value: Boolean) = """{"commandMetadata":{"webCommandMetadata":{"apiUrl":"/youtubei/v1/account/set_setting"}},"setSettingEndpoint":{"settingItemId":"$section","settingItemIdForClient":"$section","boolValue":$value}}"""
            return MockResponse().setBody("""{"contents":{"settingsOptionsRenderer":{"options":[{"settingsSwitchRenderer":{"title":{"simpleText":"Fixture preference"},"enabled":${enabled.getValue(section)},"enableServiceEndpoint":${endpoint(false)},"disableServiceEndpoint":${endpoint(true)}}}]}}}""")
        }
    }
}
