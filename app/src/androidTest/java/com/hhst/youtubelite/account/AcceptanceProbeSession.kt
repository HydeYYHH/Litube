package com.hhst.youtubelite.account

import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.PreferencesAuthStore
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.io.File
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.koin.core.context.GlobalContext

/** Opt-in private input is removed before any network request or report is made. */
internal suspend fun restoreAcceptanceProbeSession() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val input = File(context.filesDir, "msc-readonly-session-input.json")
    val supplied = if (InstrumentationRegistry.getArguments().getString("acceptanceSession") == "1") {
        check(input.isFile && input.length() in 1L..262_144L) { "private_session_input_required" }
        try {
            val data = JSONObject(input.readText())
            WebSession(data.getString("cookies"), data.optInt("accountIndex", 0))
        } finally {
            check(input.delete()) { "private_session_input_cleanup_failed" }
        }
    } else null
    MediaSession.initialize(PreferencesAuthStore(context))
    MediaClient(GlobalContext.get().get<OkHttpClient>()).read { _, http ->
        if (supplied != null) MediaSession.completeSignIn(supplied, http) else MediaSession.restore(http)
    }
}
