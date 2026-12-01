@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.hhst.youtubelite.player.engine

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import com.hhst.youtubelite.R
import com.hhst.youtubelite.channel.ChannelActivity
import com.hhst.youtubelite.channel.domain.*
import com.hhst.youtubelite.explore.ExploreActivity
import com.hhst.youtubelite.explore.domain.*
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.home.domain.*
import com.hhst.youtubelite.library.HistoryActivity
import com.hhst.youtubelite.library.YouActivity
import com.hhst.youtubelite.library.domain.*
import com.hhst.youtubelite.music.MusicActivity
import com.hhst.youtubelite.music.MusicPlayerActivity
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.navigation.ContentLink
import com.hhst.youtubelite.navigation.intent
import com.hhst.youtubelite.notifications.intent as notificationIntent
import com.liskovsoft.youtubeapi.videoinfo.V2.NoticeDestination
import com.hhst.youtubelite.playlist.PlaylistActivity
import com.hhst.youtubelite.playlist.domain.*
import com.hhst.youtubelite.player.QueueItem
import com.hhst.youtubelite.player.QueueRepository
import com.hhst.youtubelite.search.SearchResultsActivity
import com.hhst.youtubelite.search.domain.*
import com.hhst.youtubelite.shorts.ShortsActivity
import com.hhst.youtubelite.subscriptions.SubscriptionsActivity
import com.hhst.youtubelite.subscriptions.domain.*
import com.hhst.youtubelite.watch.WatchActivity
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.context.GlobalContext
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.music.presentation.MusicViewModel

/** Route actions travel through real native hosts into the production decoder. */
@SdkSuppress(minSdkVersion = 29)
class PlaybackCallerPathsAndroidTest {
    private val rows = JSONArray()
    private val seen = mutableSetOf<String>()

