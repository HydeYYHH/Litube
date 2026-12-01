package com.hhst.youtubelite.cast

import androidx.media3.extractor.ChunkIndex
import com.hhst.youtubelite.extractor.Format
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

import org.w3c.dom.Element
class CastManifestTest {

    @Test
    fun usableSegmentIndex_rejectsEmptyAndNull() {
        assertFalse(CastManifest.usableSegmentIndex(null))
        assertFalse(
            CastManifest.usableSegmentIndex(
                ChunkIndex(IntArray(0), LongArray(0), LongArray(0), LongArray(0)),
            ),
        )
    }

    @Test
    fun build_uniformDurations_keepsEachUrlAddressable() {
        val index = ChunkIndex(
            intArrayOf(100, 100, 100),
            longArrayOf(1000, 1100, 1200),
            longArrayOf(5_000_000, 5_000_000, 5_000_000),
            longArrayOf(0, 5_000_000, 10_000_000),
        )
        val mpd = CastManifest.build(
            video = video(),
            audio = null,
            durationMs = 15_000,
            proxyBase = "http://192.168.1.2:8080/abc",
            videoIndex = index,
        )!!
        val timeline = elements(mpd, "S")
        assertEquals(listOf("5000000", "5000000", "5000000"), timeline.map { it.getAttribute("d") })
        assertEquals(elements(mpd, "SegmentURL").size, timeline.size)
        assertEquals(3, "<SegmentURL ".toRegex().findAll(mpd).count())
        assertTrue(mpd.contains("seg=1000-1099"))
        assertTrue(mpd.contains("seg=1200-1299"))
    }

    @Test
    fun build_stampsGenerationOnStreamAndSegmentUrls() {
        val mpd = CastManifest.build(
            video = video(),
            audio = null,
            durationMs = 10_000,
            proxyBase = "http://host/k",
            generation = 7L,
        )!!
        assertTrue(mpd.contains("http://host/k/stream/v?g=7"))
        assertFalse(mpd.contains("/stream/v\""))
    }

    @Test
    fun build_alternatingDurations_noCompression() {
        val index = ChunkIndex(
            intArrayOf(10, 20),
            longArrayOf(0, 10),
            longArrayOf(1_000_000, 2_000_000),
            longArrayOf(0, 1_000_000),
        )
        val mpd = CastManifest.build(
            video = video(),
            audio = null,
            durationMs = 3_000,
            proxyBase = "http://host/k",
            videoIndex = index,
        )!!
        assertTrue(mpd.contains("<S d=\"1000000\"/>"))
        assertTrue(mpd.contains("<S d=\"2000000\"/>"))
        assertFalse(mpd.contains(" r="))
    }

    @Test
    fun build_nonZeroStart_preservesTheInitialMediaTime() {
        // t must land on the first group: an <S> without t continues the previous entry's timeline, so a misplaced t corrupts the receiver's mapping.
        val index = ChunkIndex(
            intArrayOf(100, 100, 120),
            longArrayOf(1000, 1100, 1200),
            longArrayOf(2_000_000, 2_000_000, 1_000_000),
            longArrayOf(1_000_000, 3_000_000, 5_000_000),
        )
        val mpd = CastManifest.build(
            video = video(),
            audio = null,
            durationMs = 5_000,
            proxyBase = "http://host/k",
            videoIndex = index,
        )!!
        assertTrue(mpd.contains("presentationTimeOffset=\"1000000\""))
        val timeline = elements(mpd, "S")
        assertEquals(listOf("2000000", "2000000", "1000000"), timeline.map { it.getAttribute("d") })
        assertEquals(listOf("1000000", "", ""), timeline.map { it.getAttribute("t") })
        assertTrue(mpd.contains("<S d=\"1000000\"/>"))
        assertFalse(mpd.contains("<S d=\"1000000\" t="))
    }

    @Test
    fun audioOnlyFractionalSegmentsKeepTheirDurationsAndByteRanges() {
        val durations = LongArray(15) { if (it < 14) 2_020_136 else 1_741_315 }
        val times = LongArray(15)
        for (i in 1 until times.size) times[i] = times[i - 1] + durations[i - 1]
        val index = ChunkIndex(IntArray(15) { 100 }, LongArray(15) { 1000L + it * 100 }, durations, times)
        val mpd = CastManifest.build(video = null,
            audio = Format(url = "https://example.com/a", audioOnly = true, mimeType = "audio/mp4",
                codec = "mp4a.40.2", initStart = 0, initEnd = 100, indexStart = 101, indexEnd = 200),
            durationMs = 30_023, proxyBase = "http://host/audio", audioIndex = index)!!
        val timeline = elements(mpd, "S")
        val urls = elements(mpd, "SegmentURL")
        assertEquals(durations.toList(), timeline.map { it.getAttribute("d").toLong() })
        assertEquals(timeline.size, urls.size)
        urls.forEachIndexed { i, element ->
            assertTrue(element.getAttribute("media").endsWith("seg=${1000 + i * 100}-${1099 + i * 100}"))
        }
    }

    private fun elements(xml: String, tag: String): List<Element> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(ByteArrayInputStream(xml.toByteArray()))
        val nodes = document.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun video() = Format(
        url = "https://example.com/v",
        itag = 137,
        height = 1080,
        width = 1920,
        bitrate = 1_000_000,
        mimeType = "video/mp4",
        codec = "avc1",
        initStart = 0,
        initEnd = 100,
        indexStart = 101,
        indexEnd = 200,
        approxDurationMs = 10_000,
    )
}
