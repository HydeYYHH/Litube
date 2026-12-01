package com.hhst.youtubelite.diagnostics

import android.os.SystemClock
import com.hhst.youtubelite.extractor.ExtractionDiagnostics
import com.hhst.youtubelite.player.PlaybackSession
import com.hhst.youtubelite.player.engine.PlaybackApi
import com.hhst.youtubelite.player.engine.PlaybackSnapshot
import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.context.GlobalContext

/** Interval measurements contain no media identities, addresses or response text. */
internal class StartupMeasurement(private val diagnostics: ExtractionDiagnostics) {
    val startedAt = SystemClock.elapsedRealtime()
    private val startedAtNanos = System.nanoTime()
    private val mark = diagnostics.mark()
    private var selectedAt: Long? = null
    private var preparedAt: Long? = null
    private var frameAt: Long? = null
    private var launchReturnedAt: Long? = null
    private var endMark: Long? = null
    private var failed = false

    /** Waits for the production host to create its player; observing never creates a cold engine. */
    fun observeInBackground(selectedId: () -> String?): Closeable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.launch {
            PlaybackSession.player.filterNotNull().first()
            val player = GlobalContext.get().get<PlaybackApi>()
            while (isActive) {
                observe(selectedId(), player.snapshot.value)
                delay(10)
            }
        }
        return Closeable { scope.cancel() }
    }

    @Synchronized fun launchReturned() { launchReturnedAt = SystemClock.elapsedRealtime() }

    @Synchronized fun observe(selectedId: String?, snapshot: PlaybackSnapshot): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (selectedId == null || snapshot.videoId != selectedId) return false
        if (selectedAt == null) selectedAt = now
        failed = snapshot.error != null
        if (snapshot.prepared && preparedAt == null) preparedAt = now
        if (snapshot.firstFrameRendered && frameAt == null) {
            frameAt = now
            endMark = diagnostics.mark()
        }
        return frameAt != null
    }

    @Synchronized fun reachedFirstFrame(): Boolean = frameAt != null
    @Synchronized fun elapsedMillis(): Long = (frameAt ?: SystemClock.elapsedRealtime()) - startedAt

    @Synchronized fun result(index: Int): JSONObject {
        val events = diagnostics.since(mark).filter { endMark?.let { end -> it.sequence <= end } ?: true }
        val phaseNames = setOf("session", "request", "request-failure", "player-response", "player-failure", "page-parse", "script", "solver", "js", "token", "token-attempt",
            "playback-load", "stream-map", "cache-metadata-read", "cache-metadata-write", "cache-stream-write")
        val phases = JSONArray()
        events.filter { it.stage in phaseNames }.groupBy { it.stage }.forEach { (stage, stageEvents) ->
            phases.put(JSONObject().put("stage", stage).put("count", stageEvents.size)
                .put("aggregateDurationMs", stageEvents.sumOf { it.elapsedMillis.coerceAtLeast(0) }))
        }
        val timeline = JSONArray()
        events.filter { it.stage in phaseNames }.forEach { event ->
            val entry = JSONObject().put("stage", event.stage).put("profile", event.profile)
                .put("endMs", ((event.recordedAtNanos - startedAtNanos) / 1_000_000).coerceAtLeast(0))
                .put("durationMs", event.elapsedMillis.coerceAtLeast(0))
                .put("httpStatus", event.httpStatus.takeIf { it in 100..599 } ?: JSONObject.NULL)
            if (event.stage in setOf("player-response", "player-failure", "request-failure", "token-attempt")) entry.put("outcome", event.detail)
            timeline.put(entry)
        }
        return JSONObject().put("index", index)
            .put("selectedMs", selectedAt?.minus(startedAt) ?: JSONObject.NULL)
            .put("preparedMs", preparedAt?.minus(startedAt) ?: JSONObject.NULL)
            .put("firstFrameMs", frameAt?.minus(startedAt) ?: JSONObject.NULL)
            .put("launchReturnedMs", launchReturnedAt?.minus(startedAt) ?: JSONObject.NULL)
            .put("firstFrame", frameAt != null).put("failed", failed)
            .put("extractionRequests", events.count { it.stage == "request" })
            .put("playerResponses", events.count { it.stage == "player-response" })
            .put("eventsComplete", events.firstOrNull()?.sequence?.let { it == mark + 1 } ?: true)
            .put("requestScope", "all_extraction_in_interval")
            .put("phases", phases)
            .put("timeline", timeline)
    }
}
