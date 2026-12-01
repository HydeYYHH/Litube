package com.hhst.youtubelite.player.datasource

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.hhst.youtubelite.extractor.Format
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

@UnstableApi
class InitIndexCoalescingDataSourceTest {
    private fun sliceBytes(slice: InitIndexCoalescingDataSource.HeadSlice): ByteArray =
        slice.bytes.copyOfRange(slice.offset, slice.offset + slice.length)

    @Test
    fun contiguousInitAndSidxCoalesceIntoOneUpstreamRequest() {
        val payload = ByteArray(2000) { (it * 31 and 0xFF).toByte() }
        val url = "https://rr1.googlevideo.com/videoplayback?id=test123&itag=248&clen=2000"
        val format = Format(
            url = url,
            itag = 248,
            initStart = 0,
            initEnd = 740,
            indexStart = 741,
            indexEnd = 1499,
            resourceIdentity = "id:248:2000",
        )
        val requests = mutableListOf<Pair<Long, Int>>()
        val coalescer = InitIndexCoalescingDataSource.HeadCoalescer(
            mapOf(url to format),
            InitIndexCoalescingDataSource.HeadCache(),
        )

        val initSlice = coalescer.tryRead(url, 0L, 741L) { start, len ->
            requests += start to len
            payload.copyOfRange(start.toInt(), start.toInt() + len)
        }
        val sidxSlice = coalescer.tryRead(url, 741L, 759L) { start, len ->
            requests += start to len
            payload.copyOfRange(start.toInt(), start.toInt() + len)
        }

        assertNotNull(initSlice)
        assertNotNull(sidxSlice)
        assertEquals(listOf(0L to 1500), requests)
        assertArrayEquals(payload.copyOfRange(0, 741), sliceBytes(initSlice!!))
        assertArrayEquals(payload.copyOfRange(741, 1500), sliceBytes(sidxSlice!!))
    }

    @Test
    fun nonContiguousOrMediaBodyReadsPassThroughDirectly() {
        val url = "https://rr1.googlevideo.com/videoplayback?id=test456&itag=140&clen=4096"
        val format = Format(
            url = url,
            itag = 140,
            initStart = 0,
            initEnd = 500,
            indexStart = 600,
            indexEnd = 1200,
            resourceIdentity = "id:140:4096",
        )
        val requests = mutableListOf<Pair<Long, Int>>()
        val coalescer = InitIndexCoalescingDataSource.HeadCoalescer(
            mapOf(url to format),
            InitIndexCoalescingDataSource.HeadCache(),
        )

        assertNull(coalescer.tryRead(url, 0L, 501L) { s, l -> requests += s to l; ByteArray(l) })
        assertNull(coalescer.tryRead(url, 1500L, 500L) { s, l -> requests += s to l; ByteArray(l) })
        assertEquals(emptyList<Pair<Long, Int>>(), requests)
    }

    @Test
    fun invalidatedSessionNeverServesCoalescedBytes() {
        val url = "https://rr1.googlevideo.com/videoplayback?id=test789&itag=248&clen=2000"
        val format = Format(
            url = url,
            itag = 248,
            initStart = 0,
            initEnd = 740,
            indexStart = 741,
            indexEnd = 1499,
            resourceIdentity = "id:248:2000",
        )
        var current = true
        val coalescer = InitIndexCoalescingDataSource.HeadCoalescer(
            mapOf(url to format),
            InitIndexCoalescingDataSource.HeadCache(),
            isCurrent = { current },
        )
        assertNotNull(coalescer.tryRead(url, 0L, 741L) { _, len -> ByteArray(len) })
        current = false
        assertNull(coalescer.tryRead(url, 741L, 759L) { _, len -> ByteArray(len) })
    }

    @Test
    fun transferListenerIsForwardedDirectlyToUpstreamDataSource() {
        var attached: TransferListener? = null
        val upstream = object : DataSource {
            override fun addTransferListener(transferListener: TransferListener) {
                attached = transferListener
            }
            override fun open(dataSpec: DataSpec): Long = 0L
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
            override fun getUri(): android.net.Uri? = null
            override fun close() {}
        }
        val source = InitIndexCoalescingDataSource(upstream, emptyMap(), InitIndexCoalescingDataSource.HeadCache())
        val listener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {}
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        }
        source.addTransferListener(listener)
        assertEquals(listener, attached)
        assertFalse(BaseDataSource::class.java.isInstance(source))
    }
}
