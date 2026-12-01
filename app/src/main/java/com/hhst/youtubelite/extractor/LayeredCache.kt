package com.hhst.youtubelite.extractor

import java.util.concurrent.ConcurrentHashMap

/**
 * Mem-then-disk reads; disk hits promote with remaining disk lifetime (fresh TTL would outlive disk
 * and serve expired googlevideo URLs). Per-id lock so promotion cannot resurrect a cleared entry.
 */
class LayeredCache(
    private val mem: MemCache,
    private val disk: DiskCache,
) : Cache {

    private val streamLocks = ConcurrentHashMap<String, Any>()

    private fun streamLock(videoId: String): Any =
        streamLocks.computeIfAbsent(videoId) { Any() }

    override fun getMetadata(videoId: String): Metadata? {
        mem.getMetadata(videoId)?.let { return it }
        val (value, until) = disk.getMetadataWithExpiry(videoId) ?: return null
        mem.putMetadata(videoId, value, until)
        return value
    }

    override fun putMetadata(videoId: String, metadata: Metadata) {
        mem.putMetadata(videoId, metadata)
        disk.putMetadata(videoId, metadata)
    }

    override fun getStream(videoId: String): Stream? {
        synchronized(streamLock(videoId)) {
            mem.getStream(videoId)?.let { return it }
            val (value, until) = disk.getStreamWithExpiry(videoId) ?: return null
            mem.putStream(videoId, value, until)
            return value
        }
    }

    override fun putStream(videoId: String, stream: Stream) {
        synchronized(streamLock(videoId)) {
            mem.putStream(videoId, stream)
            disk.putStream(videoId, stream)
        }
    }

    override fun invalidateStream(videoId: String) {
        synchronized(streamLock(videoId)) {
            mem.invalidateStream(videoId)
            disk.invalidateStream(videoId)
        }
    }

    override fun getChapters(videoId: String): ChapterList? {
        mem.getChapters(videoId)?.let { return it }
        val (value, until) = disk.getChaptersWithExpiry(videoId) ?: return null
        mem.putChapters(videoId, value, until)
        return value
    }

    override fun putChapters(videoId: String, chapters: ChapterList) {
        mem.putChapters(videoId, chapters)
        disk.putChapters(videoId, chapters)
    }
}
