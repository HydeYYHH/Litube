package com.hhst.youtubelite.extractor

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.data.media.ContentSource
import com.hhst.youtubelite.diagnostics.DiagnosticRedaction
import com.hhst.youtubelite.player.datasource.StreamSelection
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Explicit live-source diagnostic. It never discovers, connects to, or controls any receiver. */
class LiveCastCatalogAndroidTest {
    @Test fun readTheSelectedVideoCatalogWithoutStartingAnyCast():Unit=runBlocking {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue("Requires explicit -e network 1",args.getString("network")=="1")
        assertFalse("Live probe must not use fixture repositories",ContentSource.fixtures)
        val id=args.getString("catalogVideoId") ?: "fDjbYXl-jXo"
        assertEquals(id,VideoId.parse(id))
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val extractor=GlobalContext.get().get<Extractor>()
        val report=JSONObject().put("videoId",id).put("receiverContacted",false).put("castStarted",false)
            .put("sourceCatalogOnly",true).put("coldCacheClaimed",false).put("performanceAccepted",false)
        val rows=JSONArray()
        try {
            repeat(2) { index ->
                val started=SystemClock.elapsedRealtimeNanos()
                val (metadata,stream)=withTimeout(90_000) { extractor.awaitMedia(id) }
                val elapsed=(SystemClock.elapsedRealtimeNanos()-started)/1_000_000.0
                val formats=JSONArray()
                stream.formats.forEach { format -> formats.put(JSONObject()
                    .put("height",format.height).put("mimeType",format.mimeType).put("codec",format.codec)
                    .put("videoOnly",format.videoOnly).put("audioOnly",format.audioOnly)
                    .put("bitrate",format.bitrate).put("itag",format.itag)
                    .put("client",format.requestPlan?.client?.name)) }
                rows.put(JSONObject().put("invocation",index+1).put("elapsedMs",elapsed)
                    .put("metadataMatchesRequestedId",metadata.id==id).put("live",metadata.isLive)
                    .put("hlsAvailable",!stream.hlsUrl.isNullOrBlank()).put("dashAvailable",!stream.dashUrl.isNullOrBlank())
                    .put("manifestProtocols",JSONArray(stream.manifests.map { it.protocol.name }))
                    .put("maxMuxedHeight",stream.formats.filter { StreamSelection.isMuxed(it) }.maxOfOrNull { it.height } ?: 0)
                    .put("maxVideoHeight",stream.formats.maxOfOrNull { it.height } ?: 0).put("formats",formats))
                assertEquals(id,metadata.id)
                assertTrue("Source must contain playable media",stream.formats.any { it.url.isNotBlank() } ||
                    !stream.hlsUrl.isNullOrBlank() || !stream.dashUrl.isNullOrBlank())
            }
            report.put("sourceReadPassed",true)
        } catch(failure:Throwable) {
            report.put("sourceReadPassed",false).put("error",DiagnosticRedaction.text(failure.stackTraceToString()))
            throw failure
        } finally {
            report.put("invocations",rows)
            File(app.filesDir,"live-cast-catalog.json").writeText(report.toString())
        }
    }
}
