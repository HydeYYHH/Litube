@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.diagnostics

import android.content.Context
import android.content.Intent
import androidx.annotation.Keep
import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.util.UnstableApi
import com.hhst.youtubelite.BuildConfig
import com.hhst.youtubelite.extractor.ExtractionDiagnostics
import com.hhst.youtubelite.player.PlaybackSession
import com.hhst.youtubelite.player.MediaKind
import com.hhst.youtubelite.player.datasource.PlayerDataSource
import com.hhst.youtubelite.player.engine.PlaybackApi
import com.hhst.youtubelite.shorts.ShortsActivity
import com.hhst.youtubelite.watch.WatchActivity
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.context.GlobalContext

/** Verification-only access to the optimized target's actual rendering state. */
@Keep
object PlaybackStartupProbe {
    private val stages = setOf("session", "request", "request-failure", "player-response", "player-failure", "page-parse", "script", "solver", "js", "token", "token-attempt",
        "playback-load", "stream-map", "cache-metadata-read", "cache-metadata-write", "cache-stream-write")
    private val detailStages = setOf("player-response", "player-failure", "request-failure", "token-attempt")
    private val playerEvents = setOf("extraction_complete", "source_resolved", "resume.selected", "media_source_submitted",
        "source.open", "source.first_bytes", "source.end", "source.failed", "media_load.started", "media_load.completed",
        "media_load.failed", "media_load.cancelled", "player_ready", "player_state", "first_frame", "first_audio",
        "video_decoder", "audio_decoder", "play_intent", "playing", "playback_suppression", "state_snapshot",
        "startup.playback_base", "startup.player_view_model", "startup.playback_activity", "startup.watch_base",
        "startup.watch_setup", "startup.media_runtime", "startup.track_selector", "startup.exoplayer",
        "startup.shorts_base", "startup.shorts_setup", "startup.shorts_resumed", "startup.shorts_selection", "media_handshake_retry")
    private val networkEvents = setOf("request.start", "request.dns_start", "request.dns_end", "request.connect_start",
        "request.connect_end", "request.tls_start", "request.tls_end", "request.request_sent", "request.headers",
        "request.body_start", "request.first_bytes", "request.body_transport_end", "request.end", "request.failed",
        "request.connection_attempt_failed", "request.slow_connect", "request.slow_headers", "request.slow_first_byte")
    private val numericFields = setOf("duration_ms", "dns_ms", "address_count", "connect_ms", "tls_ms", "headers_wait_ms",
        "first_byte_delay_ms", "http_status", "bytes_read", "expected_bytes", "transport_bytes", "data_type", "track_type",
        "bytes", "load_id", "position", "requested_length", "format_count", "stream_ms", "metadata_wait_ms", "wait_ms",
        "position_ms", "state", "media_identity_known", "play_when_ready", "is_playing", "reason", "valid",
        "surface_attached", "surface_valid", "surface_visible", "first_frame_rendered", "buffered_position_ms",
        "rendered_frames", "dropped_frames", "playback_state", "suppression_reason", "attempt")
    private val requests = linkedMapOf<String, Int>()
    private val failureTypes = setOf("IOException", "InterruptedIOException", "EOFException", "ProtocolException",
        "SocketException", "SocketTimeoutException", "ConnectException", "NoRouteToHostException", "UnknownHostException",
        "SSLException", "SSLHandshakeException", "SSLProtocolException", "SSLPeerUnverifiedException",
        "CertificateException", "CertPathValidatorException", "HttpDataSourceException", "InvalidResponseCodeException",
        "MediaNotReadyException", "InvalidMediaResponseException", "PlaybackException", "ExoPlaybackException")

    /** The caller polls before the recorder's 30-second ring expires. Only fixed fields leave the target. */
    @JvmStatic @Synchronized fun phaseSnapshot(afterSequence: Long, startedAtMillis: Long): String {
        val recent = AppLog.recentEvents()
        val events = JSONArray()
        recent.filter { it.sequence > afterSequence && it.elapsedMs >= startedAtMillis &&
            (it.category == "PLAYER" && it.event in playerEvents || it.category == "NETWORK" && it.event in networkEvents) }
            .forEach { event ->
                val fields = JSONObject()
                event.fields.forEach { (name, value) ->
                    if (name in numericFields && (value is Number || value is Boolean)) fields.put(name, value)
                }
                event.error?.causes?.let { causes ->
                    fields.put("failures", JSONArray(causes.map { cause ->
                        cause.type.substringAfterLast('.').takeIf { it in failureTypes } ?: "OTHER"
                    }))
                }
                val request = event.context?.requestId?.let { id ->
                    requests[id] ?: if (requests.size >= 512) 0 else (requests.size + 1).also { requests[id] = it }
                }
                events.put(JSONObject().put("sequence", event.sequence).put("stage", event.event)
                    .put("category", event.category).put("endMs", event.elapsedMs - startedAtMillis)
                    .put("request", request ?: JSONObject.NULL).put("fields", fields))
            }
        return JSONObject().put("sequence", recent.lastOrNull()?.sequence ?: afterSequence).put("events", events).toString()
    }

