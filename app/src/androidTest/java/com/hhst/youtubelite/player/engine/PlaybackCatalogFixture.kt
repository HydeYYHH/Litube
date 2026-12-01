package com.hhst.youtubelite.player.engine

import com.hhst.youtubelite.core.PreferenceStore
import com.hhst.youtubelite.data.media.*
import com.hhst.youtubelite.music.presentation.MusicPlayback
import com.hhst.youtubelite.extractor.Extractor
import com.hhst.youtubelite.extension.PreferenceKeys
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpReply
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import com.hhst.youtubelite.shorts.data.ShortsMediaPreloader
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.koin.core.context.GlobalContext
import com.hhst.youtubelite.player.QueueRepository

/** Production native routes and protocol adapters, with deterministic catalogue and media transports. */
internal class PlaybackCatalogFixture(private val playback: OfflineWatchFixture) : AutoCloseable {
    private val koin = GlobalContext.get()
    private val previous = koin.get<ContentRepositories>()
    private val previousClient = koin.get<MediaClient>()
    private val oldFixtures = ContentSource.fixtures
    private val koinExtractor = koin.get<Extractor>()
    private val preferences = PreferenceStore.of(playback.app, "playback-caller-matrix")
    private val preloader = koin.get<ShortsMediaPreloader>()
    private val preloadExtractor = preloader.javaClass.getDeclaredField("extractor").apply { isAccessible = true }
    private val originalExtractor = preloadExtractor.get(preloader)
    private val music: MusicPlayback? = playback.model.musicPlayback
    private val musicRepository = MusicPlayback::class.java.getDeclaredField("repository").apply { isAccessible = true }
    private val originalMusic = music?.let(musicRepository::get)
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val payload = request.body?.let { body -> Buffer().also(body::writeTo).readUtf8() }.orEmpty()
        val input = runCatching { JSONObject(payload) }.getOrElse { JSONObject() }
        val browse = input.optString("browseId")
        val musicRequest = request.url.host == "music.youtube.com"
        val body = when {
            request.url.encodedPath.endsWith("/account/get_account_menu") || request.url.encodedPath.endsWith("/account/accounts_list") ->
                """{"accountItem":{"accountId":"matrix","accountName":{"simpleText":"Playback matrix"},"isSelected":true}}"""
            musicRequest && request.url.encodedPath.endsWith("/next") ->
                musicProtocolQueue().replace("abcdefghijk", input.optString("videoId", VIDEO))
            musicRequest -> musicPage(browse)
            request.method == "GET" && request.url.encodedPath.startsWith("/shorts") ->
                "<script>var ytInitialData = $shorts;</script>"
            request.url.encodedPath.contains("reel_watch_sequence") -> shorts
            request.url.encodedPath.endsWith("/next") -> watch
            request.url.encodedPath.endsWith("/player") ->
                """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$VIDEO","title":"Matrix video","author":"Author","channelId":"$CHANNEL","viewCount":"1000"}}"""
            request.url.encodedPath.endsWith("/search") -> catalogSearchFixture("""{"contents":[$video,$shortShelf]}""")
            browse.startsWith("VL") -> playlist(browse.removePrefix("VL"))
            browse == CHANNEL -> channel(input.optString("params"))
            else -> page
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("matrix")
            .body(body.toResponseBody()).build()
    }.build()
    val sources = ContentRepositories(MediaClient(http, MediaSession::snapshot), preferences,
        coreSession = CatalogTestSession(MediaSession::snapshot))

    init {
        ContentSource.fixtures = false
        koin.declare(sources, allowOverride = true)
        koin.declare(sources.client, allowOverride = true)
        MediaSession.initialize(MemoryAuthStore())
        MediaSession.completeSignIn(WebSession("SAPISID=playback-matrix"), object : HttpClient {
            override fun execute(request: HttpRequest) = HttpReply(200,
                """{"accountItem":{"accountId":"matrix","accountName":{"simpleText":"Playback matrix"},"isSelected":true}}""")
        })
        playback.instrumentation.runOnMainSync {
            // The synthetic account is reused across instrumentation runs; its persisted queue must not become another run's implicit program.
            koin.get<QueueRepository>().clear()
            val extractor = playback.engine.javaClass.getDeclaredField("extractor").apply { isAccessible = true }.get(playback.engine) as Extractor
            koin.declare(extractor, allowOverride = true)
            preloader.cancel()
            preloadExtractor.set(preloader, extractor)
            music?.let { it.reset(); musicRepository.set(it, sources.music) }
        }
    }

