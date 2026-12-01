package com.hhst.youtubelite.downloader.ui

import android.content.res.Configuration
import android.os.Build
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hhst.youtubelite.R
import com.hhst.youtubelite.content.KeywordFilteredContentException
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.downloader.core.BatchSelection
import com.hhst.youtubelite.downloader.core.BatchSnapshot
import com.hhst.youtubelite.downloader.core.DownloadConfig
import com.hhst.youtubelite.downloader.core.DownloadRequest
import com.hhst.youtubelite.downloader.core.DownloadTarget
import com.hhst.youtubelite.downloader.core.EnqueueResult
import com.hhst.youtubelite.downloader.resolve.DownloadCodecs
import com.hhst.youtubelite.downloader.resolve.DownloadSelector
import com.hhst.youtubelite.downloader.resolve.DownloadUnavailableReason
import com.hhst.youtubelite.player.datasource.AudioTrackIdentity
import com.hhst.youtubelite.player.datasource.StreamSelection
import com.hhst.youtubelite.player.datasource.SubtitleSelection
import com.hhst.youtubelite.ui.components.AppAlertDialog as AlertDialog
import com.hhst.youtubelite.ui.appPageTransition
import com.hhst.youtubelite.ui.components.AppCheckbox as Checkbox
import com.hhst.youtubelite.ui.components.AppSheetHandle
import com.hhst.youtubelite.ui.components.AppSwitch as Switch
import com.hhst.youtubelite.ui.components.AppTextButton as TextButton
import com.hhst.youtubelite.ui.components.audioTrackLabel
import com.hhst.youtubelite.ui.components.watchSheetHeight
import com.hhst.youtubelite.ui.design.AppIcon
import com.hhst.youtubelite.ui.design.AppIconButton
import com.hhst.youtubelite.ui.design.AppMotion
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.LocalMotionScale
import com.hhst.youtubelite.ui.design.appStateLayer
import com.hhst.youtubelite.ui.design.motionDuration
import com.hhst.youtubelite.ui.design.rememberAppInteractions
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.theme.AppAppearance
import com.hhst.youtubelite.ui.theme.AppStyle
import com.hhst.youtubelite.ui.theme.SettingsTokens
import com.hhst.youtubelite.ui.theme.ThemeMode
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Batch rows lack a per-video catalog, so the subtitle picker offers common codes only.
 * Language-only keys keep human-caption-first fallback; per-track precision stays on single-video.
 */
