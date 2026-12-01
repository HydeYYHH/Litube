package com.hhst.youtubelite.data.media

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.DeviceEvidence
import com.liskovsoft.youtubeapi.videoinfo.V2.ledgerScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Measures cached contexts only after a single explicit server-verified restore. */
class MscLiveSessionContextAndroidTest {
    @Test fun repeatedFreshContextsAvoidCredentialReadsAndWrites() = runBlocking<Unit>(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("network") == "1" && args.getString("mscLiveSessionContext") == "1")
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val store = CountingAuthStore(PreferencesAuthStore(target))
        MediaSession.initialize(store)
        MediaClient(GlobalContext.get().get<OkHttpClient>()).read { _, transport -> MediaSession.restore(transport) }
        assumeTrue("A saved WEB login is required", MediaSession.signedIn())
        val initial = MediaSession.snapshot()
        val scope = initial.ledgerScope()
        val phases = JSONArray()
        val calls = (args.getString("liveSessionCalls")?.toIntOrNull() ?: 20).coerceIn(1, 100)
        try {
            repeat(3) { round ->
                store.reads = 0
                store.writes = 0
                val started = SystemClock.elapsedRealtimeNanos()
                repeat(calls) {
                    assertEquals(initial, MediaSession.freshContext())
                    assertEquals(initial, MediaSession.coreSession().snapshot())
                    assertEquals(scope, MediaSession.snapshot().ledgerScope())
                }
                val elapsed = SystemClock.elapsedRealtimeNanos() - started
                assertEquals(0, store.reads)
                assertEquals(0, store.writes)
                phases.put(JSONObject().put("round", round + 1).put("calls", calls)
                    .put("wallMs", elapsed / 1_000_000.0).put("authReadAttempts", store.reads)
                    .put("authWriteAttempts", store.writes))
            }
        } finally {
            DeviceEvidence.writeJson("msc-live-session-context.json", JSONObject()
                .put("phases", phases).put("signedIn", MediaSession.signedIn()).toString(2))
        }
    }
    private class CountingAuthStore(private val delegate: AuthStore) : AuthStore {
        var reads = 0
        var writes = 0
        override fun read(key: String): String? { reads++; return delegate.read(key) }
        override fun write(key: String, value: String?) { writes++; delegate.write(key, value) }
    }
}
