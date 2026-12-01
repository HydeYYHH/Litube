package com.hhst.youtubelite.ui.extension

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.diagnostics.DiagnosticOperation
import com.hhst.youtubelite.diagnostics.DiagnosticOutcome
import com.hhst.youtubelite.downloader.core.DownloadPrefs
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.SettingsBackup
import com.hhst.youtubelite.extension.SettingsBackupData
import com.hhst.youtubelite.ui.components.AppAlertDialog as AlertDialog
import com.hhst.youtubelite.ui.components.AppTextButton as TextButton
import com.hhst.youtubelite.ui.components.ConstrainedPage
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.AppIconButton
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.appStateLayer
import com.hhst.youtubelite.ui.design.rememberAppInteractions
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.showMessage
import com.hhst.youtubelite.ui.theme.AppStyle
import java.io.InputStreamReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
fun SettingsDataScreen(
    onClose: () -> Unit,
    manager: ExtensionManager = koinInject(),
    downloadPrefs: DownloadPrefs = koinInject(),
    onReloadPages: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingImport by remember { mutableStateOf<SettingsBackupData?>(null) }
    var importDone by remember { mutableStateOf(false) }
    val fileOperations = remember { arrayOfNulls<DiagnosticOperation>(2) }

    BackHandler { onClose() }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val operation = fileOperations[0].also { fileOperations[0] = null }
        if (uri == null) {
            operation?.finish(DiagnosticOutcome.CANCELLED, "file_picker_cancelled")
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use {
                        it.write(SettingsBackup.export(manager, downloadPrefs).toByteArray())
                    } != null
                }.getOrDefault(false)
            }
            operation?.finish(if (written) DiagnosticOutcome.SUCCESS else DiagnosticOutcome.FAILURE,
                if (written) "settings_saved" else "file_write_failed")
            context.showMessage(if (written) R.string.settings_export_done else R.string.settings_export_failed)
        }
    }

    /** Reads at most [maxChars]; null when oversized or unreadable. */
    suspend fun readBoundedText(context: Context, uri: Uri,
        maxChars: Int = 512 * 1024): String? = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val out = StringBuilder()
                val reader = InputStreamReader(stream, Charsets.UTF_8)
                val buf = CharArray(8192)
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    out.append(buf, 0, n)
                    if (out.length > maxChars) return@withContext null
                }
                out.toString()
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val operation = fileOperations[1].also { fileOperations[1] = null }
        if (uri == null) {
            operation?.finish(DiagnosticOutcome.CANCELLED, "file_picker_cancelled")
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val json = readBoundedText(context, uri)
            val backup = json?.let { SettingsBackup.parse(it) }
            operation?.finish(if (backup == null) DiagnosticOutcome.FAILURE else DiagnosticOutcome.SUCCESS,
                if (backup == null) "settings_read_failed" else "settings_read",
                fields = mapOf("bytes" to (json?.length ?: -1)))
            if (backup == null) {
                context.showMessage(R.string.settings_import_failed)
            } else {
                pendingImport = backup
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(DesignTokens.Background),
    ) {
        Row(
            Modifier.fillMaxWidth().height(DesignTokens.TopBarHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIconButton(AppIcon.Back, stringResource(R.string.navigate_back), onClick = onClose)
            AppText(
                stringResource(R.string.settings_backup_restore),
                Modifier.padding(end = 16.dp),
                size = 20,
                line = 28,
                weight = FontWeight.Bold,
                maxLines = 1,
            )
        }
        ConstrainedPage(Modifier.weight(1f), maxWidth = 720.dp) {
            Column(Modifier.fillMaxSize()) {
                ActionRow(
                    title = R.string.settings_export,
                    summary = R.string.settings_export_summary,
                    onClick = {
                        fileOperations[0]?.finish(DiagnosticOutcome.SUPERSEDED, "picker_reopened")
                        fileOperations[0] = AppLog.operation(AppLog.Category.STORAGE, "settings_export")
                        exportLauncher.launch("litube-settings.json")
                    },
                )
                ActionRow(
                    title = R.string.settings_import,
                    summary = R.string.settings_import_summary,
                    onClick = {
                        fileOperations[1]?.finish(DiagnosticOutcome.SUPERSEDED, "picker_reopened")
                        fileOperations[1] = AppLog.operation(AppLog.Category.STORAGE, "settings_import_read")
                        importLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
                    },
                )
            }
        }
    }

    pendingImport?.let { backup ->
        val scheme = MaterialTheme.colorScheme
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            containerColor = AppStyle.Panel,
            titleContentColor = scheme.onSurface,
            textContentColor = scheme.onSurfaceVariant,
            title = { AppText(stringResource(R.string.settings_import_confirm_title), size = 18, line = 24, weight = FontWeight.Medium) },
            text = { AppText(stringResource(R.string.settings_import_confirm_message), size = 14, line = 20, color = DesignTokens.Secondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        SettingsBackup.apply(backup, manager, downloadPrefs)
                        pendingImport = null
                        importDone = true
                    },
                ) {
                    AppText(text = stringResource(R.string.confirm), weight = FontWeight.SemiBold, color = DesignTokens.Ink)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingImport = null }) {
                    AppText(text = stringResource(R.string.cancel), color = DesignTokens.Secondary)
                }
            },
        )
    }

    if (importDone) {
        AlertDialog(
            onDismissRequest = { importDone = false },
            title = { AppText(stringResource(R.string.settings_import_done), size = 18, line = 24, weight = FontWeight.Medium) },
            text = { AppText(stringResource(R.string.settings_import_reload_message), size = 14, line = 20, color = DesignTokens.Secondary) },
            confirmButton = {
                TextButton(onClick = { importDone = false; onReloadPages() }) {
                    AppText(stringResource(R.string.settings_reload_now), weight = FontWeight.SemiBold, color = DesignTokens.Ink)
                }
            },
            dismissButton = {
                TextButton(onClick = { importDone = false }) {
                    AppText(stringResource(R.string.settings_reload_later), color = DesignTokens.Secondary)
                }
            },
        )
    }
}

@Composable
private fun ActionRow(
    title: Int,
    summary: Int,
    onClick: () -> Unit,
) {
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .appStateLayer(interactions, 0.dp)
            .hoverable(interactions)
            .clickable(interactionSource = interactions, indication = null, role = Role.Button) {
                haptic()
                onClick()
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            AppText(
                text = stringResource(title),
                size = 16,
                line = 22,
                color = DesignTokens.Ink,
            )
            AppText(
                text = stringResource(summary),
                modifier = Modifier.padding(top = 3.dp),
                size = 14,
                line = 20,
                color = DesignTokens.Secondary,
            )
        }
    }
}
