package com.hhst.youtubelite.data.media

import android.os.SystemClock
import android.webkit.CookieManager
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.account.data.MediaSignInService
import com.hhst.youtubelite.core.DeviceEvidence
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Explicitly verifies the emulator browser login without exposing its credentials. */
class MscLiveSignInAndroidTest {
    @Test fun validatesTheDedicatedEmulatorBrowserSession() = runBlocking<Unit>(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("network") == "1" && args.getString("mscLiveSignIn") == "1")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val http = GlobalContext.get().get<OkHttpClient>()
        val report = JSONObject().put("state", "starting")
        val started = SystemClock.elapsedRealtime()
        try {
            MediaClient(http).read { _, transport -> MediaSession.restore(transport) }
            if (!MediaSession.signedIn()) {
                var cookies = ""
                instrumentation.runOnMainSync {
                    cookies = CookieManager.getInstance().getCookie("https://www.youtube.com").orEmpty()
                }
                val session = WebSession(cookies, args.getString("webAccountIndex")?.toIntOrNull() ?: 0)
                assumeTrue("Log in through MSC WEB sign-in before running this check", session.signedIn)
                MediaSignInService(http).complete(session)
            }
            assertTrue(MediaSession.signedIn())
            assertTrue(MediaSession.accounts().isNotEmpty())
            assertNotNull(MediaSession.selectedAccount())
            assertEquals(MediaSession.snapshot(), MediaSession.coreSession().snapshot())
            report.put("state", "validated").put("signedIn", true)
                .put("accountCount", MediaSession.accounts().size)
                .put("accountIndex", MediaSession.snapshot().webSession!!.accountIndex)
                .put("brandSelected", MediaSession.snapshot().onBehalfOfUser != null)
                .put("persisted", !PreferencesAuthStore(instrumentation.targetContext)
                    .read(MediaSession.KEY_WEB_COOKIES).isNullOrBlank())
        } finally {
            report.put("elapsedMs", SystemClock.elapsedRealtime() - started)
            DeviceEvidence.writeJson("msc-live-sign-in.json", report.toString(2))
        }
    }
}
