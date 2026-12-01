package com.hhst.youtubelite.data.media

import android.os.Bundle
import android.os.SystemClock
import android.webkit.CookieManager
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.core.DeviceEvidence
import com.hhst.youtubelite.extractor.Extractor
import com.hhst.youtubelite.extractor.ExtractionTestActivity
import com.hhst.youtubelite.extractor.PlaybackDemand
import com.hhst.youtubelite.extractor.PlaybackResolutionException
import com.hhst.youtubelite.extractor.Stream
import com.hhst.youtubelite.player.datasource.MediaSourceResolver
import com.hhst.youtubelite.player.engine.defaultLoadControl
import com.liskovsoft.youtubeapi.videoinfo.V2.*
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Opt-in Music acceptance using the host's existing login, transport and audio pipeline. */
@UnstableApi
class MscMusicAndroidTest {
    @get:Rule val activity = ActivityScenarioRule(ExtractionTestActivity::class.java)
    private val report = JSONObject()
    private val checks = JSONArray()
    private var evidenceFile = "msc-music-acceptance.json"
    private fun save() = DeviceEvidence.writeJson(evidenceFile, report.put("checks", checks).toString(2))
    // MediaClient propagates Exceptions from workers; preserve assertion failures across that boundary.
    private inline fun <T> workerChecks(block: () -> T): T = try { block() }
        catch (failure: AssertionError) { throw IllegalStateException("Music acceptance assertion failed", failure) }