    @Test fun everyNativeCallerReachesItsMatchingDecoder() {
        OfflineWatchFixture(PlaybackCatalogFixture.VIDEO, audioBitrates = listOf(128_000, 64_000)).use { f ->
            f.instrumentation.runOnMainSync {
                f.prefs.setEnabled(PreferenceKeys.MUSIC_AUDIO_ONLY, true)
                f.prefs.setEnabled(PreferenceKeys.MUSIC_AUTOPLAY, false)
            }
            try {
                PlaybackCatalogFixture(f).use {
                    val app = f.app
                    route(f, "video.home", Intent(app, HomeActivity::class.java), HomeActivity::class.java,
                        ready = { it.homeViewModel.uiState.value.content is HomeContent.Feed }) {
                        it.homeViewModel.onAction(HomeAction.Navigate(HomeNavigationRequest.Watch(VIDEO)))
                    }
                    route(f, "shorts.home", Intent(app, HomeActivity::class.java), HomeActivity::class.java,
                        target = ShortsActivity::class.java, id = PlaybackCatalogFixture.SECOND,
                        ready = { it.homeViewModel.uiState.value.content is HomeContent.Feed }) {
                        it.homeViewModel.onAction(HomeAction.Navigate(HomeNavigationRequest.Shorts(PlaybackCatalogFixture.SECOND)))
                    }
                    route(f, "video.search", SearchResultsActivity.intent(app, "matrix"), SearchResultsActivity::class.java,
                        ready = { it.searchViewModel.uiState.value.content is SearchContent.Results }) {
                        it.searchViewModel.onAction(SearchAction.OpenResult(VIDEO))
                    }
                    route(f, "music.search", SearchResultsActivity.intent(app, "Song"), SearchResultsActivity::class.java,
                        target = MusicPlayerActivity::class.java, id = PlaybackCatalogFixture.MUSIC_PRIMARY, audio = true,
                        ready = { (it.searchViewModel.uiState.value.content as? SearchContent.Results)?.page?.music?.isNotEmpty() == true }) {
                        it.searchViewModel.onAction(SearchAction.OpenMusic(song))
                    }
                    route(f, "shorts.search", SearchResultsActivity.intent(app, "matrix"), SearchResultsActivity::class.java,
                        target = ShortsActivity::class.java, id = PlaybackCatalogFixture.SECOND,
                        ready = { (it.searchViewModel.uiState.value.content as? SearchContent.Results)?.page?.shorts?.isNotEmpty() == true }) {
                        it.searchViewModel.onAction(SearchAction.OpenResult(PlaybackCatalogFixture.SECOND))
                    }
                    for (tab in listOf(ChannelTab.Home, ChannelTab.Videos)) {
                        route(f, "video.channel.${tab.name.lowercase()}", ChannelActivity.intent(app, CHANNEL), ChannelActivity::class.java,
                            prepare = { host ->
                                f.instrumentation.runOnMainSync { host.channelViewModel.onAction(ChannelAction.SelectTab(tab)) }
                                f.await { host.channelViewModel.uiState.value.selectedTab == tab && host.channelViewModel.uiState.value.content is ChannelContent.Ready }
                            },
                            ready = { it.channelViewModel.uiState.value.content is ChannelContent.Ready }) {
                            it.channelViewModel.onAction(ChannelAction.OpenVideo(VIDEO))
                        }
                    }
                    route(f, "music.channel", ChannelActivity.intent(app, CHANNEL), ChannelActivity::class.java,
                        target = MusicPlayerActivity::class.java, id = PlaybackCatalogFixture.MUSIC_PRIMARY, audio = true,
                        ready = { it.channelViewModel.uiState.value.content is ChannelContent.Ready }) {
                        it.channelViewModel.onAction(ChannelAction.OpenMusic(song))
                    }
                    route(f, "shorts.channel", ChannelActivity.intent(app, CHANNEL), ChannelActivity::class.java,
                        target = ShortsActivity::class.java,
                        prepare = { host ->
                            f.instrumentation.runOnMainSync { host.channelViewModel.onAction(ChannelAction.SelectTab(ChannelTab.Shorts)) }
                            f.await { host.channelViewModel.uiState.value.shorts is ChannelSection.Ready }
                        }, ready = { it.channelViewModel.uiState.value.content is ChannelContent.Ready }) {
                        it.channelViewModel.onAction(ChannelAction.OpenShort(VIDEO))
                    }
                    route(f, "video.channel.live", ChannelActivity.intent(app, CHANNEL), ChannelActivity::class.java,
                        id = PlaybackCatalogFixture.LIVE_VIDEO,
                        prepare = { host ->
                            f.instrumentation.runOnMainSync { f.liveStream = true; host.channelViewModel.onAction(ChannelAction.SelectTab(ChannelTab.Live)) }
                            f.await { host.channelViewModel.uiState.value.live is ChannelSection.Ready }
                        }, ready = { it.channelViewModel.uiState.value.content is ChannelContent.Ready }) {
                        it.channelViewModel.onAction(ChannelAction.OpenLive(PlaybackCatalogFixture.LIVE_VIDEO))
                    }
                    route(f, "video.channel.search", ChannelActivity.intent(app, CHANNEL), ChannelActivity::class.java,
                        prepare = { host ->
                            f.instrumentation.runOnMainSync {
                                host.channelViewModel.onAction(ChannelAction.SelectTab(ChannelTab.Search))
                                host.channelViewModel.onAction(ChannelAction.QueryChanged("matrix"))
                                host.channelViewModel.onAction(ChannelAction.SubmitSearch)
                            }
                            f.await { (host.channelViewModel.uiState.value.searchResults as? ChannelSection.Ready)?.value?.isNotEmpty() == true }
                        }, ready = { it.channelViewModel.uiState.value.content is ChannelContent.Ready }) {
                        it.channelViewModel.onAction(ChannelAction.OpenVideo(VIDEO))
                    }
                    route(f, "video.explore", ExploreActivity.intent(app), ExploreActivity::class.java,
                        ready = { it.exploreViewModel.uiState.value.content is ExploreContent.Ready }) {
                        it.exploreViewModel.onAction(ExploreAction.OpenVideo(VIDEO))
                    }
                    route(f, "video.subscriptions", SubscriptionsActivity.intent(app, true), SubscriptionsActivity::class.java,
                        ready = { it.subscriptionsViewModel.uiState.value.content is SubscriptionsContent.Feed }) {
                        it.subscriptionsViewModel.onAction(SubscriptionsAction.OpenVideo(VIDEO))
                    }
                    for (music in listOf(false, true)) {
                        route(f, if (music) "music.you.history" else "video.you.history", YouActivity.intent(app, true), YouActivity::class.java,
                            target = if (music) MusicPlayerActivity::class.java else WatchActivity::class.java,
                            id = if (music) PlaybackCatalogFixture.MUSIC_SECONDARY else VIDEO, audio = music,
                            ready = { host -> (host.youViewModel.uiState.value.content as? LibraryContent.Ready)?.page?.history
                                ?.any { (it.music != null) == music } == true }) {
                            it.youViewModel.onAction(LibraryAction.OpenVideo(if (music) PlaybackCatalogFixture.MUSIC_SECONDARY else VIDEO))
                        }
                        route(f, if (music) "music.history" else "video.history", HistoryActivity.intent(app), HistoryActivity::class.java,
                            target = if (music) MusicPlayerActivity::class.java else WatchActivity::class.java,
                            id = if (music) PlaybackCatalogFixture.MUSIC_SECONDARY else VIDEO, audio = music,
                            ready = { host -> (host.historyViewModel.uiState.value.content as? HistoryContent.Ready)?.page?.entries
                                ?.any { (it.music != null) == music } == true }) {
                            it.historyViewModel.onAction(LibraryAction.OpenVideo(if (music) PlaybackCatalogFixture.MUSIC_SECONDARY else VIDEO))
                        }
                    }
                    for (mode in listOf("entry", "play_all", "shuffle")) {
                        route(f, "video.playlist.$mode", PlaylistActivity.intent(app, PlaybackCatalogFixture.PLAYLIST), PlaylistActivity::class.java,
                            id = if (mode == "shuffle") null else PlaybackCatalogFixture.PLAYLIST_VIDEO,
                            ready = { it.playlistViewModel.uiState.value.content is PlaylistContent.Ready }) { host ->
                            val page = (host.playlistViewModel.uiState.value.content as PlaylistContent.Ready).page
                            host.playlistViewModel.onAction(when (mode) {
                                "entry" -> PlaylistAction.OpenVideo(page.entries.first().id)
                                "shuffle" -> PlaylistAction.Shuffle
                                else -> PlaylistAction.PlayAll
                            })
                        }
                    }
                    for (mode in listOf("entry", "play_all", "shuffle")) {
                        route(f, "music.native_playlist.$mode", PlaylistActivity.intent(app, "OLAK5uy_matrix"), PlaylistActivity::class.java,
                            target = MusicPlayerActivity::class.java, audio = true,
                            id = if (mode == "shuffle") null else PlaybackCatalogFixture.MUSIC_PRIMARY,
                            ready = { it.playlistViewModel.uiState.value.content is PlaylistContent.Ready }) { host ->
                            val page = (host.playlistViewModel.uiState.value.content as PlaylistContent.Ready).page
                            host.playlistViewModel.onAction(when (mode) {
                                "entry" -> PlaylistAction.OpenVideo(page.entries.first().id)
                                "shuffle" -> PlaylistAction.Shuffle
                                else -> PlaylistAction.PlayAll
                            })
                        }
                    }
                    for (browse in listOf("FEmusic_home", "MPRE_matrix", "VLPLmusic", "MPSP_matrix", "UCartist")) {
                        route(f, "music.browse.$browse", MusicActivity.intent(app, browse), MusicActivity::class.java,
                            target = MusicPlayerActivity::class.java, id = PlaybackCatalogFixture.MUSIC_PRIMARY, audio = true, ready = { host ->
                                val model = MusicActivity::class.java.getDeclaredField("model").apply { isAccessible = true }.get(host)
                                    as MusicViewModel
                                model.state.value.page?.entries?.isNotEmpty() == true && PlaybackUiActions.hasTextAction("Song")
                            }) { host ->
                            assertTrue("The visible music card must own the play action", PlaybackUiActions.clickText("Song"))
                        }
                    }
                    for (browse in listOf("MPRE_matrix", "VLPLmusic", "MPSP_matrix")) for (shuffle in listOf(false, true)) {
                        route(f, "music.collection.$browse.$shuffle", MusicActivity.intent(app, browse), MusicActivity::class.java,
                            target = MusicPlayerActivity::class.java, id = if (shuffle) null else PlaybackCatalogFixture.MUSIC_PRIMARY,
                            audio = true, expectedQueueSize = 2,
                            ready = { host -> musicReady(host) && PlaybackUiActions.hasDescriptionAction(host.getString(if (shuffle) R.string.music_shuffle else R.string.music_play)) }) {
                            assertTrue(PlaybackUiActions.clickDescription(it.getString(if (shuffle) R.string.music_shuffle else R.string.music_play)))
                        }
                    }
                    for (music in listOf(false, true)) {
                        val title = if (music) "Queue song" else "Queue video"
                        route(f, if (music) "music.you.queue" else "video.you.queue", YouActivity.intent(app, true), YouActivity::class.java,
                            target = if (music) MusicPlayerActivity::class.java else WatchActivity::class.java,
                            id = if (music) PlaybackCatalogFixture.MUSIC_PRIMARY else VIDEO, audio = music,
                            prepare = { host ->
                                f.instrumentation.runOnMainSync {
                                    val queue = GlobalContext.get().get<QueueRepository>()
                                    queue.clear(); queue.setEnabled(true)
                                    queue.add(if (music) song.copy(title = title).queueItem("queue-caller-song")!!
                                        else QueueItem(VIDEO, title = title, entryId = "queue-caller-video"))
                                    host.youViewModel.onAction(LibraryAction.OpenQueue)
                                }
                                f.await { PlaybackUiActions.hasTextAction(title) }
                            }, ready = { it.youViewModel.uiState.value.content is LibraryContent.Ready }) {
                            assertTrue(PlaybackUiActions.clickText(title))
                        }
                    }
                    route(f, "music.search.radio", SearchResultsActivity.intent(app, "Song"), SearchResultsActivity::class.java,
                        target = MusicPlayerActivity::class.java, id = PlaybackCatalogFixture.MUSIC_PRIMARY, audio = true,
                        prepare = { host ->
                            f.instrumentation.runOnMainSync { host.searchViewModel.onAction(SearchAction.MusicMenu(song)) }
                            f.await { PlaybackUiActions.hasTextAction(host.getString(R.string.music_start_radio)) }
                        }, ready = { (it.searchViewModel.uiState.value.content as? SearchContent.Results)?.page?.music?.isNotEmpty() == true }) {
                        assertTrue(PlaybackUiActions.clickText(it.getString(R.string.music_start_radio)))
                    }
                    route(f, "music.home.radio", MusicActivity.intent(app, "FEmusic_home"), MusicActivity::class.java,
                        target = MusicPlayerActivity::class.java, id = PlaybackCatalogFixture.MUSIC_PRIMARY, audio = true,
                        prepare = { host ->
                            f.instrumentation.runOnMainSync { assertTrue(PlaybackUiActions.clickDescription(host.getString(R.string.a11y_more_options))) }
                            f.await { PlaybackUiActions.hasTextAction(host.getString(R.string.music_start_radio)) }
                        }, ready = ::musicReady) {
                        assertTrue(PlaybackUiActions.clickText(it.getString(R.string.music_start_radio)))
                    }
                    for (time in listOf<Long?>(null, 0L, 5L)) {
                        val link = ContentLink.Video(VIDEO, time)
                        route(f, "video.external.${time ?: "resume"}", Intent(app, HomeActivity::class.java), HomeActivity::class.java,
                            ready = { it.hasWindowFocus() }) { host -> host.startActivity(link.intent(host)) }
                    }
                    route(f, "shorts.external", Intent(app, HomeActivity::class.java), HomeActivity::class.java,
                        target = ShortsActivity::class.java, ready = { it.hasWindowFocus() }) { host ->
                        host.startActivity(requireNotNull(ContentLink.parse("https://www.youtube.com/shorts/$VIDEO")).intent(host))
                    }
                    route(f, "music.external.timestamp", Intent(app, HomeActivity::class.java), HomeActivity::class.java,
                        target = MusicPlayerActivity::class.java, audio = true, ready = { it.hasWindowFocus() }) { host ->
                        host.startActivity(requireNotNull(ContentLink.parse("https://music.youtube.com/watch?v=$VIDEO&t=5")).intent(host))
                    }
                    route(f, "video.notification.timestamp", Intent(app, HomeActivity::class.java), HomeActivity::class.java,
                        ready = { it.hasWindowFocus() }) { host ->
                        host.startActivity(requireNotNull(NoticeDestination.Video(VIDEO, 5).notificationIntent(host)))
                    }
                    route(f, "shorts.notification", Intent(app, HomeActivity::class.java), HomeActivity::class.java,
                        target = ShortsActivity::class.java, ready = { it.hasWindowFocus() }) { host ->
                        host.startActivity(requireNotNull(NoticeDestination.Short(VIDEO).notificationIntent(host)))
                    }
                }
            } finally {
                File(f.app.filesDir, "playback-caller-matrix.json").writeText(JSONObject().put("paths", rows)
                    .put("scope", "native route actions and actual decoder; protocol responses and media are controlled")
                    .put("complete", seen == REQUIRED).put("required", JSONArray(REQUIRED.toList())).toString())
            }
            assertEquals(REQUIRED, seen)
        }
    }

