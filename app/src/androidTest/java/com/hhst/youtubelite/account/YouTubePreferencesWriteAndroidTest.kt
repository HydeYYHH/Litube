package com.hhst.youtubelite.account

import android.os.SystemClock
import android.util.AtomicFile
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.requireValue
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountPreferenceToggle
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountPreferencesPage
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountPreferencesSection
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountPreferencesSession
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpReply
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Opt-in account-one test: one mutation, independent readback, then verified restoration. */
class YouTubePreferencesWriteAndroidTest {
    @Test fun aServerPreferenceChangesAndRestoresWithoutMutationReplay() = runBlocking<Unit>(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("network") == "1" && args.getString("youtubePreferencesWrite") == "1")
        restoreAcceptanceProbeSession()
        val http = GlobalContext.get().get<OkHttpClient>()
        MediaClient(http).read { _, transport -> MediaSession.restore(transport) }
        assumeTrue("The dedicated second account must be selected", MediaSession.snapshot().webSession?.accountIndex == 1)
        fun identity(): String {
            val current = MediaSession.snapshot()
            check(current.signedIn && !current.accountId.isNullOrBlank()) { "verified_account_required" }
            val parts = listOf(requireNotNull(current.accountId), current.onBehalfOfUser.orEmpty(),
                requireNotNull(current.webSession).accountIndex.toString())
            return MessageDigest.getInstance("SHA-256").digest(parts.joinToString("") { "${it.length}:$it" }
                .toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        val accountIdentity = identity()
        fun requireOriginalAccount() { check(identity() == accountIdentity) { "account_preference_recovery_account_changed" } }
        val journal = AtomicFile(File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir,
            "youtube-account-preferences-recovery.json"))
        fun recoveryPending() = listOf(journal.baseFile, File(journal.baseFile.path + ".bak"),
            File(journal.baseFile.path + ".new")).any(File::exists)
        check(!recoveryPending()) { "account_preference_recovery_required" }
        val client = MediaClient(http, MediaSession::freshContext)
        val session = AccountPreferencesSession(MediaSession.coreSession())
        val writes = AtomicInteger()
        fun counted(delegate: HttpClient) = object : HttpClient {
            override fun execute(request: HttpRequest): HttpReply {
                requireOriginalAccount()
                if (URI(request.url).path == "/youtubei/v1/account/set_setting") writes.incrementAndGet()
                return delegate.execute(request)
            }
        }
        suspend fun load(): AccountPreferencesPage = client.readIdempotent { _, transport ->
            requireOriginalAccount()
            session.load(AccountPreferencesSection.PRIVACY, counted(transport)).requireValue()
        }
        val initial = load().preferences.filterIsInstance<AccountPreferenceToggle>().firstOrNull()
        assumeTrue("The server must provide an editable privacy preference", initial != null)
        val original = requireNotNull(initial)
        val startedAt = SystemClock.elapsedRealtime()
        val readObservations = JSONArray()
        fun checkpoint(phase: String) {
            val bytes = JSONObject().put("version", 1).put("accountIdentity", accountIdentity)
                .put("section", AccountPreferencesSection.PRIVACY.name).put("settingKey", original.key)
                .put("originalEnabled", original.enabled).put("phase", phase).toString().toByteArray(Charsets.UTF_8)
            val output = journal.startWrite()
            try {
                output.write(bytes)
                output.fd.sync()
                journal.finishWrite(output)
            } catch (error: Throwable) {
                journal.failWrite(output)
                throw error
            }
        }
        suspend fun observedSetting(phase: String, attempt: Int, expected: Boolean,
            delayMs: Long = 0L): AccountPreferenceToggle? {
            if (delayMs > 0) delay(delayMs)
            val readAt = SystemClock.elapsedRealtime()
            val observation = JSONObject().put("phase", phase).put("attempt", attempt)
                .put("startedMs", readAt - startedAt).put("delayMs", delayMs).put("expected", expected)
            try {
                val setting = load().preferences.filterIsInstance<AccountPreferenceToggle>()
                    .singleOrNull { it.key == original.key }
                observation.put("enabled", setting?.enabled ?: JSONObject.NULL)
                    .put("matches", setting?.enabled == expected)
                return setting
            } catch (error: Throwable) {
                observation.put("failureKind", error.javaClass.simpleName)
                throw error
            } finally {
                observation.put("elapsedMs", SystemClock.elapsedRealtime() - readAt)
                readObservations.put(observation)
            }
        }
        suspend fun stableState(phase: String, expected: Boolean): Boolean {
            var consecutive = 0
            listOf(0L, 100L, 250L, 500L).forEachIndexed { index, delayMs ->
                val state = observedSetting(phase, index + 1, expected, delayMs)?.enabled
                consecutive = if (state == expected) consecutive + 1 else 0
            }
            return consecutive >= 2
        }
        var changed = false
        var readback = false
        var restored = false
        var cleanupAttempted = false
        var mutationAttempted = false
        var failure: Throwable? = null
        try {
            checkpoint("mutation_attempted")
            mutationAttempted = true
            val changedPage = client.write { _, transport ->
                requireOriginalAccount()
                session.set(original, !original.enabled, counted(transport)).requireValue()
            }
            changed = changedPage.preferences.filterIsInstance<AccountPreferenceToggle>()
                .singleOrNull { it.key == original.key }?.enabled == !original.enabled
            assertTrue("The mutation must be confirmed by the server renderer", changed)
            assertEquals("The original setting change must be sent once", 1, writes.get())
            readback = stableState("mutation_readback", !original.enabled)
            assertTrue("A fresh read must agree with the setting mutation", readback)
        } catch (error: Throwable) {
            failure = error
        } finally {
            try {
                if (mutationAttempted) {
                    // A single stale read cannot prove that an acknowledged or ambiguous write did not happen.
                    val current = requireNotNull(observedSetting("cleanup_preparation", 1, original.enabled))
                    requireOriginalAccount()
                    checkpoint("cleanup_attempted")
                    cleanupAttempted = true
                    var cleanupFailure: Throwable? = null
                    try {
                        client.write { _, transport ->
                            requireOriginalAccount()
                            session.set(current, original.enabled, counted(transport)).requireValue()
                        }
                    } catch (cleanup: Throwable) { cleanupFailure = cleanup }
                    restored = stableState("cleanup_readback", original.enabled)
                    if (!restored && cleanupFailure != null) throw cleanupFailure
                    assertTrue("Independent reads must consistently confirm the original account preference", restored)
                    journal.delete()
                    check(!recoveryPending()) { "account_preference_recovery_journal_cleanup_failed" }
                }
            } catch (cleanup: Throwable) {
                if (failure == null) failure = cleanup else failure.addSuppressed(cleanup)
            }
            DeviceEvidence.writeJson("youtube-account-preferences-write.json", JSONObject()
                .put("dedicatedAccountIndex", 1).put("serverMutationConfirmed", changed)
                .put("independentReadbackConfirmed", readback).put("mutationAttempts", writes.get())
                .put("cleanupAttempted", cleanupAttempted).put("originalStateRestored", restored)
                .put("recoveryJournalRetained", recoveryPending())
                .put("initialEnabled", original.enabled).put("independentReads", readObservations)
                .put("failureKind", failure?.javaClass?.simpleName ?: JSONObject.NULL).toString(2))
        }
        failure?.let { throw it }
    }
}