    private fun liveHttp(args: Bundle): OkHttpClient = GlobalContext.get().get<OkHttpClient>().newBuilder()
        .cache(null).followRedirects(false).followSslRedirects(false).callTimeout(35, TimeUnit.SECONDS).apply {
            args.getString("liveProxyHost")?.let { host ->
                proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(host, args.getString("liveProxyPort")?.toIntOrNull() ?: 7890)))
            }
        }.build()

    @Test(timeout = 300_000) fun catalogAndLibraryUseTheExistingYoutubeSession() = runBlocking<Unit>(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("network") == "1" && args.getString("musicLive") == "1")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val http = liveHttp(args)
        val started = SystemClock.elapsedRealtime()
        report.put("outcome", "running").put("separateMusicLogin", false)
        var selectedSongId: String? = null
        try {
            val publicClient = MediaClient(http) { RequestContext(language = "en", region = "US") }
            publicClient.readIdempotent { context, transport -> workerChecks {
                val music = MusicSession(AccountSession(context), transport)
                for (feed in MusicFeed.entries) {
                    val page = check("public_${feed.name.lowercase()}") { music.feed(feed).requireValue().page }
                    assertTrue("${feed.name} had no items", page.items.isNotEmpty())
                    if (feed == MusicFeed.MOODS_AND_GENRES) {
                        val params = requireNotNull(page.items.firstOrNull { it.kind == MusicItemKind.GENRE && it.params != null }?.params)
                        check("genre") { music.genre(params).requireValue().page }.also { assertTrue(it.items.isNotEmpty()) }
                    }
                }
                var songPage: MusicCatalogPage? = null
                for (filter in MusicSearchFilter.entries) {
                    val searchResult = music.search("Oasis Wonderwall", filter).requireValue()
                    record("search_${filter.name.lowercase()}", searchResult.page.items.size)
                    assertTrue("${filter.name} search returned no items", searchResult.page.items.isNotEmpty())
                    if (filter == MusicSearchFilter.SONGS) {
                        songPage = searchResult
                        selectedSongId = searchResult.page.items.firstOrNull { it.available && it.videoId != null }?.videoId
                    }
                    if (filter == MusicSearchFilter.ALBUMS) {
                        val id = requireNotNull(searchResult.page.items.firstNotNullOfOrNull { it.browseId })
                        check("album") { music.album(id).requireValue().page }.also { assertTrue(it.items.isNotEmpty()) }
                    }
                    if (filter == MusicSearchFilter.ARTISTS) {
                        val id = requireNotNull(searchResult.page.items.firstNotNullOfOrNull { it.browseId })
                        check("artist") { music.artist(id).requireValue().page }.also { assertTrue(it.items.isNotEmpty()) }
                    }
                    if (filter == MusicSearchFilter.PLAYLISTS) {
                        val id = requireNotNull(searchResult.page.items.firstNotNullOfOrNull { it.playlistId })
                        check("playlist") { music.playlist(id).requireValue().page }.also { assertTrue(it.items.isNotEmpty()) }
                    }
                }
                val cursor = requireNotNull(songPage!!.next) { "No song-search continuation" }
                check("search_next") { music.next(cursor).requireValue().page }.also { assertTrue(it.items.isNotEmpty()) }
                val suggestions = music.suggestions("Wonderw").requireValue()
                assertTrue(suggestions.isNotEmpty()); record("suggestions", suggestions.size)
                val songId = requireNotNull(selectedSongId)
                val details = music.details(songId).requireValue()
                assertEquals(songId, details.queue.current?.videoId)
                record("track_details", details.queue.items.size)
                val lyrics = music.lyrics(details).requireValue()
                assertTrue(lyrics.text.isNotBlank()); record("lyrics", lyrics.text.length)
                check("related") { music.related(details).requireValue().page }.also { assertTrue(it.items.isNotEmpty()) }
                val radio = music.radio(songId).requireValue()
                assertTrue(radio.queue.items.size > 1); record("radio", radio.queue.items.size)
                radio.next?.let { next ->
                    val page = music.nextQueue(next).requireValue()
                    assertTrue(page.queue.items.isNotEmpty()); record("radio_next", page.queue.items.size)
                }
            } }
            // Restore existing host storage exactly as ordinary app startup does; no login flow is opened.
            MediaClient(http).read { _, transport -> MediaSession.restore(transport, retry = true) }
            report.put("restoredYoutubeSession", MediaSession.snapshot().signedIn)
            if (!MediaSession.snapshot().signedIn) {
                // Older acceptance installs retained the browser login without persisted MSC cookies.
                val cookies = AtomicReference<String>()
                instrumentation.runOnMainSync {
                    cookies.set(CookieManager.getInstance().getCookie("https://www.youtube.com").orEmpty())
                }
                val existing = WebSession(cookies.get())
                assertTrue("Existing YouTube browser session unavailable", existing.signedIn)
                val selectedAccountId = PreferencesAuthStore(instrumentation.targetContext).read(MediaSession.KEY_ACCOUNT_ID)
                MediaClient(http).read { _, transport -> MediaSession.completeSignIn(existing, transport) }
                selectedAccountId?.let(MediaSession::selectAccount)
            }
            val sharedSession = MediaSession.snapshot()
            assertTrue("Existing YouTube account unavailable to Music", sharedSession.signedIn)
            val signedIn = MediaClient(http, MediaSession::snapshot)
            signedIn.readIdempotent { context, transport -> workerChecks {
                val music = MusicSession(MediaSession.coreSession(), transport)
                check("signed_in_home") { music.feed().requireValue().page }.also { assertTrue(it.items.isNotEmpty()) }
                for (section in MusicLibrarySection.entries) {
                    val label = "library_${section.name.lowercase()}"
                    val libraryResult = music.library(section).requireValue()
                    record(label, libraryResult.page.items.size)
                    val expected = when (section) {
                        MusicLibrarySection.PLAYLISTS -> setOf(MusicItemKind.PLAYLIST)
                        MusicLibrarySection.ALBUMS -> setOf(MusicItemKind.ALBUM)
                        MusicLibrarySection.ARTISTS, MusicLibrarySection.SUBSCRIPTIONS -> setOf(MusicItemKind.ARTIST)
                        else -> setOf(MusicItemKind.SONG, MusicItemKind.VIDEO, MusicItemKind.EPISODE)
                    }
                    assertTrue("$label returned unexpected item types", libraryResult.page.items.all { it.kind in expected })
                    if (section == MusicLibrarySection.ARTISTS || section == MusicLibrarySection.SUBSCRIPTIONS) {
                        libraryResult.page.items.firstNotNullOfOrNull { it.browseId }?.let { browseId ->
                            check("${label}_artist") { music.artist(browseId).requireValue().page }
                                .also { assertTrue("$label artist navigation was empty", it.items.isNotEmpty()) }
                        }
                    }
                    libraryResult.next?.let { next ->
                        val page = music.next(next).requireValue().page
                        assertTrue("${label}_next returned unexpected item types", page.items.all { it.kind in expected })
                        record("${label}_next", page.items.size)
                    }
                }
                assertEquals(context.accountId, MediaSession.snapshot().accountId)
                assertSame(sharedSession.webSession, MediaSession.snapshot().webSession)
                report.put("sameYoutubeSession", true)

                // Exercise invalidation against real server-issued cursors without signing the host out.
                val isolated = AccountSession(context)
                var calls = 0
                val observed = object : HttpClient {
                    override fun execute(request: HttpRequest): HttpReply { calls++; return transport.execute(request) }
                }
                val isolatedMusic = MusicSession(isolated, observed)
                val search = isolatedMusic.search("Oasis", MusicSearchFilter.SONGS).requireValue()
                val cursor = requireNotNull(search.next)
                val track = isolatedMusic.details(requireNotNull(search.page.items.firstNotNullOfOrNull { it.videoId })).requireValue()
                val before = calls
                isolated.clear()
                assertEquals(RequestFailure.CANCELLED, isolatedMusic.next(cursor).error?.kind)
                assertEquals(RequestFailure.CANCELLED, isolatedMusic.lyrics(track).error?.kind)
                assertEquals(RequestFailure.AUTH, isolatedMusic.library(MusicLibrarySection.SONGS).error?.kind)
                assertEquals(before, calls)
                assertTrue(MediaSession.snapshot().signedIn)
                record("logout_invalidates_music_handles_without_io", 3)
            } }
            report.put("outcome", "passed")
        } catch (failure: Throwable) {
            report.put("outcome", "failed").put("failureType", failure.javaClass.simpleName)
            if (failure is MediaException) report.put("failureKind", failure.failure.kind.name).put("failureCode", failure.failure.code)
            throw failure
        } finally { report.put("elapsedMs", SystemClock.elapsedRealtime() - started); save() }
    }

    @Test(timeout = 300_000) fun sustainedMusicAudioUsesHostPipeline() = runBlocking<Unit>(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("network") == "1" && args.getString("musicLive") == "1")
        evidenceFile = "msc-music-audio.json"
        report.put("outcome", "running").put("separateMusicLogin", false)
        try {
            MediaClient(liveHttp(args)).read { _, transport -> MediaSession.restore(transport, retry = true) }
            val sharedSession = MediaSession.snapshot()
            report.put("signedInYoutubeSession", sharedSession.signedIn)
            if (args.getString("requireSignedIn") == "1") assertTrue("Existing YouTube account required for audio acceptance", sharedSession.signedIn)
            playAudio(args.getString("musicVideoId") ?: "hpSrLjc5SMs", args.getString("playSeconds")?.toIntOrNull() ?: 120)
            assertEquals(sharedSession.accountId, MediaSession.snapshot().accountId)
            assertSame(sharedSession.webSession, MediaSession.snapshot().webSession)
            report.put("sameYoutubeSession", true)
            report.put("outcome", "passed")
        } catch (failure: Throwable) {
            report.put("outcome", "failed").put("failureType", failure.javaClass.simpleName)
            if (failure is MediaException) report.put("failureKind", failure.failure.kind.name).put("failureCode", failure.failure.code)
            if (failure is PlaybackResolutionException) {
                val attempts = JSONArray()
                failure.diagnostics?.attempts?.forEach { attempt ->
                    attempts.put(JSONObject().put("client", attempt.client.name).put("authenticated", attempt.authenticated)
                        .put("status", attempt.status).put("errorKind", attempt.error?.kind?.name)
                        .put("errorCode", attempt.error?.code).put("cause", attempt.error?.cause))
                }
                report.put("playbackFailure", JSONObject().put("kind", failure.error.kind.name).put("code", failure.error.code)
                    .put("accountState", failure.diagnostics?.accountState)
                    .put("configurationSource", failure.diagnostics?.configurationSource).put("attempts", attempts))
            }
            report.put("extractionDiagnostics", GlobalContext.get().get<Extractor>().extractionDiagnostics())
            throw failure
        } finally { save() }
    }

    private fun check(label: String, block: () -> MusicPage): MusicPage = block().also { record(label, it.items.size) }
    private fun record(label: String, count: Int) {
        checks.put(JSONObject().put("check", label).put("count", count).put("outcome", "passed")); save()
    }

    private suspend fun playAudio(videoId: String, seconds: Int) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val extractor = GlobalContext.get().get<Extractor>()
        val extraction = extractor.extract(videoId, demand = PlaybackDemand(Int.MAX_VALUE, null, true, emptySet()))
        val stream = extraction.stream.await()
        val metadata = extraction.metadata.await()
        val audio = Stream().also { input ->
            input.copyFrom(stream)
            input.formats = input.formats.filter { it.audioOnly }
            input.hlsUrl = null; input.dashUrl = null
        }
        report.put("sourceClients", JSONArray(audio.formats.mapNotNull { it.requestPlan?.client?.name }.distinct()))
            .put("audioOnlyFormatCount", audio.formats.size)
        val source = GlobalContext.get().get<MediaSourceResolver>().resolve(audio, metadata)
        val failure = AtomicReference<String>()
        lateinit var player: ExoPlayer
        instrumentation.runOnMainSync {
            player = ExoPlayer.Builder(instrumentation.targetContext).setLoadControl(defaultLoadControl()).build().apply {
                volume = 0f
                trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) { failure.set(error.errorCodeName) }
                })
                setMediaSource(source.mediaSource); prepare(); play()
            }
        }
        data class Sample(val position: Long, val playing: Boolean, val decoded: Int)
        fun sample(): Sample {
            val result = AtomicReference<Sample>()
            instrumentation.runOnMainSync {
                player.audioDecoderCounters?.ensureUpdated()
                result.set(Sample(player.currentPosition, player.isPlaying, player.audioDecoderCounters?.renderedOutputBufferCount ?: 0))
            }
            return result.get()
        }
        val started = SystemClock.elapsedRealtime()
        var played = 0L
        var previous = sample()
        var seeked = false
        var resumedAfterSeek = false
        var pausedAndResumed = false
        try {
            while (played < seconds * 1000L && SystemClock.elapsedRealtime() - started < (seconds + 90L) * 1000L) {
                assertNull("Audio playback failed", failure.get())
                delay(500)
                val current = sample()
                val delta = current.position - previous.position
                if (current.playing && delta in 1..1500) played += delta
                if (!seeked && played > 5_000 && metadata.duration > seconds + 65) {
                    instrumentation.runOnMainSync { player.seekTo(60_000) }; seeked = true
                }
                if (seeked && current.playing && current.position >= 61_000) resumedAfterSeek = true
                if (!pausedAndResumed && played > 10_000) {
                    instrumentation.runOnMainSync { player.pause() }
                    delay(300)
                    val paused = sample()
                    delay(700)
                    assertFalse(sample().playing)
                    assertTrue("Audio position advanced while paused", sample().position - paused.position < 150)
                    instrumentation.runOnMainSync { player.play() }
                    pausedAndResumed = true
                }
                previous = current
            }
            val final = sample()
            report.put("audio", JSONObject().put("playedMs", played).put("decodedBuffers", final.decoded)
                .put("seeked", seeked).put("resumedAfterSeek", resumedAfterSeek).put("pausedAndResumed", pausedAndResumed))
            assertTrue("Audio did not decode", final.decoded > 0)
            assertTrue("Audio did not sustain playback", played >= seconds * 1000L)
            if (seeked) assertTrue("Audio did not resume after seek", resumedAfterSeek)
            record("sustained_audio", seconds)
        } finally { instrumentation.runOnMainSync { player.release() }; save() }
    }
}
