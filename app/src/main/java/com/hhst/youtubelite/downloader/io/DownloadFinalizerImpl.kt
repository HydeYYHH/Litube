@file:AndroidxOptIn(UnstableApi::class)

package com.hhst.youtubelite.downloader.io

import androidx.annotation.OptIn as AndroidxOptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.diagnostics.DiagnosticCoroutineContext
import com.hhst.youtubelite.downloader.core.DownloadFinalizer
import com.hhst.youtubelite.downloader.core.DownloadSettings
import com.hhst.youtubelite.downloader.core.MediaCombo
import com.hhst.youtubelite.downloader.core.MuxResult
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Media3 sample mux (AVC+AAC MP4, AAC M4A); pause stops at a sample boundary and resume redoes the unfinished file. */
class DownloadFinalizerImpl(
    private val muxPermits: Semaphore = Semaphore(DownloadSettings.MAX_CONCURRENT_MUX),
    private val freeSpace: FreeSpace = DefaultFreeSpace,
) : DownloadFinalizer {

    private val gate = Mutex()

    override suspend fun muxAndVerify(
        inputs: List<File>,
        output: File,
        audioOnly: Boolean,
    ): MuxResult {
        coroutineContext.ensureActive()
        if (inputs.isEmpty() || inputs.any { !it.isFile || it.length() <= 0L }) {
            return MuxResult.Failed("missing-input")
        }
        val needed = FileIntegrity.estimateNeeded(inputs, includeMux = true, includePublishCopy = false)
        val dir = output.parentFile ?: inputs.first().parentFile
        if (dir != null && freeSpace.bytes(dir) in 0 until needed) {
            return MuxResult.Failed("ENOSPC")
        }
        return muxPermits.withPermit {
            gate.withLock {
                coroutineContext.ensureActive()
                val active = coroutineContext
                runCatching { muxLocked(inputs, output, audioOnly) { active.ensureActive() } }
                    .getOrElse { error ->
                        if (error !is CancellationException) AppLog.event(AppLog.Category.DOWNLOADER, "merge_io_failed",
                            mapOf("phase" to "merge_verify", "input_count" to inputs.size, "input_bytes" to inputs.sumOf { it.length() }),
                            error, context = active[DiagnosticCoroutineContext]?.diagnostic)
                        output.delete()
                        when {
                            error is CancellationException -> MuxResult.Interrupted
                            FileIntegrity.isNoSpace(error) -> MuxResult.Failed("ENOSPC")
                            error is OutOfMemoryError -> MuxResult.Failed("ENOMEM")
                            else -> MuxResult.Failed(error.message ?: "mux")
                        }
                    }
            }
        }
    }

    private fun muxLocked(inputs: List<File>, output: File, audioOnly: Boolean, check: () -> Unit): MuxResult {
        val scans = inputs.map { file ->
            MediaFileIo.scan(file, check).filter { track -> !audioOnly || MimeTypes.isAudio(track.mime.orEmpty()) }
        }
        val extracted = scans.flatten()
        val gated = gatedReason(extracted, audioOnly)
        if (gated != null) return MuxResult.Gated(gated)
        val verifyIn = MediaFileIo.verify(extracted, audioOnly)
        if (verifyIn != null) return MuxResult.Failed(verifyIn)
        output.parentFile?.mkdirs()
        if (output.exists()) output.delete()
        FileOutputStream(output).use { stream ->
            @Suppress("DEPRECATION")
            Mp4Muxer.Builder(stream).setSampleBatchingEnabled(false).build().use { muxer ->
                val trackIds = scans.map { tracks -> tracks.associate { it.id to muxer.addTrack(it.format) } }
                inputs.forEachIndexed { index, file ->
                    MediaFileIo.read(file, onSample = { id, timeUs, flags, bytes ->
                        check()
                        trackIds[index][id]?.let { track ->
                            muxer.writeSampleData(track, ByteBuffer.wrap(bytes), BufferInfo(timeUs, bytes.size, flags))
                        }
                    }, check = check)
                }
            }
        }
        if (!output.isFile || output.length() <= 0L) return MuxResult.Failed("empty-output")
        val again = MediaFileIo.scan(output, check)
        val verifyOut = MediaFileIo.verify(again, audioOnly)
        if (verifyOut != null) {
            output.delete()
            return MuxResult.Failed(verifyOut)
        }
        return MuxResult.Ok(again.maxOf { it.durationUs })
    }

    private fun gatedReason(tracks: List<MediaFileIo.Track>, audioOnly: Boolean): String? {
        val videoMime = tracks.mapNotNull { it.mime }.firstOrNull { MimeTypes.isVideo(it) }
        val audioMime = tracks.mapNotNull { it.mime }.firstOrNull { MimeTypes.isAudio(it) }
        val enabled = MediaCombo.matrix(provenAvcAac = true, provenAacM4a = true)
        val ok = if (audioOnly) {
            enabled.any {
                it.status == MediaCombo.Status.ENABLED &&
                    it.container == "M4A" &&
                    it.audioMime == audioMime
            }
        } else {
            enabled.any {
                it.status == MediaCombo.Status.ENABLED &&
                    it.container == "MP4" &&
                    it.videoMime == videoMime &&
                    it.audioMime == audioMime
            }
        }
        return if (ok) null else "CODEC_NOT_ENABLED"
    }
}
