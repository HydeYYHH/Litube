package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.*
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class MediaSessionTest {
    private lateinit var store: MemoryAuthStore
    @Before fun setup() { store = MemoryAuthStore(); MediaSession.initialize(store) }
    @After fun cleanup() { MediaSession.initialize(MemoryAuthStore()) }

    private fun profiles(selected: String = "owner") = """{"items":[
        {"accountItem":{"accountId":"owner","accountName":{"simpleText":"Owner"},
          "accountByline":{"simpleText":"owner@example.com"},"isSelected":${selected == "owner"}}},
        {"accountItem":{"accountId":"brand","accountName":{"simpleText":"Brand"},
          "isSelected":${selected == "brand"},"pageIdToken":{"pageId":"brand"}}}]}"""
    private fun http(before: (HttpRequest) -> Unit = {}) = object : HttpClient {
        override fun execute(request: HttpRequest): HttpReply {
            before(request)
            return HttpReply(200, profiles(if (request.headers["X-Goog-PageId"] == "brand") "brand" else "owner"))
        }
    }
    private fun signIn(index: Int = 0) = MediaSession.completeSignIn(WebSession("SAPISID=fixture", index), http())

    @Test fun loginPublishesOnlyVerifiedAccountsAndPersistsHostCredentials() {
        val before = MediaSession.snapshot()
        assertFalse(before.signedIn)
        signIn(2)
        assertTrue(MediaSession.signedIn())
        assertEquals("owner", MediaSession.snapshot().accountId)
        assertEquals(2, MediaSession.snapshot().webSession!!.accountIndex)
        assertEquals("SAPISID=fixture", store.read(MediaSession.KEY_WEB_COOKIES))
        assertEquals("2", store.read(MediaSession.KEY_ACCOUNT_INDEX))
        assertTrue(MediaSession.snapshot().generation > before.generation)
        assertEquals(MediaSession.snapshot(), MediaSession.coreSession().snapshot())
    }

    @Test fun startupDoesNotTrustSavedCredentialsUntilServerValidation() {
        signIn()
        MediaSession.selectAccount("brand")
        MediaSession.initialize(store)
        assertFalse(MediaSession.signedIn())
        assertTrue(MediaSession.accounts().isEmpty())
        MediaSession.restore(http())
        assertEquals("brand", MediaSession.snapshot().accountId)
        assertEquals("brand", MediaSession.snapshot().onBehalfOfUser)
    }

    @Test fun snapshotsAndCompletedRestoresNeverReadOrWriteCredentialsAgain() {
        var reads = 0
        var writes = 0
        val counted = object : AuthStore {
            override fun read(key: String): String? { reads++; return store.read(key) }
            override fun write(key: String, value: String?) { writes++; store.write(key, value) }
        }
        signIn()
        MediaSession.initialize(counted)
        var requests = 0
        val transport = http { requests++ }
        MediaSession.restore(transport)
        val readCount = reads
        val writeCount = writes
        repeat(20) {
            assertEquals(MediaSession.snapshot(), MediaSession.freshContext())
            assertEquals(MediaSession.snapshot(), MediaSession.coreSession().snapshot())
            MediaSession.restore(transport)
        }
        assertEquals(2, requests)
        assertEquals(readCount, reads)
        assertEquals(writeCount, writes)
    }

    @Test fun anonymousModeKeepsCredentialsButRetiresBothSessionsOnEverySwitch() {
        MediaSession.installVisitor(VisitorSession("VISITOR_INFO1_LIVE=device", "device-visitor"), MediaSession.snapshot().generation)
        signIn()
        val account = MediaSession.coreSession()
        val accountBefore = account.snapshot()
        assertTrue(MediaSession.setAnonymousMode(true))
        val device = MediaSession.coreSession()
        val guestBefore = device.snapshot()
        assertNotSame(account, device)
        assertFalse(guestBefore.signedIn)
        assertEquals("device-visitor", guestBefore.visitor)
        assertEquals("VISITOR_INFO1_LIVE=device", guestBefore.visitorCookie)
        assertEquals(RequestFailure.CANCELLED, account.snapshot(accountBefore.generation).error?.kind)
        assertTrue(guestBefore.generation > accountBefore.generation)
        assertNotNull(store.read(MediaSession.KEY_WEB_COOKIES))
        assertTrue(MediaSession.setAnonymousMode(false))
        assertSame(account, MediaSession.coreSession())
        assertTrue(MediaSession.snapshot().generation > guestBefore.generation)
        assertEquals(RequestFailure.CANCELLED, device.snapshot(guestBefore.generation).error?.kind)
    }

    @Test fun savedAnonymousModeRestoresAccountWithoutReplacingTheDeviceIdentity() {
        signIn()
        MediaSession.setAnonymousMode(true)
        MediaSession.initialize(store)
        val device = MediaSession.snapshot()
        MediaSession.restore(http())
        assertEquals(device, MediaSession.snapshot())
        assertFalse(MediaSession.signedIn())
        assertEquals(2, MediaSession.accounts().size)
        assertTrue(MediaSession.selectAccount("brand"))
        assertTrue(MediaSession.signedIn())
        assertEquals("brand", MediaSession.snapshot().onBehalfOfUser)
    }

    @Test fun cookieRenewalRetainsBrandAndAccountIndexWhileRejectingIdentityMismatch() {
        signIn(1)
        assertTrue(MediaSession.selectAccount("brand"))
        val before = MediaSession.snapshot()
        MediaSession.updateWebSession(WebSession("SAPISID=renewed", 1), http())
        assertEquals(before.generation, MediaSession.snapshot().generation)
        assertEquals("brand", MediaSession.snapshot().accountId)
        assertEquals("SAPISID=renewed", store.read(MediaSession.KEY_WEB_COOKIES))
        val wrong = object : HttpClient {
            var requests = 0
            override fun execute(request: HttpRequest) = HttpReply(200, if (requests++ == 0) profiles("brand") else
                """{"accountItem":{"accountId":"foreign","isSelected":true}}""")
        }
        // A cookie jar for another account cannot preserve a selected brand from this one.
        try { MediaSession.updateWebSession(WebSession("SAPISID=foreign", 1), wrong); fail("Identity changed") }
        catch (_: MediaException) { assertEquals("brand", MediaSession.snapshot().accountId) }
    }

    @Test fun invalidLoginCannotOverwriteTheInstalledAccount() {
        signIn()
        val before = MediaSession.snapshot()
        val unavailable = object : HttpClient { override fun execute(request: HttpRequest) = HttpReply(503, "{}") }
        assertThrows(MediaException::class.java) {
            MediaSession.completeSignIn(WebSession("SAPISID=bad"), unavailable)
        }
        assertEquals(before, MediaSession.snapshot())
        assertEquals("SAPISID=fixture", store.read(MediaSession.KEY_WEB_COOKIES))
    }

    @Test fun signOutAndModeChangesFenceAnInFlightCookieInstallation() {
        for (change in listOf<() -> Unit>({ MediaSession.signOut() }, { MediaSession.setAnonymousMode(true) })) {
            MediaSession.initialize(MemoryAuthStore())
            val result = runCatching { MediaSession.completeSignIn(WebSession("SAPISID=late"), http { change() }) }
            assertTrue(result.isFailure)
            assertFalse(MediaSession.signedIn())
            assertTrue(MediaSession.accounts().isEmpty())
        }
    }

    @Test fun signOutRemovesAllAccountCredentialsAndKeepsTheGuestProfile() {
        MediaSession.installVisitor(VisitorSession("VISITOR_INFO1_LIVE=device", "guest"), MediaSession.snapshot().generation)
        signIn()
        val old = MediaSession.snapshot()
        MediaSession.signOut()
        assertTrue(MediaSession.snapshot().generation > old.generation)
        assertFalse(MediaSession.signedIn())
        assertTrue(MediaSession.accounts().isEmpty())
        assertNull(store.read(MediaSession.KEY_WEB_COOKIES))
        assertNull(store.read(MediaSession.KEY_ACCOUNT_INDEX))
        assertNull(store.read(MediaSession.KEY_ACCOUNT_ID))
        assertEquals("guest", MediaSession.snapshot().visitor)
        assertEquals("VISITOR_INFO1_LIVE=device", MediaSession.snapshot().visitorCookie)
    }

    @Test fun visitorRenewalKeepsStableIdentityButAReplacementInvalidatesOldOperations() {
        val first = VisitorSession("VISITOR_INFO1_LIVE=first; YSC=one", "one")
        assertTrue(MediaSession.installVisitor(first, MediaSession.snapshot().generation))
        val before = MediaSession.snapshot()
        assertTrue(MediaSession.installVisitor(VisitorSession("VISITOR_INFO1_LIVE=first; YSC=two", "two"), before.generation))
        assertEquals(before.generation, MediaSession.snapshot().generation)
        assertTrue(MediaSession.installVisitor(VisitorSession("VISITOR_INFO1_LIVE=second", "three"), before.generation))
        assertTrue(MediaSession.snapshot().generation > before.generation)
        assertFalse(MediaSession.installVisitor(first, before.generation))
        assertThrows(CancellationException::class.java) { MediaSession.withUnchangedSession(before.generation) {} }
        MediaSession.initialize(store)
        assertEquals("VISITOR_INFO1_LIVE=second", MediaSession.snapshot().visitorCookie)
    }

    @Test fun playerVisitorDataRequiresOneDocumentBootstrapBeforeHomeCanReuseThePair() {
        val before = MediaSession.snapshot()
        MediaSession.rememberVisitor("player-visitor", before.generation)
        val partial = MediaSession.snapshot()
        assertEquals("player-visitor", partial.visitor)
        assertTrue(partial.generation > before.generation)
        assertFalse(MediaSession.anonymousHomeIdentityVerified(partial))
        assertNull(store.read(MediaSession.KEY_VISITOR_PAIR))
        MediaSession.rememberVisitor("later-player-visitor", partial.generation)
        assertEquals(partial, MediaSession.snapshot())
        var requests = 0
        val document = object : HttpClient {
            override fun execute(request: HttpRequest): HttpReply {
                requests++
                assertEquals("GET", request.method)
                assertNull(request.headers["Authorization"])
                return HttpReply(200, """<script>ytcfg.set({"LOGGED_IN":false,"VISITOR_DATA":"document-visitor"});</script>""",
                    mapOf("Set-Cookie" to "VISITOR_INFO1_LIVE=document; Path=/; Secure"))
            }
        }
        val prepared = requireNotNull(MediaSession.prepareVisitor(partial, document))
        assertEquals(partial, MediaSession.snapshot())
        assertEquals("VISITOR_INFO1_LIVE=document", prepared.cookies)
        assertTrue(MediaSession.installVisitor(prepared, partial.generation))
        val complete = MediaSession.snapshot()
        assertTrue(MediaSession.anonymousHomeIdentityVerified(complete))
        assertNull(MediaSession.prepareVisitor(complete, document))
        assertEquals(1, requests)
    }

    @Test fun aSavedDigestCannotVerifyMissingOrUnsupportedVisitorCookies() {
        for (cookie in listOf("", "SAPISID=account-cookie")) {
            val visitor = "stored-visitor"
            store.write(MediaSession.KEY_VISITOR, visitor)
            store.write(MediaSession.KEY_VISITOR_COOKIE, cookie)
            val digest = MessageDigest.getInstance("SHA-256").digest("$visitor\u0000$cookie".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            store.write(MediaSession.KEY_VISITOR_PAIR, digest)
            MediaSession.initialize(store)
            val restored = MediaSession.snapshot()
            assertFalse(MediaSession.anonymousHomeIdentityVerified(restored))
            assertTrue(restored.visitorCookie.isNullOrEmpty())
            var requests = 0
            val document = object : HttpClient {
                override fun execute(request: HttpRequest): HttpReply {
                    requests++
                    assertNull(request.headers["Cookie"])
                    return HttpReply(200, """<script>ytcfg.set({"LOGGED_IN":false,"VISITOR_DATA":"fresh-visitor"});</script>""",
                        mapOf("Set-Cookie" to "VISITOR_INFO1_LIVE=fresh; Path=/; Secure"))
                }
            }
            assertNotNull(MediaSession.prepareVisitor(restored, document))
            assertEquals(1, requests)
            assertEquals(restored, MediaSession.snapshot())
        }
    }

    @Test fun aCompleteStoredVisitorPairSkipsAnotherDocumentBootstrapAfterRestart() {
        val visitor = VisitorSession("VISITOR_INFO1_LIVE=device; YSC=page", "device-visitor")
        assertTrue(MediaSession.installVisitor(visitor, MediaSession.snapshot().generation))
        MediaSession.initialize(store)
        val restored = MediaSession.snapshot()
        assertEquals(visitor.cookies, restored.visitorCookie)
        assertEquals(visitor.visitorData, restored.visitor)
        assertTrue(MediaSession.anonymousHomeIdentityVerified(restored))
        val unexpected = object : HttpClient {
            override fun execute(request: HttpRequest): HttpReply = error("A complete pair does not need another document read")
        }
        assertNull(MediaSession.prepareVisitor(restored, unexpected))
    }

    @Test fun startupDeletesTheRetiredCredentialSchema() {
        store.write("auth:access_token", "old")
        store.write("auth:refresh_token", "old")
        store.write("auth:client_secret", "old")
        MediaSession.initialize(store)
        assertFalse(MediaSession.signedIn())
        assertTrue(store.values.isEmpty())
    }
}