    @JvmStatic fun variant(): String = BuildConfig.BUILD_TYPE

    @JvmStatic fun requireFreshHost() {
        check(PlaybackSession.player.value == null) { "Cold playback requires a fresh process without a player" }
    }

    @JvmStatic fun entryIntent(context: Context, mode: String, videoId: String, startSeconds: Long): Intent =
        when (mode) {
            "watch" -> WatchActivity.intent(context, videoId).putExtra(WatchActivity.EXTRA_START_SECONDS, startSeconds)
            "shorts" -> {
                require(startSeconds == 0L) { "A new short starts at zero" }
                ShortsActivity.intent(context, startItemId = videoId)
            }
            else -> error("Unknown playback mode")
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    @JvmStatic fun matchesPlaybackMode(videoId: String, mode: String): Boolean {
        val player = PlaybackSession.player.value ?: return false
        val expected = when (mode) {
            "watch" -> MediaKind.WATCH
            "shorts" -> MediaKind.SHORTS
            else -> return false
        }
        return player.currentMediaKind == expected && player.uiState.value.videoId == videoId
    }

    @JvmStatic fun mark(): Long = GlobalContext.get().get<ExtractionDiagnostics>().mark()

    @JvmStatic fun clearMediaCache(context: Context): String {
        check(PlaybackSession.player.value == null) { "Player already exists" }
        val root = context.cacheDir.canonicalFile
        val directory = File(root, "player").canonicalFile
        check(directory.parentFile == root && directory.name == "player") { "Unexpected media cache directory" }
        // Application startup may already have opened SimpleCache; its API removes spans and updates the matching index without deleting an open database underneath it.
        val cache = PlayerDataSource.getCache(context)
        synchronized(cache) {
            check(PlaybackSession.player.value == null) { "Player already exists" }
            val keys = cache.keys.toList()
            val beforeBytes = cache.cacheSpace
            val beforeSpans = keys.sumOf { cache.getCachedSpans(it).size }
            keys.forEach(cache::removeResource)
            val remainingKeys = cache.keys.toList()
            val remainingSpans = remainingKeys.sumOf { cache.getCachedSpans(it).size }
            val remainingFiles = directory.walkTopDown().count { it.isFile && it.name.endsWith(".exo") }
            check(remainingKeys.isEmpty() && remainingSpans == 0 && cache.cacheSpace == 0L && remainingFiles == 0) {
                "Media cache did not become empty"
            }
            check(PlaybackSession.player.value == null) { "Player created during cache setup" }
            return JSONObject().put("clearRequested", true).put("cleared", true)
                .put("beforeKeys", keys.size).put("beforeSpans", beforeSpans).put("beforeBytes", beforeBytes)
                .put("afterKeys", remainingKeys.size).put("afterSpans", remainingSpans)
                .put("afterBytes", cache.cacheSpace).put("afterFiles", remainingFiles).toString()
        }
    }

    /** Null until the production activity has created and selected its own player. */
    @JvmStatic fun snapshotFor(videoId: String): LongArray? {
        if (PlaybackSession.player.value == null) return null
        val snapshot = GlobalContext.get().get<PlaybackApi>().snapshot.value
        if (snapshot.videoId != videoId) return null
        return longArrayOf(if (snapshot.prepared) 1 else 0,
            if (snapshot.firstFrameRendered) 1 else 0, if (snapshot.error != null) 1 else 0)
    }

    @JvmStatic fun report(mark: Long, endMark: Long, startedAtNanos: Long): String {
        val events = GlobalContext.get().get<ExtractionDiagnostics>().since(mark)
            .filter { endMark < 0 || it.sequence <= endMark }
        val phases = JSONArray()
        events.filter { it.stage in stages }.groupBy { it.stage }.forEach { (stage, values) ->
            phases.put(JSONObject().put("stage", stage).put("count", values.size)
                .put("aggregateDurationMs", values.sumOf { it.elapsedMillis.coerceAtLeast(0) }))
        }
        val timeline = JSONArray()
        events.filter { it.stage in stages }.forEach { event ->
            val entry = JSONObject().put("stage", event.stage).put("profile", event.profile)
                .put("endMs", ((event.recordedAtNanos - startedAtNanos) / 1_000_000).coerceAtLeast(0))
                .put("durationMs", event.elapsedMillis.coerceAtLeast(0))
                .put("httpStatus", event.httpStatus.takeIf { it in 100..599 } ?: JSONObject.NULL)
            if (event.stage in detailStages) entry.put("outcome", event.detail)
            timeline.put(entry)
        }
        return JSONObject().put("extractionRequests", events.count { it.stage == "request" })
            .put("playerResponses", events.count { it.stage == "player-response" })
            .put("eventsComplete", events.firstOrNull()?.sequence?.let { it == mark + 1 } ?: true)
            .put("requestScope", "all_extraction_in_interval").put("phases", phases).put("timeline", timeline).toString()
    }
}
