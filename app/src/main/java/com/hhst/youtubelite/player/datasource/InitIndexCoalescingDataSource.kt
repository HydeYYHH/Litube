package com.hhst.youtubelite.player.datasource

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.hhst.youtubelite.extractor.Format
import com.hhst.youtubelite.extractor.YoutubeMediaRequests

/**
 * Coalesces contiguous DASH init+sidx heads (<=64 KiB) into one HTTP range request, cached in a
 * small LRU until ExoPlayer's immediate sidx read — removes one serial RTT on cold starts/switches.
 * Implements [DataSource] directly so [addTransferListener] forwards to [upstream], ensuring
 * [DefaultBandwidthMeter] measures real network bytes for all passthrough DASH segments.
 */
@UnstableApi
internal class InitIndexCoalescingDataSource(
    private val upstream: DataSource,
    private val formatByUrl: Map<String, Format>,
    private val cache: HeadCache,
    private val plans: YoutubeMediaRequests? = null,
) : DataSource {

    internal class HeadCache(private val maxEntries: Int = MAX_ENTRIES) {
        private data class Entry(val bytes: ByteArray, val expiresAtMillis: Long)
        private val entries = LinkedHashMap<String, Entry>(maxEntries, 0.75f, true)

        @Synchronized
        fun get(key: String, nowMs: Long = System.currentTimeMillis()): ByteArray? {
            val entry = entries[key] ?: return null
            if (entry.expiresAtMillis <= nowMs) {
                entries.remove(key)
                return null
            }
            return entry.bytes
        }

        @Synchronized
        fun put(key: String, bytes: ByteArray, expiresAtMillis: Long) {
            if (bytes.size > MAX_COALESCED_HEAD_BYTES) return
            entries[key] = Entry(bytes, expiresAtMillis)
            while (entries.size > maxEntries) entries.remove(entries.keys.first())
        }
    }

    internal class HeadSlice(val bytes: ByteArray, val offset: Int, val length: Int)

    internal class HeadCoalescer(
        private val formatByUrl: Map<String, Format>,
        private val cache: HeadCache,
        private val isCurrent: (Format) -> Boolean = { true },
        private val clock: () -> Long = System::currentTimeMillis,
    ) {
        fun tryRead(
            url: String,
            position: Long,
            length: Long,
            fetchRange: (start: Long, len: Int) -> ByteArray,
        ): HeadSlice? {
            val format = formatByUrl[url] ?: return null
            val eligible = format.hasDashRanges &&
                format.initStart == 0 &&
                format.indexStart == format.initEnd + 1 &&
                format.indexEnd in 1 until MAX_COALESCED_HEAD_BYTES &&
                isCurrent(format)
            if (!eligible) return null

            val key = YoutubePlaybackCacheKey.of(format)
            val initLen = (format.initEnd + 1).toLong()
            val indexStart = format.indexStart.toLong()
            val indexLen = (format.indexEnd - format.indexStart + 1).toLong()
            val totalHead = format.indexEnd + 1
            val expiresAt = format.requestPlan?.expiresAtMillis ?: Long.MAX_VALUE
            val now = clock()

            if (position == 0L && length == initLen) {
                val cached = cache.get(key, now)
                if (cached != null && cached.size >= totalHead) {
                    return HeadSlice(cached, 0, initLen.toInt())
                }
                val fetched = fetchRange(0L, totalHead)
                if (fetched.size >= totalHead && isCurrent(format)) {
                    cache.put(key, fetched, expiresAt)
                }
                return HeadSlice(fetched, 0, minOf(fetched.size, initLen.toInt()))
            }

            if (position == indexStart && length == indexLen) {
                val cached = cache.get(key, now)
                if (cached != null && cached.size >= totalHead) {
                    return HeadSlice(cached, format.indexStart, indexLen.toInt())
                }
            }
            return null
        }
    }

    private val coalescer = HeadCoalescer(
        formatByUrl = formatByUrl,
        cache = cache,
        isCurrent = { format -> format.requestPlan?.let { plans?.isCurrent(it) != false } ?: true },
    )
    private var passthrough = false
    private var memoryBytes: ByteArray? = null
    private var memoryOffset = 0
    private var memoryRemaining = 0
    private var memoryUri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val slice = coalescer.tryRead(dataSpec.uri.toString(), dataSpec.position, dataSpec.length) { start, len ->
            val coalescedSpec = dataSpec.buildUpon()
                .setPosition(start)
                .setLength(len.toLong())
                .build()
            readExactUpTo(coalescedSpec, len)
        }
        if (slice != null) {
            passthrough = false
            memoryBytes = slice.bytes
            memoryOffset = slice.offset
            memoryRemaining = slice.length
            memoryUri = dataSpec.uri
            return slice.length.toLong()
        }
        passthrough = true
        return upstream.open(dataSpec)
    }

    private fun readExactUpTo(spec: DataSpec, maxBytes: Int): ByteArray {
        val out = ByteArray(maxBytes)
        var total = 0
        try {
            upstream.open(spec)
            while (total < maxBytes) {
                val read = upstream.read(out, total, maxBytes - total)
                if (read == C.RESULT_END_OF_INPUT) break
                total += read
            }
        } finally {
            runCatching { upstream.close() }
        }
        return if (total == maxBytes) out else out.copyOf(total)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (passthrough) return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        val bytes = memoryBytes ?: return C.RESULT_END_OF_INPUT
        if (memoryRemaining <= 0) return C.RESULT_END_OF_INPUT
        val count = minOf(length, memoryRemaining)
        System.arraycopy(bytes, memoryOffset, buffer, offset, count)
        memoryOffset += count
        memoryRemaining -= count
        return count
    }

    override fun getUri(): Uri? = if (passthrough) upstream.uri else memoryUri

    override fun getResponseHeaders(): Map<String, List<String>> =
        if (passthrough) upstream.responseHeaders else emptyMap()

    override fun close() {
        if (passthrough) {
            passthrough = false
            upstream.close()
        } else {
            memoryBytes = null
            memoryOffset = 0
            memoryRemaining = 0
            memoryUri = null
        }
    }

    companion object {
        const val MAX_COALESCED_HEAD_BYTES = 65_536
        const val MAX_ENTRIES = 16
    }
}
