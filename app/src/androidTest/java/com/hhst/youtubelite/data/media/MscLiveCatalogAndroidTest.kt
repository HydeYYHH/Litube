package com.hhst.youtubelite.data.media

import androidx.test.platform.app.InstrumentationRegistry
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.loadSearch
import com.liskovsoft.youtubeapi.videoinfo.V2.loadVisitorSession
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class MscLiveCatalogAndroidTest {
    @Test fun publicSearchExposesTheServerDateFilter() = runBlocking(Dispatchers.IO) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("network") == "1" && arguments.getString("mscSearchFilterShape") == "1")
        val identity = AtomicReference(RequestContext(language = "en", region = "US", generation = 700_002))
        val base = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS).callTimeout(35, TimeUnit.SECONDS).build()
        val probe = MscLiveNetworkProbe(base,
            arguments.getString("liveProxyHost")?.takeIf(String::isNotBlank),
            arguments.getString("liveProxyPort")?.toIntOrNull() ?: 0) { identity.get() }
        try {
            withTimeout(90_000) {
                identity.set(probe.client.read { context, http -> loadVisitorSession(context, http).requireValue()
                    .requestContext(context.language, context.region, context.generation) })
                val page = probe.client.read { context, http -> loadSearch("blender open movie", context, http = http).requireValue() }
                assertTrue("The WEB dialog must expose its date capability", page.filters.any { it.title.equals("This year", true) && it.params != null })
            }
        } finally {
            probe.http.connectionPool.evictAll()
            probe.http.dispatcher.executorService.shutdown()
        }
    }
}
