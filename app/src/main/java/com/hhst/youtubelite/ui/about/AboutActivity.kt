package com.hhst.youtubelite.ui.about

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.WebView
import com.hhst.youtubelite.ui.showMessage
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.PreferenceStore
import com.hhst.youtubelite.core.YoutubeThumbnail
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.data.media.ActionInterpreterHttp
import com.hhst.youtubelite.dearrow.DeArrowService
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.diagnostics.DiagnosticOutcome
import com.hhst.youtubelite.diagnostics.Documents
import com.hhst.youtubelite.extractor.MemCache
import com.hhst.youtubelite.ui.NativeActivity
import com.hhst.youtubelite.ui.theme.AppTheme
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.koin.java.KoinJavaComponent.get

class AboutActivity : NativeActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableThemedEdgeToEdge()
        setContent { AppTheme {
            val scope = rememberCoroutineScope()
            var messages by rememberSaveable(key = "about-action-messages-v1") {
                mutableStateOf<Map<String, String>>(emptyMap())
            }
            var pendingArchive by rememberSaveable { mutableStateOf<String?>(null) }
            var pending by remember {
                mutableStateOf(if (pendingArchive != null) setOf(AboutOperation.SaveLogs) else emptySet())
            }
            val saveLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("application/zip"),
            ) { uri ->
                val archive = pendingArchive?.let(::File)
                pendingArchive = null
                val operation = AppLog.operation(AppLog.Category.STORAGE, "diagnostics_save")
                if (uri == null) {
                    operation.finish(DiagnosticOutcome.CANCELLED, "file_picker_cancelled")
                    pending = pending - AboutOperation.SaveLogs
                    messages = messages + (AboutOperation.SaveLogs.name to getString(R.string.about_save_cancelled))
                } else {
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                checkNotNull(archive) { "Missing diagnostic archive" }
                                Documents.save(archive) { contentResolver.openOutputStream(uri, "w") }
                            }
                            operation.finish(DiagnosticOutcome.SUCCESS, "diagnostics_saved")
                            messages = messages + (AboutOperation.SaveLogs.name to getString(R.string.about_save_done))
                        } catch (cancelled: CancellationException) {
                            operation.finish(DiagnosticOutcome.CANCELLED, "cancelled")
                            throw cancelled
                        } catch (error: Exception) {
                            operation.finish(DiagnosticOutcome.FAILURE, "file_write_failed", error)
                            messages = messages + (AboutOperation.SaveLogs.name to getString(R.string.about_save_failed))
                        } finally {
                            pending = pending - AboutOperation.SaveLogs
                        }
                    }
                }
            }
            val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
            fun action(task: AboutOperation, name: String, work: suspend () -> String) {
                if (!task.canStart(pending)) return
                pending = pending + task
                messages = messages - task.name
                scope.launch {
                    val operation = AppLog.operation(AppLog.Category.APP, name)
                    try {
                        val message = work()
                        operation.finish(DiagnosticOutcome.SUCCESS)
                        messages = messages + (task.name to message)
                    } catch (cancelled: CancellationException) {
                        operation.finish(DiagnosticOutcome.CANCELLED, "cancelled")
                        throw cancelled
                    } catch (error: Exception) {
                        operation.finish(DiagnosticOutcome.FAILURE, "operation_failed", error)
                        messages = messages + (task.name to getString(R.string.about_operation_failed))
                    } finally {
                        pending = pending - task
                    }
                }
            }
            AboutScreen(applicationInfo.loadLabel(packageManager).toString(), version, { finish() }, pending, messages,
                onSource = { openUrl(SOURCE) },
                onUpdate = { action(AboutOperation.CheckUpdate, "check_update") {
                    val latest = ReleaseUpdates(get<OkHttpClient>(OkHttpClient::class.java)).latestStableTag()
                    when {
                        StableVersion.isDevelopment(version) -> getString(R.string.about_development_version, latest)
                        StableVersion.isNewer(version, latest) -> getString(R.string.about_update_available, latest)
                        else -> getString(R.string.about_up_to_date, latest)
                    }
                } },
                onRelease = { openUrl("$SOURCE/releases/latest") },
                onClear = { action(AboutOperation.ClearCache, "clear_cache") {
                    // clearCache removes HTTP cache only; cookies and WebStorage keep the account.
                    WebView(this@AboutActivity).let { it.clearCache(true); it.destroy() }
                    withContext(Dispatchers.IO) {
                        val repositories = get<ContentRepositories>(
                            ContentRepositories::class.java)
                        // Cache owners cleared individually; playback SimpleCache, downloads, local
                        // library, account and queue data stay untouched (in use or user data).
                        YoutubeThumbnail.clearMemory()
                        YoutubeThumbnail.clearNetworkCache()
                        get<ActionInterpreterHttp>(ActionInterpreterHttp::class.java).clear()
                        get<DeArrowService>(DeArrowService::class.java).clear()
                        repositories.avatars.clear()
                        repositories.clearWatchMemory()
                        repositories.snapshots?.clear()
                        get<MemCache>(MemCache::class.java).clear()
                        val kv = get<PreferenceStore>(PreferenceStore::class.java)
                        kv.keys().filter { it.startsWith("extractor:metadata:") || it.startsWith("extractor:stream:") || it.startsWith("extractor:segment:") }.forEach(kv::remove)
                        listOf("gallery", "thumbnails").forEach { File(cacheDir, it).deleteRecursively() }
                        AppLog.event(AppLog.Category.STORAGE, "cache_cleared", mapOf(
                            "owners" to "image_memory,image_http,action_interpreter_http,display_decoration,avatar_directory,page_snapshots,mem_cache,watch_cache,gallery_files"))
                    }
                    getString(R.string.about_cache_cleared)
                } },
                onExport = { action(AboutOperation.ShareLogs, "export_share") {
                    val archive = withContext(Dispatchers.IO) {
                        AppLog.export(this@AboutActivity)
                    }
                    val uri = FileProvider.getUriForFile(this@AboutActivity, "$packageName.download.fileprovider", archive)
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"; putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri("diagnostics", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, getString(R.string.about_export_logs)))
                    getString(R.string.about_export_ready)
                } },
                onSave = {
                    val task = AboutOperation.SaveLogs
                    if (task.canStart(pending)) {
                        pending = pending + task
                        messages = messages - task.name
                        scope.launch {
                            val operation = AppLog.operation(AppLog.Category.STORAGE, "diagnostics_export_for_save")
                            try {
                                val archive = withContext(Dispatchers.IO) { AppLog.export(this@AboutActivity) }
                                pendingArchive = archive.absolutePath
                                saveLauncher.launch(archive.name)
                                operation.finish(DiagnosticOutcome.SUCCESS)
                            } catch (cancelled: CancellationException) {
                                operation.finish(DiagnosticOutcome.CANCELLED, "cancelled")
                                throw cancelled
                            } catch (error: Exception) {
                                operation.finish(DiagnosticOutcome.FAILURE, "diagnostics_export_failed", error)
                                pendingArchive = null
                                messages = messages + (task.name to getString(R.string.about_save_failed))
                            } finally {
                                // A launched file picker keeps only the diagnostics actions pending.
                                if (pendingArchive == null) pending = pending - task
                            }
                        }
                    }
                })
        } }
    }
    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { showMessage(getString(R.string.application_not_found)) }
    }
    companion object { private const val SOURCE = "https://github.com/HydeYYHH/Litube" }
}
