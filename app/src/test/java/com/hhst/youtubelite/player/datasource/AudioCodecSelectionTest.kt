package com.hhst.youtubelite.player.datasource

import com.hhst.youtubelite.extractor.Format
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioCodecSelectionTest {
    @After fun reset() = CodecCapabilities.resetForTest()

    private fun audio(codec: String = "mp4a.40.2", bitrate: Int = 128_000,
        track: String = "en.0", original: Boolean = true) = Format(
        url = "https://media.example/audio?c=TVHTML5", codec = codec, bitrate = bitrate,
        mimeType = "audio/mp4", audioOnly = true, audioTrackId = track,
        audioTrackOriginal = original, audioLocale = track.substringBefore('.'),
        sampleRate = 48_000, audioChannels = 2,
    )

    private fun aacOnly() = CodecCapabilities.setDecodersForTest(mapOf(
        "audio/mp4a-latm" to listOf(CodecCapabilities.Decoder(false) {
            it.codec == "mp4a.40.2" && it.sampleRate <= 48_000 && it.audioChannels <= 2
        }),
        "audio/eac3" to emptyList(),
        "audio/ac3" to emptyList(),
    ))

    @Test fun audioUsesActualCodecProfileChannelsAndSampleRate() {
        aacOnly()
        assertTrue(CodecCapabilities.isDecodable(audio()))
        assertFalse(CodecCapabilities.isHardwareDecodable(audio()))
        assertFalse(CodecCapabilities.isDecodable(audio("ec-3", 392_074)))
        assertFalse(CodecCapabilities.isDecodable(audio("ac-3", 384_000)))
        assertFalse(CodecCapabilities.isDecodable(audio("mp4a.40.5")))
        assertFalse(CodecCapabilities.isDecodable(audio().copy(audioChannels = 6)))
        assertFalse(CodecCapabilities.isDecodable(audio().copy(sampleRate = 96_000)))
    }

    @Test fun absentAudioMetadataIsNotInvented() {
        val missing = audio().copy(sampleRate = -1, audioChannels = -1)
        var checked: Format? = null
        CodecCapabilities.setDecodersForTest(mapOf("audio/mp4a-latm" to listOf(
            CodecCapabilities.Decoder(false) { checked = it; true },
        )))
        assertTrue(CodecCapabilities.isDecodable(missing))
        assertSame(missing, checked)
        val format = CodecCapabilities.audioDecoderFormat(missing, "audio/mp4a-latm")
        assertEquals(-1, format.sampleRate)
        assertEquals(-1, format.channelCount)
        assertEquals("mp4a.40.2", format.codecs)
        val known = CodecCapabilities.audioDecoderFormat(audio(), "audio/mp4a-latm")
        assertEquals(48_000, known.sampleRate)
        assertEquals(2, known.channelCount)
    }

    @Test fun aContainerWithoutACodecDoesNotPretendToBeAac() {
        aacOnly()
        assertFalse(CodecCapabilities.isDecodable(audio().copy(codec = null)))
        assertFalse(CodecCapabilities.isDecodable(audio().copy(codec = "unknown")))
    }

    @Test fun sampleMimeCanIdentifyAudioWhenCodecIsAbsent() {
        CodecCapabilities.setDecodersForTest(mapOf("audio/opus" to listOf(
            CodecCapabilities.Decoder(false) { true },
        )))
        assertTrue(CodecCapabilities.isDecodable(audio().copy(codec = null, mimeType = "audio/opus")))
    }

    @Test fun autoAndTheQualityMenuUseTheSameDecodablePoolWithoutChangingTheCatalog() {
        aacOnly()
        val aac = audio()
        val unsupported = audio("ec-3", 392_074)
        val catalog = listOf(unsupported, aac)
        val playable = StreamSelection.directAudioFormats(catalog, null)
        assertSame(aac, StreamSelection.selectAudioBitrate(playable, null))
        assertEquals(listOf(128_000), StreamSelection.audioQualities(catalog))
        assertEquals(listOf(unsupported, aac), catalog)
    }

    @Test fun unsupportedOriginalDoesNotSelectAnotherLanguageOrReappearOnFallback() {
        aacOnly()
        val original = audio("ec-3", 392_074)
        val dubbed = audio(track = "es.1", original = false)
        val catalog = listOf(original, dubbed)
        assertTrue(StreamSelection.directAudioFormats(catalog, null).isEmpty())
        assertTrue(StreamSelection.directAudioFormats(catalog, "id:en.0").isEmpty())
        assertTrue(StreamSelection.directAudioFormats(catalog, "id:missing").isEmpty())
        assertSame(dubbed, StreamSelection.selectAudioBitrate(
            StreamSelection.directAudioFormats(catalog, "id:es.1"), null))
        assertTrue(StreamSelection.preferPlayable(listOf(original.copy(
            url = "https://media.example/audio?c=ANDROID_VR&pot=token")), allowAndroidVr = true).isEmpty())
    }

    @Test fun noDecoderReturnsNoPlayableAudio() {
        CodecCapabilities.setDecodersForTest(mapOf("audio/mp4a-latm" to emptyList()))
        val pool = StreamSelection.directAudioFormats(listOf(audio()), null)
        assertTrue(pool.isEmpty())
        assertNull(StreamSelection.selectAudioBitrate(pool, null))
        assertTrue(StreamSelection.audioQualities(listOf(audio())).isEmpty())
    }

    @Test fun supportedManualBitrateStillWinsOverTheHigherAutoChoice() {
        aacOnly()
        val low = audio()
        val high = audio(bitrate = 256_000)
        val catalog = listOf(audio("ec-3", 392_074), high, low)
        val pool = StreamSelection.directAudioFormats(catalog, "id:en.0")
        assertSame(high, StreamSelection.selectAudioBitrate(pool, null))
        assertSame(low, StreamSelection.selectAudioBitrate(pool, 128_000))
        assertEquals(listOf(256_000, 128_000), StreamSelection.audioQualities(catalog, "id:en.0"))
    }
}