    override fun close() {
        playback.instrumentation.runOnMainSync {
            preloader.cancel()
            preloadExtractor.set(preloader, originalExtractor)
            music?.let { it.reset(); musicRepository.set(it, originalMusic) }
        }
        koin.declare(previous, allowOverride = true)
        koin.declare(previousClient, allowOverride = true)
        koin.declare(koinExtractor, allowOverride = true)
        ContentSource.fixtures = oldFixtures
        MediaSession.initialize(PreferencesAuthStore(playback.app)) {
            playback.prefs.isEnabled(PreferenceKeys.PRIVATE_BROWSING)
        }
        preferences.clearAll()
        http.connectionPool.evictAll()
        http.dispatcher.executorService.shutdown()
    }

    private fun channel(selected: String) = """{
        "metadata":{"channelMetadataRenderer":{"externalId":"$CHANNEL","title":"Matrix channel"}},
        "contents":{"twoColumnBrowseResultsRenderer":{"tabs":[${listOf("home", "videos", "shorts", "streams", "playlists", "search").joinToString(",") { tab ->
            """{"tabRenderer":{"tabIdentifier":"$tab","title":"${tab.replaceFirstChar(Char::uppercaseChar)}","selected":${tab == selected.ifBlank { "home" }},
                "endpoint":{"browseEndpoint":{"browseId":"$CHANNEL","params":"$tab"}},
                "content":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[${if (tab == "streams") liveVideo else video}]}}]}}}}"""
        }}]}}}"""

    companion object {
        const val VIDEO = "matrixVid01"
        const val SECOND = "matrixVid02"
        const val CHANNEL = "UC_x5XG1OV2P6uZZ5FSM9Ttw"
        const val PLAYLIST = "PLmatrix"
        const val PLAYLIST_VIDEO = "plvideo0001"
        const val LIVE_VIDEO = "channelLive"
        const val MUSIC_PRIMARY = "musicVid001"
        const val MUSIC_SECONDARY = "musicVid002"
        private val video = """{"videoRenderer":{"videoId":"$VIDEO","title":{"simpleText":"Matrix video"},
            "longBylineText":{"runs":[{"text":"Author","navigationEndpoint":{"browseEndpoint":{"browseId":"$CHANNEL"}}}]},
            "lengthText":{"simpleText":"10:00"},"viewCountText":{"simpleText":"1K views"}}}"""
        private val liveVideo = video.replace(VIDEO, LIVE_VIDEO).replace("\"videoId\":",
            "\"badges\":[{\"metadataBadgeRenderer\":{\"label\":\"LIVE\",\"style\":\"BADGE_STYLE_TYPE_LIVE_NOW\"}}],\"videoId\":")
        private fun musicPage(browse: String): String {
            val id = if (browse.contains("history")) MUSIC_SECONDARY else MUSIC_PRIMARY
            val page = musicProtocolPage(token = null, controls = false).replace("abcdefghijk", id)
            return if (browse.contains("history")) page else page.replace(musicProtocolItem(MUSIC_PRIMARY),
                musicProtocolItem(MUSIC_PRIMARY) + "," + musicProtocolItem(MUSIC_SECONDARY, "Second song"))
        }
        private val shortShelf = """{"reelShelfRenderer":{"title":{"simpleText":"Shorts"},"items":[{"reelItemRenderer":{"videoId":"$SECOND","headline":{"simpleText":"Matrix short"}}}]}}"""
        private val page = """{"contents":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[$video,$shortShelf]}}]}}}"""
        private val shorts = """{"replacementEndpoint":{"reelWatchEndpoint":{"videoId":"$VIDEO"}},"entries":[{"command":{"reelWatchEndpoint":{"videoId":"$SECOND"}}}],"sequenceContinuation":"matrix-next"}"""
        private val watch = """{"contents":{"twoColumnWatchNextResults":{"results":{"results":{"contents":[
            {"videoPrimaryInfoRenderer":{"title":{"simpleText":"Matrix video"},"viewCount":{"videoViewCountRenderer":{"viewCount":{"simpleText":"1K views"}}}}},
            {"videoSecondaryInfoRenderer":{"owner":{"videoOwnerRenderer":{"title":{"simpleText":"Author"},"navigationEndpoint":{"browseEndpoint":{"browseId":"$CHANNEL"}}}},"description":{"simpleText":"Matrix description"}}}]}}
            ,"secondaryResults":{"secondaryResults":{"results":[${video.replace(VIDEO, SECOND)}]}}}}}"""
        private fun playlist(id: String): String {
            val videos = if (id.startsWith("OLAK")) listOf(MUSIC_PRIMARY, MUSIC_SECONDARY) else listOf(PLAYLIST_VIDEO, "plvideo0002")
            return """{"metadata":{"playlistMetadataRenderer":{"title":"Matrix playlist"}},
            "contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"selected":true,"content":{
            "sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"playlistVideoListRenderer":{"playlistId":"$id","contents":[${videos.joinToString(",") { id ->
                """{"playlistVideoRenderer":{"videoId":"$id","title":{"simpleText":"$id"},"playlistSetVideoId":"set-$id","isPlayable":true}}"""
            }}]}}]}}]}}}}]}}}"""
        }
    }
}
