package com.hhst.youtubelite.data.media

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import com.hhst.youtubelite.core.ContentSnapshots
import com.hhst.youtubelite.core.artworkSources
import com.hhst.youtubelite.explore.domain.ExplorePageSnapshot
import com.hhst.youtubelite.explore.domain.ExploreSectionSnapshot
import com.hhst.youtubelite.extractor.Format
import com.hhst.youtubelite.extractor.MediaRequestPlan
import com.hhst.youtubelite.home.domain.FeedItem
import com.hhst.youtubelite.library.domain.AccountProfile
import com.hhst.youtubelite.library.domain.HistoryEntry
import com.hhst.youtubelite.library.domain.YouPageSnapshot
import com.hhst.youtubelite.music.domain.MusicEntry
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.music.domain.MusicSectionSnapshot
import com.hhst.youtubelite.music.domain.MusicTabSnapshot
import com.hhst.youtubelite.player.datasource.DashManifestFactory
import com.hhst.youtubelite.player.datasource.InitIndexCoalescingDataSource
import com.hhst.youtubelite.player.datasource.YoutubeHttpDataSource
import com.hhst.youtubelite.player.engine.DataSavingLoadControl
import com.hhst.youtubelite.player.engine.defaultLoadControl
import com.hhst.youtubelite.player.engine.mediaBufferBudgetBytes
import com.hhst.youtubelite.playlist.domain.PlaylistSummary
import com.hhst.youtubelite.subscriptions.domain.SubscribedChannel
import com.hhst.youtubelite.watch.domain.RelatedPage
import com.hhst.youtubelite.watch.domain.VideoRating
import com.hhst.youtubelite.watch.domain.WatchComment
import com.hhst.youtubelite.watch.domain.WatchPage
import com.hhst.youtubelite.watch.domain.WatchRelated
import com.hhst.youtubelite.watch.domain.WatchRepository
import com.hhst.youtubelite.watch.domain.WatchVideo
import com.hhst.youtubelite.watch.domain.WatchVideoMenuAction
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpReply
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpRequest
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeepPerformanceOptimizationsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun resetSession() {
        MediaSession.initialize(MemoryAuthStore())
    }

    @Test
    fun adaptiveInitialChunkLimitScalesWithBandwidthAndRespectsDataSaver() {
        val initial = MediaRequestPlan.DEFAULT_INITIAL_CHUNK_LIMIT
        val cap = MediaRequestPlan.DEFAULT_CHUNK_LIMIT
        assertEquals(initial, YoutubeHttpDataSource.adaptiveInitialChunkLimit(initial, cap, -1L, false))
        assertEquals(initial, YoutubeHttpDataSource.adaptiveInitialChunkLimit(initial, cap, 5_000_000L, false))
        assertEquals(1536L * 1024, YoutubeHttpDataSource.adaptiveInitialChunkLimit(initial, cap, 20_000_000L, false))
        assertEquals(2L * 1024 * 1024, YoutubeHttpDataSource.adaptiveInitialChunkLimit(initial, cap, 40_000_000L, false))
        // Steady chunks widen to 4 MiB / 6 MiB to reduce mid-playback chunk-reopen stutters.
        assertEquals(4L * 1024 * 1024, YoutubeHttpDataSource.adaptiveSteadyChunkLimit(cap, 10_000_000L, false))
        assertEquals(6L * 1024 * 1024, YoutubeHttpDataSource.adaptiveSteadyChunkLimit(cap, 25_000_000L, false))
        assertEquals(2L * 1024 * 1024, YoutubeHttpDataSource.adaptiveSteadyChunkLimit(cap, 40_000_000L, true))
        assertEquals(
            MediaRequestPlan.AUDIO_CHUNK_LIMIT,
            YoutubeHttpDataSource.adaptiveSteadyChunkLimit(MediaRequestPlan.AUDIO_CHUNK_LIMIT, 40_000_000L, false),
        )
        assertEquals(initial, YoutubeHttpDataSource.adaptiveInitialChunkLimit(initial, cap, 80_000_000L, true))
        assertEquals(
            MediaRequestPlan.AUDIO_INITIAL_CHUNK_LIMIT,
            YoutubeHttpDataSource.adaptiveInitialChunkLimit(
                MediaRequestPlan.AUDIO_INITIAL_CHUNK_LIMIT,
                MediaRequestPlan.AUDIO_CHUNK_LIMIT,
                80_000_000L,
                false,
            ),
        )
    }

    @Test
    fun dataSavingLoadControlSplitsSmoothnessFirstAndDataSaverHysteresis() {
        var saving = false
        val delegate = DefaultLoadControl.Builder()
            .setBufferDurationsMs(25_000, 50_000, 1_000, 2_500)
            .setBackBuffer(10_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val control = DataSavingLoadControl(
            enabled = { saving },
            delegate = delegate,
        )
        control.onPrepared(PlayerId.UNSET)
        control.onNewPlayback()
        val timeline = SinglePeriodTimeline(120_000_000L, true, false, false, null, MediaItem.EMPTY)
        val periodId = MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))
        fun params(bufferedUs: Long, rebuffering: Boolean, playWhenReady: Boolean = true) = LoadControl.Parameters(
            PlayerId.UNSET,
            timeline,
            periodId,
            0L,
            bufferedUs,
            1.0f,
            playWhenReady,
            rebuffering,
            C.TIME_UNSET,
            C.TIME_UNSET,
        )

        // Smoothness-first (Data Saver OFF): conservative 1.0s startup, full delegate buffer (no 6s early cliff), 15s paused cushion.
        assertFalse(control.shouldStartPlayback(params(500_000L, rebuffering = false)))
        assertTrue(control.shouldStartPlayback(params(1_100_000L, rebuffering = false)))
        assertTrue(control.shouldContinueLoading(params(10_000_000L, rebuffering = false)))
        assertTrue(control.shouldContinueLoading(params(20_000_000L, rebuffering = false)))
        assertTrue(control.shouldContinueLoading(params(10_000_000L, rebuffering = false, playWhenReady = false)))
        assertFalse(control.shouldContinueLoading(params(16_000_000L, rebuffering = false, playWhenReady = false)))

        // Mid-playback rebuffer steps up cushion (2.5s -> 3.0s -> 3.5s).
        control.onMidPlaybackRebuffer()
        assertFalse(control.shouldStartPlayback(params(2_000_000L, rebuffering = true)))
        assertTrue(control.shouldStartPlayback(params(2_600_000L, rebuffering = true)))
        control.onMidPlaybackRebuffer()
        assertFalse(control.shouldStartPlayback(params(2_800_000L, rebuffering = true)))
        assertTrue(control.shouldStartPlayback(params(3_100_000L, rebuffering = true)))
        control.onMidPlaybackRebuffer()
        assertFalse(control.shouldStartPlayback(params(3_200_000L, rebuffering = true)))
        assertTrue(control.shouldStartPlayback(params(3_600_000L, rebuffering = true)))

        // Data Saver ON: 6s-12s hysteresis window + 500ms paused cap.
        saving = true
        control.onNewPlayback()
        assertTrue(control.shouldContinueLoading(params(8_000_000L, rebuffering = false)))
        assertFalse(control.shouldContinueLoading(params(12_500_000L, rebuffering = false)))
        // Hysteresis keeps loading paused between 6s and 12s until buffer drains below 6s.
        assertFalse(control.shouldContinueLoading(params(8_000_000L, rebuffering = false)))
        assertTrue(control.shouldContinueLoading(params(5_500_000L, rebuffering = false)))
        assertFalse(control.shouldContinueLoading(params(600_000L, rebuffering = false, playWhenReady = false)))
    }

    @Test
    fun optimisticColdStartRestoresImmediatelyAndRollsBackOnAuthFailure() {
        val store = MemoryAuthStore()
        MediaSession.initialize(store)
        val profilesJson = """{"items":[
            {"accountItem":{"accountId":"owner","accountName":{"simpleText":"Owner"},"isSelected":true}},
            {"accountItem":{"accountId":"brand","accountName":{"simpleText":"Brand"},"isSelected":false,"pageIdToken":{"pageId":"brand"}}}
        ]}"""
        val okHttp = object : HttpClient {
            override fun execute(request: HttpRequest): HttpReply {
                val isBrand = request.headers["X-Goog-PageId"] == "brand"
                val body = if (isBrand) profilesJson.replace("\"isSelected\":true", "\"isSelected\":false")
                    .replace("\"accountId\":\"brand\",\"accountName\":{\"simpleText\":\"Brand\"},\"isSelected\":false",
                        "\"accountId\":\"brand\",\"accountName\":{\"simpleText\":\"Brand\"},\"isSelected\":true")
                else profilesJson
                return HttpReply(200, body)
            }
        }
        MediaSession.completeSignIn(WebSession("SAPISID=secret", 0), okHttp)
        assertTrue(MediaSession.selectAccount("brand"))
        assertEquals("brand", store.read(MediaSession.KEY_ACCOUNT_PAGE_ID))

        MediaSession.initialize(store, null, optimisticRestore = true)
        assertTrue(MediaSession.signedIn())
        assertFalse(MediaSession.hasPendingSignIn())
        assertEquals("brand", MediaSession.snapshot().accountId)
        assertEquals("brand", MediaSession.snapshot().onBehalfOfUser)
        val optimisticGen = MediaSession.snapshot().generation

        MediaSession.restore(okHttp)
        assertEquals(optimisticGen, MediaSession.snapshot().generation)
        assertEquals(2, MediaSession.accounts().size)

        MediaSession.initialize(store, null, optimisticRestore = true)
        assertTrue(MediaSession.signedIn())
        val authFailHttp = object : HttpClient {
            override fun execute(request: HttpRequest) = HttpReply(401, "{}")
        }
        runCatching { MediaSession.restore(authFailHttp) }
        assertFalse(MediaSession.signedIn())
        assertTrue(MediaSession.restoration.value is AccountRestoration.Failed)
    }

    @Test
    fun cachedWatchRepositoryPatchesRatingAndSubscriptionInPlace() = runBlocking {
        val loads = AtomicInteger()
        val delegate = object : WatchRepository {
            override suspend fun watch(videoId: String): WatchPage {
                loads.incrementAndGet()
                return WatchPage(
                    WatchVideo(
                        id = videoId,
                        title = "Title",
                        channel = "Chan",
                        handle = "@chan",
                        channelId = "UC1234567890123456789012",
                        artwork = "",
                        likes = "",
                        views = "",
                        age = "",
                        commentCount = "",
                        topComment = WatchComment("", "", ""),
                        description = "",
                        live = false,
                        rating = VideoRating.None,
                        subscribed = false,
                    ),
                    related = emptyList(),
                )
            }
            override suspend fun watchFresh(videoId: String) = watch(videoId)
            override suspend fun next(videoId: String, cursor: String) = RelatedPage(emptyList(), null)
            override suspend fun menu(video: WatchRelated) = video
            override suspend fun feedback(video: WatchRelated, action: WatchVideoMenuAction) = Unit
        }
        val repo = CachedWatchRepository(delegate, identity = { 1L })
        val first = repo.watch("abcdefghijk")
        assertEquals(VideoRating.None, first.video.rating)
        assertFalse(first.video.subscribed)
        assertEquals(1, loads.get())

        repo.patchVideo("abcdefghijk") { it.copy(rating = VideoRating.Like) }
        repo.patchChannelSubscription("UC1234567890123456789012", true)

        val second = repo.watch("abcdefghijk")
        assertEquals(1, loads.get())
        assertEquals(VideoRating.Like, second.video.rating)
        assertTrue(second.video.subscribed)
    }

    @Test
    fun swrContentSnapshotsRoundTripAllTabModelsWithoutPersistingTransientTokens() {
        val store = ContentSnapshots(File(tempFolder.root, "snaps"))
        val account = "acct-1"

        val subChannels = listOf(
            SubscribedChannel("UC1", "Chan 1", "https://yt3.ggpht.com/a", "", true, subscriptionParams = "SECRET_PARAM"),
        )
        store.write("subscriptions-channels", account, "en:US:all", subChannels, SubscribedChannel::class.java)
        val readSub = store.read("subscriptions-channels", account, "en:US:all", SubscribedChannel::class.java)
        assertNotNull(readSub)
        assertEquals("Chan 1", readSub!!.single().name)
        assertNull(readSub.single().subscriptionParams)

        val youSnap = listOf(
            YouPageSnapshot(
                AccountProfile("User", "@user", "https://yt3.ggpht.com/u", "UCu"),
                listOf(HistoryEntry("h1", "v1", "Video 1", "Author", "UCa", "", "3:00", 0.5f, "History", removeToken = "SECRET_REMOVE")),
                listOf(PlaylistSummary("PL1", "Favs", "User", "UCu", 5, "", "", null)),
            ),
        )
        store.write("you-page", account, "en:US:you", youSnap, YouPageSnapshot::class.java)
        val readYou = store.read("you-page", account, "en:US:you", YouPageSnapshot::class.java)!!.single()
        assertEquals("User", readYou.account.name)
        assertEquals("Video 1", readYou.history.single().title)
        assertNull(readYou.history.single().removeToken)
        assertEquals("Favs", readYou.playlists.single().title)

        val exploreSnap = listOf(
            ExplorePageSnapshot(
                "Music",
                listOf(FeedItem.Video("v2", "Track", "Artist", "1M", "", "4:00", "UCa")),
                listOf(ExploreSectionSnapshot("Trending", listOf(FeedItem.Video("v3", "Hit", "Art", "2M", "", "3:10", "UCb")))),
            ),
        )
        store.write("explore-page", account, "en:US:Music", exploreSnap, ExplorePageSnapshot::class.java)
        val readExplore = store.read("explore-page", account, "en:US:Music", ExplorePageSnapshot::class.java)!!.single()
        assertEquals("Track", readExplore.videos.single().title)
        assertEquals("Trending", readExplore.sections.single().title)

        val musicSnap = listOf(
            MusicTabSnapshot("Home", "", listOf(MusicSectionSnapshot("Quick picks", listOf(MusicEntry(MusicKind.SONG, "Song A", videoId = "v4"))))),
        )
        store.write("music-tab", account, "en:US:FEmusic_home", musicSnap, MusicTabSnapshot::class.java)
        val readMusic = store.read("music-tab", account, "en:US:FEmusic_home", MusicTabSnapshot::class.java)!!.single()
        assertEquals("Song A", readMusic.sections.single().entries.single().title)
    }

    @Test
    fun dashManifestSplitsAv1AndAvc1IntoSeparateAdaptationSetsAndBufferBudgetPreventsStarvation() {
        val av1 = Format(
            url = "https://rr1.googlevideo.com/videoplayback?id=a&itag=399",
            itag = 399, width = 1920, height = 1080, fps = 60, bitrate = 4_000_000,
            codec = "av01.0.08M.08", container = "MP4", mimeType = "video/mp4",
            videoOnly = true, initStart = 0, initEnd = 700, indexStart = 701, indexEnd = 1200,
            approxDurationMs = 60_000,
        )
        val avc1080 = av1.copy(itag = 137, codec = "avc1.640028", url = "https://rr1.googlevideo.com/videoplayback?id=a&itag=137")
        val avc720 = av1.copy(itag = 136, height = 720, width = 1280, codec = "avc1.4d401f", url = "https://rr1.googlevideo.com/videoplayback?id=a&itag=136")
        val mpd = DashManifestFactory.buildVideoPool(listOf(av1, avc1080, avc720))
        // av01 and avc1 must not share an AdaptationSet (avoids mid-playback hardware decoder teardown); avc resolutions stay together for ABR.
        assertEquals(2, Regex("<AdaptationSet ").findAll(mpd).count())

        assertEquals(16 * 1024 * 1024, mediaBufferBudgetBytes(64L * 1024 * 1024))
        assertEquals(32 * 1024 * 1024, mediaBufferBudgetBytes(256L * 1024 * 1024))
        assertEquals(48 * 1024 * 1024, mediaBufferBudgetBytes(1024L * 1024 * 1024))
        assertEquals(10_000_000L, defaultLoadControl().getBackBufferDurationUs(PlayerId.UNSET))
    }

    @Test
    fun headCoalescerRetainsSidxInLruAndArtworkSourcesPreferWebpAndDownscaleAvatars() {
        val url = "https://rr1.googlevideo.com/videoplayback?id=retain&itag=137"
        val format = Format(
            url = url, itag = 137, videoOnly = true,
            initStart = 0, initEnd = 99, indexStart = 100, indexEnd = 299,
        )
        val cache = InitIndexCoalescingDataSource.HeadCache()
        val coalescer = InitIndexCoalescingDataSource.HeadCoalescer(mapOf(url to format), cache)
        var fetches = 0
        val payload = ByteArray(300) { it.toByte() }
        val fetch: (Long, Int) -> ByteArray = { _, len -> fetches++; payload.copyOf(len) }

        assertNotNull(coalescer.tryRead(url, 0L, 100L, fetch))
        assertNotNull(coalescer.tryRead(url, 100L, 200L, fetch))
        assertNotNull(coalescer.tryRead(url, 0L, 100L, fetch))
        assertNotNull(coalescer.tryRead(url, 100L, 200L, fetch))
        assertEquals(1, fetches)

        val hugeAvatar = "https://yt3.ggpht.com/abc=s800-c-k-c0x00ffffff-no-rj"
        assertEquals(
            listOf("https://yt3.ggpht.com/abc=s128-c-k-c0x00ffffff-no-rj", hugeAvatar),
            artworkSources(hugeAvatar, 128),
        )
        val rawJpg = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"
        assertEquals(
            listOf("https://i.ytimg.com/vi_webp/dQw4w9WgXcQ/hqdefault.webp", rawJpg),
            artworkSources(rawJpg, 480),
        )
    }
}