private val BatchSubtitleLanguages =
    listOf("en", "ja", "ko", "zh", "zh-Hant", "de", "fr", "es", "pt", "ru", "tr", "hi", "ar")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SingleVideoConfirmSheet(
    videoId: String,
    title: String,
    author: String?,
    thumbnailUrl: String?,
    viewModel: DownloadViewModel,
    onDismiss: () -> Unit,
    onSubmitted: (EnqueueResult) -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    embedded: Boolean = false,
    preferAudio: Boolean = false,
) {
    val filterPolicy by KeywordFilters.state.collectAsState()
    val scope = rememberCoroutineScope()
    val last = remember(videoId) { viewModel.prefs.lastConfig() }
    var audioOnly by rememberSaveable(videoId) { mutableStateOf(preferAudio || last.audioOnly) }
    var quality by rememberSaveable(videoId) { mutableStateOf(last.videoQuality ?: viewModel.prefs.defaultQuality()) }
    var videoItag by rememberSaveable(videoId) { mutableStateOf<Int?>(null) }
    var more by rememberSaveable(videoId) { mutableStateOf(false) }
    var audioTrack by rememberSaveable(videoId) { mutableStateOf(last.audioTrack.orEmpty()) }
    var audioBitrate by rememberSaveable(videoId) { mutableStateOf(last.audioBitrate ?: 0) }
    var includeSubtitle by rememberSaveable(videoId) { mutableStateOf(last.includeSubtitle) }
    var subtitleLanguage by rememberSaveable(videoId) { mutableStateOf(last.subtitleLanguage.orEmpty()) }
    var includeCover by rememberSaveable(videoId) { mutableStateOf(last.includeCover) }
    var fileName by rememberSaveable(videoId) { mutableStateOf(last.fileNameTemplate.orEmpty()) }
    var attachmentsOnly by rememberSaveable(videoId) { mutableStateOf(!preferAudio && last.attachmentsOnly) }
    var catalogState by remember(videoId) { mutableStateOf<DownloadViewModel.CatalogState?>(null) }
    var retry by remember(videoId) { mutableStateOf(0) }
    var picker by remember(videoId) { mutableStateOf<String?>(null) }
    var submitting by remember(videoId) { mutableStateOf(false) }
    LaunchedEffect(videoId, retry) {
        catalogState = null
        val loaded = viewModel.loadCatalog(videoId, fresh = retry > 0)
        currentCoroutineContext().ensureActive()
        if (loaded is DownloadViewModel.CatalogState.Ready && videoItag == null) {
            val options = DownloadPresentation.qualityOptions(loaded.catalog, audioTrack.takeIf(String::isNotBlank))
            // Last quality is a cap across videos; a new explicit choice is exact.
            if (quality !in options) quality = options.firstOrNull {
                StreamSelection.parseHeight(it) <=
                    StreamSelection.parseHeight(quality)
            } ?: options.lastOrNull().orEmpty()
            videoItag = DownloadPresentation.qualityItag(loaded.catalog, quality, audioTrack.takeIf(String::isNotBlank))
        }
        catalogState = loaded
    }
    val catalog = (catalogState as? DownloadViewModel.CatalogState.Ready)?.catalog
    if ((catalogState as? DownloadViewModel.CatalogState.Failed)?.reason == DownloadUnavailableReason.KEYWORD_FILTERED ||
        filterPolicy.rules.blocks(title, author, catalog?.title, catalog?.author)) {
        FilteredDownloadSheet(onDismiss, sheetState, embedded)
        return
    }
    val requestedTrack = audioTrack.takeIf(String::isNotBlank)
    val qualities = remember(catalog, requestedTrack) {
        catalog?.let { DownloadPresentation.qualityOptions(it, requestedTrack) }.orEmpty()
    }
    val config = DownloadConfig(
        videoQuality = quality.takeIf { it.isNotBlank() }, videoItagHint = videoItag,
        audioOnly = audioOnly && !attachmentsOnly, audioTrack = requestedTrack,
        audioBitrate = audioBitrate.takeIf { audioOnly && !attachmentsOnly && it > 0 },
        includeSubtitle = includeSubtitle, subtitleLanguage = subtitleLanguage.takeIf { it.isNotBlank() },
        includeCover = includeCover, fileNameTemplate = fileName.takeIf { it.isNotBlank() },
        attachmentsOnly = attachmentsOnly,
    )
    val preview = remember(catalog, config) { catalog?.let { viewModel.preview(it, config) } }
    val ready = preview as? DownloadViewModel.PreviewState.Ready
    val bitrates = remember(catalog, audioTrack) {
        catalog?.let { DownloadPresentation.audioBitrates(it, audioTrack.takeIf(String::isNotBlank)) }.orEmpty()
    }
    LaunchedEffect(bitrates) {
        if (audioBitrate > 0 && bitrates.isNotEmpty() && audioBitrate !in bitrates) {
            audioBitrate = bitrates.firstOrNull { it <= audioBitrate } ?: bitrates.last()
        }
    }
    val autoLabel = stringResource(R.string.player_quality_auto)
    val bitrateOptions = listOf("0" to autoLabel) + bitrates.map {
        it.toString() to stringResource(R.string.download_bitrate, (it + 500L) / 1000)
    }
    val qualityOptions = if (audioOnly) bitrateOptions else qualities.map { it to it }
    val qualityKey = if (audioOnly) audioBitrate.toString() else quality
    val selectedQuality = if (audioOnly) {
        bitrateOptions.firstOrNull { it.first == qualityKey }?.second ?: autoLabel
    } else quality.ifBlank { "—" }
    val reason = (catalogState as? DownloadViewModel.CatalogState.Failed)?.reason
        ?: (preview as? DownloadViewModel.PreviewState.Unavailable)?.reason
    val catalogTitle = catalog?.title?.ifBlank { title } ?: title
    val catalogAuthor = catalog?.author ?: author.orEmpty()
    val audioChoices = remember(catalog) { AudioTrackIdentity.choices(catalog?.formats.orEmpty().filter {
        it.audioOnly && DownloadCodecs.audioEnabled(it) &&
            DownloadSelector.isFileStream(it)
    }) }
    val defaultLabel = stringResource(R.string.player_audio_default)
    val audioOptions = listOf("" to defaultLabel) + audioChoices.map { choice ->
        choice.key to audioTrackLabel(choice)
    }
    val selectedAudioKey = if (audioTrack.isBlank()) "" else catalog?.formats?.firstOrNull {
        it.audioOnly && AudioTrackIdentity.matches(it, audioTrack)
    }?.let(AudioTrackIdentity::key) ?: audioTrack
    val offLabel = stringResource(R.string.download_sub_off)
    val subOptions = listOf("" to offLabel) + catalog?.subtitles.orEmpty().map {
        SubtitleSelection.key(it.languageCode, it.autoGenerated) to
            (Locale.forLanguageTag(it.languageCode).getDisplayName(Locale.getDefault()) +
                " · " + stringResource(if (it.autoGenerated) R.string.download_sub_auto else R.string.download_sub_manual))
    }.distinctBy { it.first }
    val selectedAudio = audioOptions.firstOrNull { it.first == selectedAudioKey }?.second ?: stringResource(R.string.download_selection_missing)
    val selectedSub = if (!includeSubtitle) offLabel else subOptions.firstOrNull {
        it.first == subtitleLanguage || (!subtitleLanguage.contains('|') &&
            SubtitleSelection.languageOf(it.first) == subtitleLanguage)
    }?.second ?: stringResource(R.string.download_selection_missing)
    val selectedSubKey = if (!includeSubtitle) "" else subOptions.firstOrNull {
        it.first == subtitleLanguage || (!subtitleLanguage.contains('|') && it.first.isNotBlank() &&
            SubtitleSelection.languageOf(it.first) == subtitleLanguage)
    }?.first ?: subtitleLanguage
    val existing = remember(videoId) { mutableStateOf<DownloadItemUiState?>(null) }
    LaunchedEffect(videoId) { viewModel.observeVideo(videoId).collect { existing.value = it.tasks.firstOrNull() } }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val motionScale = LocalMotionScale.current
    val layoutDirection = LocalLayoutDirection.current
    val body: @Composable () -> Unit = {
        SheetBackHandler(
            pickerOpen = picker != null,
            embedded = embedded,
            sheetState = sheetState,
            onClosePicker = { picker = null },
            onDismiss = onDismiss,
        )
        AnimatedContent(
            targetState = picker,
            transitionSpec = {
                appPageTransition(
                    forward = targetState != null,
                    motionScale = motionScale,
                    layoutDirection = layoutDirection,
                )
            },
            label = "download-sheet-step",
        ) { activePicker ->
            if (activePicker != null) {
                val options = when (activePicker) { "quality" -> qualityOptions; "audio" -> audioOptions; else -> subOptions }
                val selected = when (activePicker) { "quality" -> qualityKey; "audio" -> selectedAudioKey; else -> selectedSubKey }
                val pickerTitle = stringResource(when (activePicker) {
                    "quality" -> R.string.download_quality
                    "audio" -> R.string.audio_track
                    else -> R.string.subtitles
                })
                SheetOptionPicker(
                    title = pickerTitle,
                    options = options,
                    selected = selected,
                    embedded = embedded,
                    onBack = { picker = null },
                ) { key ->
                    when (activePicker) {
                        "quality" -> {
                            if (audioOnly) {
                                audioBitrate = key.toInt()
                            } else {
                                quality = key
                                videoItag = catalog?.let { DownloadPresentation.qualityItag(it, key, requestedTrack) }
                            }
                        }
                        "audio" -> {
                            audioTrack = key
                            videoItag = catalog?.let { DownloadPresentation.qualityItag(it, quality, key.takeIf(String::isNotBlank)) }
                        }
                        else -> { includeSubtitle = key.isNotBlank(); subtitleLanguage = key }
                    }
                    picker = null
                }
            } else {
                Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                    val scroll = if (embedded) Modifier else Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                    Column(Modifier.fillMaxWidth().then(scroll)) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = DownloadTokens.PageInset, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DownloadThumbnail(thumbnailUrl, Modifier.width(if (landscape) 124.dp else 112.dp), audioOnly = audioOnly)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                AppText(
                                    text = catalogTitle,
                                    maxLines = DownloadTokens.TITLE_MAX_LINES,
                                    weight = FontWeight.SemiBold,
                                    size = 16,
                                    line = 21,
                                    color = DesignTokens.Ink,
                                )
                                Row(
                                    Modifier.padding(top = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (catalogAuthor.isNotBlank()) {
                                        AppText(
                                            text = catalogAuthor,
                                            modifier = Modifier.weight(1f, fill = false),
                                            maxLines = 1,
                                            size = 13,
                                            line = 18,
                                            color = DesignTokens.Secondary,
                                        )
                                        AppText(
                                            text = " · ",
                                            size = 13,
                                            line = 18,
                                            color = DesignTokens.Secondary,
                                        )
                                    }
                                    SizeRow(ready?.size?.kind ?: SizeKind.UNKNOWN, ready?.size?.bytes)
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Box(Modifier.padding(horizontal = DownloadTokens.PageInset)) { DownloadHairline() }
                        Spacer(Modifier.height(12.dp))
                        Box(Modifier.fillMaxWidth().padding(horizontal = DownloadTokens.PageInset)) {
                            MediaToggle(audioOnly) { audioOnly = it; attachmentsOnly = false }
                        }
                        Spacer(Modifier.height(8.dp))
                        if (catalogState == null) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = DownloadTokens.PageInset, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = AppStyle.Action)
                                AppText(stringResource(R.string.download_catalog_loading), size = 13, line = 18, color = DesignTokens.Secondary)
                            }
                        }
                        SelectionRow(
                            name = stringResource(R.string.download_quality),
                            selected = if (catalog == null) "—" else selectedQuality,
                            enabled = catalog != null && !attachmentsOnly && (if (audioOnly) bitrates.isNotEmpty() else qualities.isNotEmpty()),
                            iconRes = R.drawable.ic_quality,
                        ) { picker = "quality" }
                        SelectionRow(
                            name = stringResource(R.string.audio_track),
                            selected = selectedAudio,
                            enabled = catalog != null && !attachmentsOnly,
                            iconRes = R.drawable.ic_track,
                        ) { picker = "audio" }
                        SelectionRow(
                            name = stringResource(R.string.subtitles),
                            selected = selectedSub,
                            enabled = catalog != null,
                            iconRes = R.drawable.ic_subtitles_on,
                        ) { picker = "subtitle" }
                        val subtitleMissing = ready?.plan?.subtitleFailure == DownloadUnavailableReason.SUBTITLE_LANGUAGE_UNAVAILABLE
                        if (reason != null || subtitleMissing) {
                            AppText(
                                unavailableCopy((reason ?: DownloadUnavailableReason.SUBTITLE_LANGUAGE_UNAVAILABLE).name),
                                color = DesignTokens.Red,
                                size = SettingsTokens.DETAIL_SIZE,
                                line = SettingsTokens.BODY_LINE,
                                modifier = Modifier.padding(horizontal = DownloadTokens.PageInset, vertical = 8.dp),
                            )
                        }
                        if (catalogState is DownloadViewModel.CatalogState.Failed || reason == DownloadUnavailableReason.NO_FILE_STREAMS) {
                            TextButton(
                                onClick = { retry++ },
                                modifier = Modifier.padding(horizontal = DownloadTokens.PageInset),
                            ) { AppText(stringResource(R.string.retry), weight = FontWeight.SemiBold, color = AppStyle.Action) }
                        }
                        existing.value?.let { item ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = DownloadTokens.PageInset, vertical = 8.dp)
                                    .clip(RoundedCornerShape(DownloadTokens.PanelCorner))
                                    .background(DesignTokens.Surface)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AppText(stringResource(phaseString(DownloadPresentation.phaseCopy(item))), Modifier.weight(1f), size = SettingsTokens.DETAIL_SIZE, line = 18, color = DesignTokens.Secondary)
                                TextButton(onClick = { viewModel.redownload(DownloadTarget.Task(item.taskId)) }) {
                                    AppText(stringResource(R.string.download_redownload), size = 13, line = 18, weight = FontWeight.SemiBold, color = AppStyle.Action)
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        MoreOptionsHandle(more) { more = !more }
                        AnimatedVisibility(
                            visible = more,
                            enter = expandVertically(tween(motionDuration(AppMotion.EXPAND_MS, motionScale))),
                            exit = shrinkVertically(tween(motionDuration(AppMotion.COLLAPSE_MS, motionScale))),
                        ) {
                            MoreOptions(includeCover, { includeCover = it }, fileName, { fileName = it },
                                attachmentsOnly, { attachmentsOnly = it; if (it) audioOnly = false })
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                    DownloadCapsuleButton(
                        text = stringResource(R.string.download),
                        iconRes = R.drawable.ic_download,
                        onClick = {
                            scope.launch {
                                submitting = true
                                try {
                                    onSubmitted(viewModel.confirmSingle(DownloadRequest(videoId, catalogTitle.ifBlank { videoId },
                                        catalogAuthor.ifBlank { author }, thumbnailUrl, config.copy(
                                            videoItagHint = ready?.plan?.video?.format?.itag ?: ready?.plan?.muxed?.format?.itag,
                                            audioItagHint = ready?.plan?.audio?.format?.itag))))
                                } catch (_: KeywordFilteredContentException) {
                                    catalogState = DownloadViewModel.CatalogState.Failed(DownloadUnavailableReason.KEYWORD_FILTERED)
                                } finally { submitting = false }
                            }
                        },
                        enabled = ready != null && !submitting,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = DownloadTokens.PageInset),
                        contentDescription = stringResource(R.string.download),
                    )
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
    if (embedded) body() else ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.statusBarsPadding(),
        sheetState = sheetState, sheetMaxWidth = Dp.Unspecified,
        containerColor = AppStyle.SheetPanel, contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = null,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        tonalElevation = 0.dp, shape = RoundedCornerShape(topStart = DownloadTokens.SheetCorner, topEnd = DownloadTokens.SheetCorner)) {
        Column(Modifier.fillMaxWidth().watchSheetHeight()) { AppSheetHandle(); body() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetBackHandler(
    pickerOpen: Boolean,
    embedded: Boolean,
    sheetState: SheetState,
    onClosePicker: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val onBack by rememberUpdatedState<() -> Unit> {
        if (pickerOpen) {
            onClosePicker()
        } else {
            scope.launch {
                sheetState.hide()
                if (!sheetState.isVisible) onDismiss()
            }
        }
    }
    if (!embedded && Build.VERSION.SDK_INT >= 33) {
        // The Material sheet owns a dialog window with its own back dispatcher.
        val view = LocalView.current
        DisposableEffect(view) {
            val dispatcher = view.findOnBackInvokedDispatcher()
            val callback = OnBackInvokedCallback { onBack() }
            dispatcher?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
            onDispose { dispatcher?.unregisterOnBackInvokedCallback(callback) }
        }
    } else {
        BackHandler(enabled = pickerOpen || !embedded) { onBack() }
    }
}

@Composable
private fun SelectionRow(
    name: String,
    selected: String,
    enabled: Boolean,
    iconRes: Int = 0,
    onClick: () -> Unit,
) {
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction()
    Row(
        Modifier
            .fillMaxWidth()
            .appStateLayer(interactions, 0.dp)
            .hoverable(interactions, enabled = enabled)
            .clickable(interactionSource = interactions, indication = null, enabled = enabled, role = Role.Button) {
                haptic()
                onClick()
            }
            .heightIn(min = DownloadTokens.MinTouch)
            .padding(horizontal = DownloadTokens.PageInset, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (iconRes != 0) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = DesignTokens.Ink.copy(alpha = if (enabled) 0.9f else 0.45f),
                modifier = Modifier.padding(end = 16.dp).size(22.dp),
            )
        }
        AppText(
            name,
            Modifier.weight(1f),
            size = 15,
            line = 22,
            color = DesignTokens.Ink.copy(alpha = if (enabled) 1f else 0.45f),
        )
        Spacer(Modifier.width(12.dp))
        AppText(
            selected,
            Modifier.widthIn(max = 168.dp),
            maxLines = 1,
            size = 14,
            line = 20,
            color = DesignTokens.Secondary.copy(alpha = if (enabled) 1f else 0.45f),
            align = TextAlign.End,
        )
        Icon(
            painterResource(R.drawable.ic_chevron_right),
            null,
            Modifier.padding(start = 6.dp).size(18.dp),
            tint = DesignTokens.Secondary.copy(alpha = if (enabled) 1f else 0.4f),
        )
    }
}

@Composable
private fun SheetOptionPicker(
    title: String,
    options: List<Pair<String, String>>,
    selected: String,
    embedded: Boolean,
    onBack: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val haptic = rememberHapticAction()
    Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = DownloadTokens.PageInset, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIconButton(AppIcon.Back, stringResource(R.string.navigate_back), onClick = onBack)
            AppText(title, size = 18, line = 24, weight = FontWeight.SemiBold, color = DesignTokens.Ink, maxLines = 1)
        }
        Box(Modifier.padding(horizontal = DownloadTokens.PageInset)) { DownloadHairline() }
        val listModifier = if (embedded) {
            Modifier.fillMaxWidth()
        } else {
            Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
        }
        Column(listModifier.padding(vertical = 8.dp)) {
            options.forEach { (key, label) ->
                val isSelected = selected == key
                val interactions = rememberAppInteractions()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(if (isSelected) AppStyle.TonalContainer.copy(alpha = 0.55f) else Color.Transparent)
                        .appStateLayer(interactions, 0.dp)
                        .hoverable(interactions)
                        .selectable(
                            selected = isSelected,
                            interactionSource = interactions,
                            indication = null,
                            role = Role.RadioButton,
                        ) {
                            if (!isSelected) haptic()
                            onSelect(key)
                        }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppText(
                        label,
                        Modifier.weight(1f),
                        size = 15,
                        line = 20,
                        weight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = DesignTokens.Ink,
                    )
                    if (isSelected) {
                        AppIcon(AppIcon.Check, Modifier.padding(start = 12.dp).size(18.dp), color = AppStyle.Action)
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** Tonal pill toggle reserving solid primary contrast for the bottom Download CTA. */
@Composable
private fun MediaToggle(audioOnly: Boolean, onChange: (Boolean) -> Unit) {
    val haptic = rememberHapticAction()
    val motionScale = LocalMotionScale.current
    val dynamic = AppAppearance.mode == ThemeMode.Dynamic
    val trackColor = if (dynamic) MaterialTheme.colorScheme.surfaceContainer else DesignTokens.Surface
    val activeBg = if (dynamic) AppStyle.TonalContainer else DesignTokens.Ink.copy(alpha = 0.14f)
    val activeFg = if (dynamic) AppStyle.OnTonalContainer else DesignTokens.Ink
    Row(
        Modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(trackColor)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        listOf(false to R.string.download_video, true to R.string.download_audio).forEach { (isAudio, labelRes) ->
            val selected = audioOnly == isAudio
            val interactions = rememberAppInteractions()
            val bg by animateColorAsState(
                targetValue = if (selected) activeBg else Color.Transparent,
                animationSpec = tween(motionDuration(160, motionScale)),
                label = "media-toggle-bg",
            )
            val fg by animateColorAsState(
                targetValue = if (selected) activeFg else DesignTokens.Secondary,
                animationSpec = tween(motionDuration(160, motionScale)),
                label = "media-toggle-fg",
            )
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 36.dp)
                    .clip(CircleShape)
                    .background(bg)
                    .selectable(
                        selected = selected,
                        interactionSource = interactions,
                        indication = null,
                        role = Role.Tab,
                    ) {
                        if (!selected) haptic()
                        onChange(isAudio)
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                AppIcon(if (isAudio) AppIcon.Music else AppIcon.Play, Modifier.size(16.dp), color = fg)
                Spacer(Modifier.width(6.dp))
                AppText(
                    stringResource(labelRes),
                    size = 14,
                    line = 18,
                    weight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun SizeRow(kind: SizeKind, bytes: Long?) {
    val formatted = bytes?.let { DownloadPresentation.formatBytes(it) }
    val text = when (kind) {
        SizeKind.EXACT -> formatted ?: stringResource(R.string.download_size_unknown)
        SizeKind.ESTIMATE -> formatted?.let { stringResource(R.string.download_size_estimate, it) }
            ?: stringResource(R.string.download_size_unknown)
        SizeKind.UNKNOWN -> stringResource(R.string.download_size_unknown)
    }
    AnimatedContent(
        targetState = text,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "download-size-badge",
    ) { label ->
        AppText(
            text = label,
            size = 12,
            line = 16,
            color = DesignTokens.Secondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun MoreOptionsHandle(open: Boolean, onToggle: () -> Unit) {
    val moreLabel = stringResource(R.string.download_more_options)
    val motionScale = LocalMotionScale.current
    val rotation by animateFloatAsState(
        targetValue = if (open) 90f else 0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
        label = "download-more-chevron",
    )
    val interactions = rememberAppInteractions()
    Row(
        Modifier
            .fillMaxWidth()
            .appStateLayer(interactions, 0.dp)
            .hoverable(interactions)
            .heightIn(min = DownloadTokens.MinTouch)
            .clickable(interactionSource = interactions, indication = null, role = Role.Button, onClick = onToggle)
            .semantics { contentDescription = moreLabel }
            .padding(horizontal = DownloadTokens.PageInset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppText(
            text = moreLabel,
            size = 15,
            line = 22,
            color = DesignTokens.Ink,
            modifier = Modifier.weight(1f),
        )
        Icon(
            painter = painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            tint = DesignTokens.Secondary,
            modifier = Modifier
                .size(18.dp)
                .rotate(if (motionScale > 0f) rotation else if (open) 90f else 0f),
        )
    }
}

@Composable
private fun MoreOptions(
    includeCover: Boolean,
    onCover: (Boolean) -> Unit,
    fileName: String,
    onFileName: (String) -> Unit,
    attachmentsOnly: Boolean,
    onAttachments: (Boolean) -> Unit,
) {
    var editingFileName by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        OptionSwitch(stringResource(R.string.download_cover), includeCover, onCover)
        SelectionRow(
            name = stringResource(R.string.download_filename),
            selected = fileName.ifBlank { stringResource(R.string.player_audio_default) },
            enabled = true,
        ) { editingFileName = true }
        OptionSwitch(stringResource(R.string.download_attachments_only), attachmentsOnly, onAttachments)
    }
    if (editingFileName) {
        FileNameDialog(
            initial = fileName,
            onDismiss = { editingFileName = false },
            onConfirm = {
                onFileName(it)
                editingFileName = false
            },
        )
    }
}

@Composable
private fun FileNameDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var draft by rememberSaveable(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppStyle.SheetPanel,
        tonalElevation = 0.dp,
        title = {
            AppText(stringResource(R.string.download_filename), size = 18, line = 24, weight = FontWeight.Medium, color = DesignTokens.Ink)
        },
        text = {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(DesignTokens.Surface)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    textStyle = DesignTokens.text(14, 20, color = DesignTokens.Ink),
                    cursorBrush = SolidColor(AppStyle.Action),
                    decorationBox = { inner ->
                        Box {
                            if (draft.isEmpty()) {
                                AppText(stringResource(R.string.player_audio_default), size = 14, line = 20, color = DesignTokens.Secondary)
                            }
                            inner()
                        }
                    },
                )
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (draft.isNotBlank()) {
                    TextButton(onClick = { draft = "" }) {
                        AppText(stringResource(R.string.reset), color = DesignTokens.Secondary)
                    }
                }
                TextButton(onClick = onDismiss) {
                    AppText(stringResource(R.string.cancel), color = DesignTokens.Ink)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(draft.trim()) }) {
                AppText(stringResource(R.string.confirm), weight = FontWeight.SemiBold, color = AppStyle.Action)
            }
        },
    )
}

@Composable
private fun OptionSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val interactions = rememberAppInteractions()
    val haptic = rememberHapticAction()
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = DownloadTokens.MinTouch)
            .appStateLayer(interactions, 0.dp)
            .hoverable(interactions)
            .toggleable(
                value = checked,
                interactionSource = interactions,
                indication = null,
                role = Role.Switch,
                onValueChange = { haptic(); onChange(it) },
            )
            .padding(horizontal = DownloadTokens.PageInset, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppText(label, Modifier.weight(1f), size = 15, line = 22, color = DesignTokens.Ink)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
internal fun unavailableCopy(reasonKey: String?): String {
    val reason = reasonKey?.let { runCatching { DownloadUnavailableReason.valueOf(it) }.getOrNull() }
    return when (reason) {
        DownloadUnavailableReason.LIVE -> stringResource(R.string.download_reason_live)
        DownloadUnavailableReason.PREMIERE_UNSTARTED -> stringResource(R.string.download_reason_premiere)
        DownloadUnavailableReason.NO_FILE_STREAMS -> stringResource(R.string.download_reason_no_streams)
        DownloadUnavailableReason.QUALITY_UNAVAILABLE -> stringResource(R.string.download_reason_quality)
        DownloadUnavailableReason.AUDIO_TRACK_AMBIGUOUS -> stringResource(R.string.download_reason_audio_ambiguous)
        DownloadUnavailableReason.AUDIO_LANGUAGE_UNAVAILABLE -> stringResource(R.string.download_reason_audio_missing)
        DownloadUnavailableReason.SUBTITLE_LANGUAGE_UNAVAILABLE -> stringResource(R.string.download_reason_subtitle_missing)
        DownloadUnavailableReason.CODEC_NOT_ENABLED -> stringResource(R.string.download_reason_codec)
        DownloadUnavailableReason.NETWORK_ERROR -> stringResource(R.string.download_reason_network)
        DownloadUnavailableReason.SESSION_CHANGED -> stringResource(R.string.download_reason_session)
        DownloadUnavailableReason.EXTRACTION_FAILED -> stringResource(R.string.download_reason_extraction)
        DownloadUnavailableReason.KEYWORD_FILTERED -> stringResource(R.string.keyword_filter_hidden)
        null -> stringResource(R.string.download_reason_extraction)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchConfirmSheet(
    snapshot: BatchSnapshot,
    viewModel: DownloadViewModel,
    onDismiss: () -> Unit,
    onSubmitted: (EnqueueResult) -> Unit,
    onRejected: (String) -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    embedded: Boolean = false,
) {
    val filterPolicy by KeywordFilters.state.collectAsState()
    val visibleIndexes = snapshot.items.indices.filterTo(mutableSetOf()) { index ->
        val request = snapshot.items[index]
        !filterPolicy.rules.blocks(request.title, request.author)
    }
    if (filterPolicy.rules.blocks(snapshot.name) || visibleIndexes.isEmpty() && snapshot.items.isNotEmpty()) {
        FilteredDownloadSheet(onDismiss, sheetState, embedded)
        return
    }
    val scope = rememberCoroutineScope()
    val reject = viewModel.validateSnapshot(snapshot)
    LaunchedEffect(reject) {
        if (reject != null) onRejected(reject.message)
    }
    if (reject != null) return

    var selected by rememberSaveable { mutableStateOf(visibleIndexes.toSet()) }
    val selectedVisible = selected.intersect(visibleIndexes)
    val hiddenLabel = stringResource(R.string.keyword_filter_hidden)
    val last = viewModel.prefs.lastConfig()
    var audioOnly by rememberSaveable { mutableStateOf(last.audioOnly) }
    var quality by rememberSaveable { mutableStateOf(last.videoQuality ?: viewModel.prefs.defaultQuality()) }
    var includeSubtitle by rememberSaveable { mutableStateOf(last.includeSubtitle) }
    var subtitleLanguage by rememberSaveable { mutableStateOf(SubtitleSelection.languageOf(last.subtitleLanguage.orEmpty())) }
    var includeCover by rememberSaveable { mutableStateOf(last.includeCover) }
    var attachmentsOnly by rememberSaveable { mutableStateOf(last.attachmentsOnly) }
    var more by rememberSaveable { mutableStateOf(false) }
    var picker by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }

    val config = DownloadConfig(
        videoQuality = quality,
        audioOnly = audioOnly && !attachmentsOnly,
        includeSubtitle = includeSubtitle,
        subtitleLanguage = subtitleLanguage.takeIf { it.isNotBlank() },
        includeCover = includeCover,
        fileNameTemplate = last.fileNameTemplate,
        attachmentsOnly = attachmentsOnly,
    )
    val downloadLabel = stringResource(R.string.download)
    val offLabel = stringResource(R.string.download_sub_off)
    val qualities = listOf("144p", "360p", "480p", "720p", "1080p", "1440p", "2160p")
    val motionScale = LocalMotionScale.current
    val layoutDirection = LocalLayoutDirection.current
    val sheetBody: @Composable () -> Unit = {
        SheetBackHandler(
            pickerOpen = picker != null,
            embedded = embedded,
            sheetState = sheetState,
            onClosePicker = { picker = null },
            onDismiss = onDismiss,
        )
        AnimatedContent(
            targetState = picker,
            transitionSpec = {
                appPageTransition(
                    forward = targetState != null,
                    motionScale = motionScale,
                    layoutDirection = layoutDirection,
                )
            },
            label = "batch-sheet-step",
        ) { activePicker ->
            if (activePicker != null) {
                val options = if (activePicker == "quality") qualities.map { it to it }
                    else listOf("" to offLabel) + BatchSubtitleLanguages.map { it to it }
                val current = if (activePicker == "quality") quality else if (includeSubtitle) subtitleLanguage else ""
                val pickerTitle = stringResource(if (activePicker == "quality") R.string.download_quality else R.string.subtitles)
                SheetOptionPicker(
                    title = pickerTitle,
                    options = options,
                    selected = current,
                    embedded = embedded,
                    onBack = { picker = null },
                ) { key ->
                    if (activePicker == "quality") {
                        quality = key
                    } else {
                        includeSubtitle = key.isNotBlank()
                        subtitleLanguage = key
                    }
                    picker = null
                }
            } else {
                Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                    val bodyScroll = if (embedded) Modifier else Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                    Column(Modifier.fillMaxWidth().then(bodyScroll)) {
                        if (snapshot.name.isNotBlank()) {
                            AppText(
                                snapshot.name,
                                Modifier.padding(start = DownloadTokens.PageInset, end = DownloadTokens.PageInset, top = 2.dp),
                                maxLines = 2,
                                size = 16,
                                line = 22,
                                weight = FontWeight.SemiBold,
                                color = DesignTokens.Ink,
                            )
                        }
                        Text(
                            stringResource(R.string.download_batch_meta, visibleIndexes.size, snapshot.source.name),
                            fontSize = SettingsTokens.DETAIL_SIZE.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = DownloadTokens.PageInset, end = DownloadTokens.PageInset, top = 2.dp),
                        )
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = DownloadTokens.MinTouch)
                                .padding(horizontal = DownloadTokens.PageInset),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = selectedVisible.size == visibleIndexes.size,
                                onCheckedChange = {
                                    selected = if (it) visibleIndexes.toSet() else emptySet()
                                },
                            )
                            Text(stringResource(R.string.download_select_all))
                            Spacer(Modifier.weight(1f))
                            Text(
                                stringResource(R.string.download_selected_count, selectedVisible.size, visibleIndexes.size),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = SettingsTokens.DETAIL_SIZE.sp,
                            )
                        }
                        Column(
                            Modifier
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            snapshot.items.forEachIndexed { index, request ->
                                if (index !in visibleIndexes) return@forEachIndexed
                                val rowInteractions = rememberAppInteractions()
                                val rowSelected = index in selectedVisible
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = DownloadTokens.MinTouch)
                                        .appStateLayer(rowInteractions, 0.dp)
                                        .hoverable(rowInteractions)
                                        .toggleable(
                                            value = rowSelected,
                                            interactionSource = rowInteractions,
                                            indication = null,
                                            role = Role.Checkbox,
                                            onValueChange = { checked ->
                                                selected = if (checked) selected + index else selected - index
                                            },
                                        )
                                        .padding(horizontal = DownloadTokens.PageInset, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = rowSelected, onCheckedChange = null)
                                    DownloadThumbnail(request.thumbnailUrl, Modifier.width(64.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            request.title.ifBlank { request.videoId },
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            fontWeight = FontWeight.Normal,
                                            fontSize = SettingsTokens.BODY_SIZE.sp,
                                        )
                                        request.author?.let {
                                            Text(
                                                it,
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Box(Modifier.padding(horizontal = DownloadTokens.PageInset)) { DownloadHairline() }
                        Spacer(Modifier.height(12.dp))
                        Box(Modifier.fillMaxWidth().padding(horizontal = DownloadTokens.PageInset)) {
                            MediaToggle(audioOnly) { audioOnly = it; attachmentsOnly = false }
                        }
                        Spacer(Modifier.height(8.dp))
                        SelectionRow(
                            name = stringResource(R.string.download_quality),
                            selected = quality,
                            enabled = !audioOnly && !attachmentsOnly,
                            iconRes = R.drawable.ic_quality,
                        ) { picker = "quality" }
                        SelectionRow(
                            name = stringResource(R.string.subtitles),
                            selected = if (includeSubtitle && subtitleLanguage.isNotBlank()) subtitleLanguage else offLabel,
                            enabled = true,
                            iconRes = R.drawable.ic_subtitles_on,
                        ) { picker = "subtitle" }
                        Spacer(Modifier.height(4.dp))
                        MoreOptionsHandle(more) { more = !more }
                        AnimatedVisibility(
                            visible = more,
                            enter = expandVertically(tween(motionDuration(AppMotion.EXPAND_MS, motionScale))),
                            exit = shrinkVertically(tween(motionDuration(AppMotion.COLLAPSE_MS, motionScale))),
                        ) {
                            Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                                OptionSwitch(stringResource(R.string.download_cover), includeCover) { includeCover = it }
                                OptionSwitch(stringResource(R.string.download_attachments_only), attachmentsOnly) {
                                    attachmentsOnly = it
                                    if (it) audioOnly = false
                                }
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                    DownloadCapsuleButton(
                        text = downloadLabel,
                        iconRes = R.drawable.ic_download,
                        onClick = {
                            if (submitting) return@DownloadCapsuleButton
                            submitting = true
                            scope.launch {
                                val frozen = snapshot.copy(config = config, items = snapshot.items.map { it.copy(config = config) })
                                try {
                                    val result = viewModel.confirmBatch(frozen, BatchSelection(selectedVisible))
                                    onSubmitted(result)
                                } catch (_: KeywordFilteredContentException) {
                                    onRejected(hiddenLabel)
                                } finally {
                                    submitting = false
                                }
                            }
                        },
                        enabled = selectedVisible.isNotEmpty() && !submitting &&
                            (!attachmentsOnly || includeCover || includeSubtitle && subtitleLanguage.isNotBlank()),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = DownloadTokens.PageInset),
                        contentDescription = downloadLabel,
                    )
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
    if (embedded) {
        sheetBody()
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            modifier = Modifier.statusBarsPadding(),
            sheetState = sheetState,
            sheetMaxWidth = Dp.Unspecified,
            containerColor = AppStyle.SheetPanel,
            dragHandle = null,
            properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
            tonalElevation = 0.dp,
            shape = RoundedCornerShape(topStart = DownloadTokens.SheetCorner, topEnd = DownloadTokens.SheetCorner),
        ) {
            Column(Modifier.fillMaxWidth().watchSheetHeight()) { AppSheetHandle(); sheetBody() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilteredDownloadSheet(onDismiss: () -> Unit, sheetState: SheetState, embedded: Boolean) {
    val body: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(24.dp)) {
            Text(stringResource(R.string.keyword_filter_hidden))
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        }
    }
    if (embedded) body() else ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState,
        containerColor = AppStyle.SheetPanel, contentColor = MaterialTheme.colorScheme.onSurface) { body() }
}
