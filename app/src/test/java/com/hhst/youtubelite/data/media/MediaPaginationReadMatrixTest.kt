package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.post.data.FixturePostRepository
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MediaPaginationReadMatrixTest {
    private val channel = "UC_x5XG1OV2P6uZZ5FSM9Ttw"
    private fun video(id: String) = """{"videoRenderer":{"videoId":"$id","title":{"simpleText":"$id"}}}"""
    private fun playlist(id: String) = """{"playlistRenderer":{"playlistId":"$id","title":{"simpleText":"$id"},"videoCountText":{"simpleText":"2 videos"}}}"""
    private fun page(item: String, cursor: String) = """{"contents":{"sectionListRenderer":{"contents":[
        {"itemSectionRenderer":{"contents":[$item]}}],"continuations":[{"nextContinuationData":{"continuation":"$cursor"}}]}}}"""
    private fun append(item: String) = """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[$item]}}]}"""
    private fun client(reply: (String) -> String): MediaClient = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
            .body(reply(body).toResponseBody()).build()
    }.build()) { catalogAccountContext() }

    @Test fun directChannelPlaylistsAndLiveKeepTheirOwnPaginationRoutes() = runBlocking {
        val sent = mutableListOf<String>()
        val media = client { body ->
            sent += body
            when {
                body.contains("pl-next") -> append(playlist("PLsecond"))
                body.contains("live-next") -> append(video("liveSecond1"))
                body.contains("playlists-command") -> page(playlist("PLfirst"), "pl-next")
                body.contains("live-command") -> page(video("liveFirst01"), "live-next")
                else -> """{"metadata":{"channelMetadataRenderer":{"externalId":"$channel","title":"Channel"}},
                    "contents":{"twoColumnBrowseResultsRenderer":{"tabs":[
                    {"tabRenderer":{"tabIdentifier":"home","selected":true,"content":{"richGridRenderer":{"contents":[]}}}},
                    {"tabRenderer":{"tabIdentifier":"playlists","title":"Playlists","endpoint":{"browseEndpoint":{"browseId":"$channel","params":"playlists-command"}}}},
                    {"tabRenderer":{"tabIdentifier":"streams","title":"Live","endpoint":{"browseEndpoint":{"browseId":"$channel","params":"live-command"}}}}
                    ]}}}"""
            }
        }
        val repository = MediaChannelRepository(media, FixturePostRepository(), session = CatalogTestSession { catalogAccountContext() })
        val lists = repository.playlists(channel)
        assertEquals("PLfirst", lists.playlists.single().id)
        val moreLists = repository.playlistsNext(channel, requireNotNull(lists.nextKey))
        assertEquals("PLsecond", moreLists.playlists.single().id)
        assertNull(moreLists.nextKey)
        val live = repository.live(channel)
        assertEquals("liveFirst01", live.all.single().id)
        val moreLive = repository.liveNext(channel, requireNotNull(live.nextKey))
        assertEquals("liveSecond1", moreLive.all.single().id)
        assertNull(moreLive.nextKey)
        assertEquals(1, sent.count { it.contains("pl-next") })
        assertEquals(1, sent.count { it.contains("live-next") })
    }

    @Test fun accountHistoryAndLibraryPlaylistContinuationsStaySeparate() = runBlocking {
        var history = true
        val media = client { body ->
            when {
                body.contains("history-next") -> append(video("historyNext"))
                body.contains("lists-next") -> append(playlist("PLsecond"))
                history -> page(video("historyHead"), "history-next")
                else -> page(playlist("PLfirst"), "lists-next")
            }
        }
        val repository = MediaLibraryRepository(media, session = CatalogTestSession { catalogAccountContext() })
        val first = repository.history()
        assertEquals("historyHead", first.entries.single().videoId)
        val next = repository.historyNext(requireNotNull(first.nextKey))
        assertEquals("historyNext", next.entries.single().videoId)
        assertNull(next.nextKey)
        history = false
        val lists = repository.playlists()
        assertEquals("PLfirst", lists.playlists.single().id)
        val more = repository.playlistsNext(requireNotNull(lists.nextKey))
        assertEquals("PLsecond", more.playlists.single().id)
        assertNull(more.nextKey)
    }

    @Test fun playlistAppendUsesOnlyItsIssuedContinuationAndReturnsTheNextEntries() = runBlocking {
        fun entry(id: String) = """{"playlistVideoRenderer":{"videoId":"$id","title":{"simpleText":"$id"},
            "playlistSetVideoId":"set-$id","isPlayable":true}}"""
        val sent = mutableListOf<String>()
        val media = client { body ->
            sent += body
            if (body.contains("playlist-next")) append(entry("secondSong1")) else """{
                "metadata":{"playlistMetadataRenderer":{"title":"Playlist"}},
                "contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"selected":true,"content":{
                "sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"playlistVideoListRenderer":{
                "playlistId":"PLmatrix","contents":[${entry("firstSong01")}],
                "continuations":[{"nextContinuationData":{"continuation":"playlist-next"}}]}}]}}]}}}}]}}}"""
        }
        val repository = MediaPlaylistRepository(media, session = CatalogTestSession { catalogAccountContext() })
        val first = requireNotNull(repository.playlist("PLmatrix"))
        assertEquals("firstSong01", first.entries.single().videoId)
        val next = requireNotNull(repository.playlistNext("PLmatrix", requireNotNull(first.nextKey)))
        assertEquals("secondSong1", next.entries.single().videoId)
        assertNull(next.nextKey)
        assertEquals(2, sent.size)
        assertTrue(sent.last().contains("playlist-next"))
    }
}
