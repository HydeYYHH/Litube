package com.hhst.youtubelite.cast

import org.junit.Assert.*
import org.junit.Test

class DlnaHlsPlaylistTest {
    private val url = "https://media.example.test/path/master.m3u8?sig=one"
    private val master = """
        #EXTM3U
        #EXT-X-VERSION:6
        #EXT-X-INDEPENDENT-SEGMENTS
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="Original",DEFAULT=YES,URI="audio/en.m3u8?sig=a%2Fb"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="other",NAME="Unrelated",URI="other.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=500000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2",AUDIO="aac"
        v360.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=1500000,RESOLUTION=1280x720,CODECS="avc1.4d401f,mp4a.40.2",AUDIO="aac"
        ../video/v720.m3u8?itag=95&sig=abc%2Fdef
        #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080,FRAME-RATE=59.94,CODECS="avc1.640028,mp4a.40.2",AUDIO="aac"
        https://cdn.example.test/v1080.m3u8?sig=three
        #EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=3840x2160,CODECS="avc1.640033,mp4a.40.2",AUDIO="aac"
        v2160.m3u8
    """.trimIndent()

    @Test fun parsesQuotedCodecCommasAndSelectsRealHdVariants() {
        val list = DlnaHlsPlaylist.parse(url, master)
        assertEquals(listOf(360, 720, 1080, 2160), list.variants.map { it.height })
        assertEquals(1080, list.select()!!.height)
        assertEquals(1080, list.select(1080, 60.0)!!.height)
        assertEquals(2160, list.select(2160)!!.height)
        assertNull(list.select(480))
        assertEquals("https://media.example.test/video/v720.m3u8?itag=95&sig=abc%2Fdef", list.select(720)!!.url)
    }

    @Test fun selectedMasterRetainsItsAudioAndPublishesOnlyTheRequestedQuality() {
        val list = DlnaHlsPlaylist.parse(url, master)
        val calls = mutableListOf<Pair<String, Boolean>>()
        val output = list.selectedMaster(list.select(720)!!) { uri, playlist ->
            calls += uri to playlist
            "http://127.0.0.1:12345/relay/${calls.size}"
        }
        assertTrue(output.startsWith("#EXTM3U\n"))
        assertTrue("RESOLUTION=1280x720" in output)
        assertFalse("RESOLUTION=640x360" in output)
        assertFalse("RESOLUTION=1920x1080" in output)
        assertTrue("GROUP-ID=\"aac\"" in output)
        assertFalse("GROUP-ID=\"other\"" in output)
        assertEquals(2, calls.size)
        assertTrue(calls.all { it.second })
        assertEquals("https://media.example.test/path/audio/en.m3u8?sig=a%2Fb", calls.first().first)
        assertFalse("https://" in output)
    }

    @Test fun mediaRelaysSegmentsInitializationAndKeysAndPreservesByteRanges() {
        val media = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:21
            #EXT-X-KEY:METHOD=AES-128,URI="../key.bin?auth=x%2Fy",IV=0x01
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="500@0"
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:800@500
            all.mp4
            #EXTINF:6.0,
            https://cdn.example.test/segment2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val calls = mutableListOf<Pair<String, Boolean>>()
        val output = DlnaHlsPlaylist.relayMedia("https://media.example.test/media/one.m3u8", media) { uri, playlist ->
            calls += uri to playlist
            "/r/${calls.size}"
        }
        assertEquals(4, calls.size)
        assertTrue(calls.none { it.second })
        assertEquals("https://media.example.test/key.bin?auth=x%2Fy", calls[0].first)
        assertEquals("https://media.example.test/media/init.mp4", calls[1].first)
        assertEquals("https://media.example.test/media/all.mp4", calls[2].first)
        assertTrue("#EXT-X-BYTERANGE:800@500" in output)
        assertTrue("BYTERANGE=\"500@0\"" in output)
        assertTrue("IV=0x01" in output)
        assertTrue(output.endsWith("#EXT-X-ENDLIST\n"))
        assertFalse("https://" in output)
    }

    @Test fun unsupportedVideoCodecsAndMissingAudioGroupsAreNotInventedAsHd() {
        val bad = master.replace("AUDIO=\"aac\"", "AUDIO=\"missing\"")
        assertTrue(DlnaHlsPlaylist.parse(url, bad).variants.isEmpty())
        assertTrue(DlnaHlsPlaylist.parse(url, master.replace(Regex("avc1\\.[a-zA-Z0-9]+"), "av01.0.08M.08")).variants.isEmpty())
        assertTrue(DlnaHlsPlaylist.parse(url, master.replace(",mp4a.40.2", "")).variants.isEmpty())
    }

    @Test fun queryOnlyReferencesKeepTheOriginalPathAndSignedEscapes() {
        val media = "\uFEFF#EXTM3U\r\n#EXTINF:6.0,\r\n?sig=a%2Fb&part=2\r\n#EXT-X-ENDLIST\r\n"
        val calls = mutableListOf<String>()
        DlnaHlsPlaylist.relayMedia("https://media.example.test/p%2Fath/one.m3u8?old=1", media) { uri, _ -> calls += uri; "/r/one" }
        assertEquals(listOf("https://media.example.test/p%2Fath/one.m3u8?sig=a%2Fb&part=2"), calls)
    }

    @Test fun malformedOrUnusableResourcesFailBeforeAnyRequest() {
        val bad = listOf("not HLS", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=1x720,CODECS=\"avc1.x,mp4a.40.2\"\n",
            master.replace("v360.m3u8", "file:///private/video.mp4"),
            master.replace("BANDWIDTH=500000", "BANDWIDTH=500000,BANDWIDTH=2"))
        for (body in bad) assertTrue(runCatching { DlnaHlsPlaylist.parse(url, body) }.isFailure)
        var calls = 0
        assertTrue(runCatching { DlnaHlsPlaylist.relayMedia(url, "#EXTM3U\n#EXTINF:6,\nhttp://user:password@example.test/x") { _, _ -> calls++; "/r" } }.isFailure)
        assertEquals(0, calls)
        assertTrue(runCatching { DlnaHlsPlaylist.relayMedia(url, "#EXTM3U\n#EXTINF:6,\nx.ts#fragment") { _, _ -> "/r" } }.isFailure)
    }
}