    private fun <A : Activity> route(f: OfflineWatchFixture, path: String, intent: Intent, source: Class<A>,
        target: Class<out Activity> = WatchActivity::class.java, id: String? = VIDEO, audio: Boolean = false,
        prepare: (A) -> Unit = {}, expectedQueueSize: Int? = null, ready: (A) -> Boolean, open: (A) -> Unit) {
        assertTrue("Unique caller $path", path !in seen)
        ActivityScenario.launch<A>(intent).use { scenario ->
            lateinit var host: A
            scenario.onActivity { host = it }
            try {
                f.await("$path caller ready") { ready(host) }
            } catch (error: AssertionError) {
                val detail = when (val caller = host) {
                    is YouActivity -> caller.youViewModel.uiState.value.toString()
                    is HistoryActivity -> caller.historyViewModel.uiState.value.toString()
                    else -> caller.javaClass.simpleName
                }
                throw AssertionError("$path native caller: $detail", error)
            }
            prepare(host)
            val monitor = f.instrumentation.addMonitor(target.name, null, false)
            var child: Activity? = null
            val before = f.engine.mediaPrepareCount
            val start = SystemClock.elapsedRealtimeNanos()
            try {
                f.instrumentation.runOnMainSync { open(host) }
                child = requireNotNull(monitor.waitForActivityWithTimeout(15_000)) { "$path target ${target.name} did not open" }
                f.await("$path actual media") {
                    val state = f.engine.snapshot.value
                    (id == null || state.videoId == id) && state.isPlaying && state.prepared && state.error == null &&
                        child!!.hasWindowFocus() && if (audio) state.positionMs > 80 && state.diagnostics.audioBitrate != null
                        else surface(child!!.window.decorView)?.let(f.model::hasRenderedFrame) == true
                }
                val state = f.engine.snapshot.value
                val queueSize = GlobalContext.get().get<QueueRepository>().state.value.items.size
                expectedQueueSize?.let { assertEquals("$path must preserve every collection entry", it, queueSize) }
                val row = JSONObject().put("path", path).put("target", target.simpleName).put("videoId", state.videoId)
                    .put("elapsedMs", (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0)
                    .put("prepares", f.engine.mediaPrepareCount - before).put("audio", audio).put("queueSize", queueSize)
                rows.put(row)
                f.instrumentation.sendStatus(2, Bundle().apply { putString("playbackCaller", row.toString()) })
                seen += path
            } finally {
                f.instrumentation.removeMonitor(monitor)
                f.instrumentation.runOnMainSync { f.model.onMiniClose(); f.engine.stop(); f.liveStream = false; child?.finish() }
            }
        }
    }

    private fun surface(view: View): SurfaceView? {
        if (view is SurfaceView && view.isShown) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) surface(view.getChildAt(i))?.let { return it }
        return null
    }
    private fun musicReady(host: MusicActivity): Boolean {
        val model = MusicActivity::class.java.getDeclaredField("model").apply { isAccessible = true }.get(host)
            as MusicViewModel
        return model.state.value.page?.entries?.isNotEmpty() == true && PlaybackUiActions.hasTextAction("Song")
    }
    companion object {
        private const val VIDEO = PlaybackCatalogFixture.VIDEO
        private const val CHANNEL = PlaybackCatalogFixture.CHANNEL
        private val song get() = MusicEntry(MusicKind.SONG, "Song", PlaybackCatalogFixture.MUSIC_PRIMARY)
        private val REQUIRED = setOf("video.home", "shorts.home", "video.search", "music.search", "video.channel.home",
            "video.channel.videos", "music.channel", "video.explore", "video.playlist.entry", "video.playlist.play_all",
            "video.playlist.shuffle", "music.browse.FEmusic_home", "music.browse.MPRE_matrix", "music.browse.VLPLmusic",
            "music.browse.MPSP_matrix", "video.external.resume", "video.external.0", "video.external.5", "shorts.external",
            "music.external.timestamp", "shorts.search", "video.subscriptions", "video.you.history", "music.you.history",
            "video.history", "music.history", "music.native_playlist.entry", "music.native_playlist.play_all", "music.native_playlist.shuffle",
            "shorts.channel", "video.channel.live", "video.channel.search", "video.notification.timestamp", "shorts.notification",
            "music.browse.UCartist", "music.collection.MPRE_matrix.false", "music.collection.MPRE_matrix.true",
            "music.collection.VLPLmusic.false", "music.collection.VLPLmusic.true", "music.collection.MPSP_matrix.false", "music.collection.MPSP_matrix.true",
            "video.you.queue", "music.you.queue", "music.search.radio", "music.home.radio")
    }
}
