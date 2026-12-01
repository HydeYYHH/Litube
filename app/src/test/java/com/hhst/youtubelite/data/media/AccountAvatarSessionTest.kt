package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpReply
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestException
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class AccountAvatarSessionTest {
    private val store = MemoryAuthStore()
    private val photo = "https://yt3.ggpht.com/owner"
    @Before fun setup() { MediaSession.initialize(store) }
    @After fun cleanup() { MediaSession.updateLocale("en", "US"); MediaSession.initialize(MemoryAuthStore()) }

    private fun rows(photo: String?) = """{"items":[
      {"accountItem":{"accountId":"owner","isSelected":true
        ${photo?.let { ",\"accountPhoto\":{\"thumbnails\":[{\"url\":\"$it\"}]}" }.orEmpty()}}},
      {"accountItem":{"accountId":"other","isSelected":false}}
    ]}"""
    private fun transport(web: String = rows(photo), active: String = rows(null)) = object : HttpClient {
        override fun execute(request: HttpRequest) = HttpReply(200, if (request.body.contains("accountReadMask")) web else active)
    }
    private fun signIn() { MediaSession.completeSignIn(WebSession("SAPISID=fixture"), transport()) }

    @Test fun verifiedAvatarSurvivesLabelRefreshCookieRefreshAndAFailedNetworkRefresh() {
        assertNull(MediaSession.account.value)
        signIn()
        assertEquals(photo, MediaSession.account.value?.photo)
        val generation = MediaSession.snapshot().generation
        assertTrue(MediaSession.updateAccounts(MediaSession.accounts().map { it.copy(photo = null) }, generation))
        assertEquals(photo, MediaSession.account.value?.photo)
        MediaSession.updateWebSession(WebSession("SAPISID=renewed"), transport(rows(null)))
        assertEquals(photo, MediaSession.account.value?.photo)
        val failure = runCatching { MediaSession.updateWebSession(WebSession("SAPISID=renewed"), object : HttpClient {
            override fun execute(request: HttpRequest): HttpReply = throw IOException("fixture")
        }) }.exceptionOrNull() as RequestException
        assertEquals(RequestFailure.TRANSPORT, failure.failure.kind)
        assertEquals(photo, MediaSession.account.value?.photo)
        assertEquals(generation, MediaSession.snapshot().generation)
        val replacement = "https://yt3.ggpht.com/replacement"
        assertTrue(MediaSession.updateAccounts(MediaSession.accounts().map { if (it.id == "owner") it.copy(photo = replacement) else it }, generation))
        assertEquals(replacement, MediaSession.account.value?.photo)
        assertEquals(generation, MediaSession.changes.value.generation)
    }

    @Test fun switchingAccountsAndAnonymousModeNeverReuseThePreviousIdentityAvatar() {
        signIn()
        val previous = MediaSession.snapshot().generation
        assertTrue(MediaSession.selectAccount("other"))
        assertEquals("other", MediaSession.account.value?.id)
        assertNull(MediaSession.account.value?.photo)
        assertFalse(MediaSession.updateAccounts(listOf(MediaSession.accounts().first { it.id == "owner" }), previous))
        assertNull(MediaSession.account.value?.photo)
        assertTrue(MediaSession.selectAccount("owner"))
        assertEquals(photo, MediaSession.account.value?.photo)
        assertTrue(MediaSession.setAnonymousMode(true))
        assertNull(MediaSession.account.value)
        assertTrue(MediaSession.setAnonymousMode(false))
        assertEquals(photo, MediaSession.account.value?.photo)
        MediaSession.signOut()
        assertNull(MediaSession.account.value)
    }

    @Test fun restartShowsNoSavedAvatarUntilIdentityValidationCompletes() {
        signIn()
        MediaSession.initialize(store)
        assertNull(MediaSession.account.value)
        assertFalse(MediaSession.signedIn())
        MediaSession.restore(transport())
        assertEquals(photo, MediaSession.account.value?.photo)
    }

    @Test fun localeIsSharedByGuestAndAccountAndRemainsAppliedAcrossReinitializationAndRestore() {
        signIn()
        val selected = MediaSession.account.value
        val before = MediaSession.snapshot().generation
        assertTrue(MediaSession.updateLocale("zh-CN", "cn"))
        assertEquals(before + 1, MediaSession.snapshot().generation)
        assertFalse(MediaSession.updateLocale("zh-CN", "CN"))
        assertEquals(selected, MediaSession.account.value)
        assertTrue(MediaSession.setAnonymousMode(true))
        assertEquals("zh-CN", MediaSession.coreSession().snapshot().language)
        assertEquals("CN", MediaSession.coreSession().snapshot().region)
        MediaSession.initialize(store)
        MediaSession.restore(transport())
        assertEquals("zh-CN", MediaSession.snapshot().language)
        assertEquals("CN", MediaSession.snapshot().region)
        MediaSession.setAnonymousMode(false)
        assertEquals("zh-CN", MediaSession.coreSession().snapshot().language)
        assertEquals("CN", MediaSession.coreSession().snapshot().region)
        assertEquals(photo, MediaSession.account.value?.photo)
    }

    @Test fun changingLocaleDuringRestoreCancelsTheOldValidationAndAllowsAnExplicitRetry() {
        signIn()
        MediaSession.initialize(store)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val worker = Thread {
            try {
                MediaSession.restore(object : HttpClient {
                    override fun execute(request: HttpRequest): HttpReply {
                        entered.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        return HttpReply(200, rows(photo))
                    }
                })
            } catch (error: Throwable) { failure.set(error) }
        }
        worker.start()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(MediaSession.updateLocale("fr", "FR"))
        } finally { release.countDown(); worker.join(5_000) }
        assertFalse(worker.isAlive)
        assertTrue(failure.get() is CancellationException)
        assertEquals(AccountRestoration.Pending, MediaSession.restoration.value)
        assertNull(MediaSession.account.value)
        MediaSession.restore(transport(), retry = true)
        assertEquals("fr", MediaSession.snapshot().language)
        assertEquals("FR", MediaSession.snapshot().region)
        assertEquals(photo, MediaSession.account.value?.photo)
    }
}
