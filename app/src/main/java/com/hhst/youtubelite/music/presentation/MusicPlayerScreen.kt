package com.hhst.youtubelite.music.presentation

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.SurfaceView
import com.hhst.youtubelite.ui.showMessage
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.HapticsController
import com.hhst.youtubelite.core.YoutubeThumbnail
import com.hhst.youtubelite.core.artworkDecodeDimension
import com.hhst.youtubelite.core.artworkSources
import com.hhst.youtubelite.downloader.ui.DownloadEntries
import com.hhst.youtubelite.downloader.ui.DownloadUi
import com.hhst.youtubelite.extractor.VideoId
import com.hhst.youtubelite.home.presentation.LoadingSpinner
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.navigation.WatchTransition
import com.hhst.youtubelite.player.QueueItem
import com.hhst.youtubelite.player.PlayerViewModel
import com.hhst.youtubelite.player.engine.LoopMode
import com.hhst.youtubelite.player.engine.PlaybackNotice
import com.hhst.youtubelite.player.surface.InfoDialog
import com.hhst.youtubelite.player.surface.LocalMiniPlayerHandle
import com.hhst.youtubelite.player.surface.MiniPlayerChrome
import com.hhst.youtubelite.player.surface.MiniPlayerLayout
import com.hhst.youtubelite.player.surface.MiniPlayerStore
import com.hhst.youtubelite.player.surface.OptionDialog
import com.hhst.youtubelite.player.surface.OptionRow
import com.hhst.youtubelite.player.surface.PlayerModalSheet
import com.hhst.youtubelite.player.surface.PlayerUi
import com.hhst.youtubelite.player.surface.QueueSheet
import com.hhst.youtubelite.player.surface.SleepTimerDialog
import com.hhst.youtubelite.player.surface.formatSleepTimerBadge
import com.hhst.youtubelite.ui.components.audioTrackLabel
import com.hhst.youtubelite.ui.design.*
import com.hhst.youtubelite.ui.theme.AppAppearance
import com.hhst.youtubelite.ui.theme.ThemeMode
import com.hhst.youtubelite.watch.domain.VideoRating
import com.hhst.youtubelite.watch.presentation.WatchPlayer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart

data class MusicPlayerExtras(
    val rating: VideoRating = VideoRating.None,
    val likeLabel: String? = null,
    val dislikeLabel: String? = null,
    val commentCount: String = "",
    val channelId: String = "",
    val channelName: String? = null,
    val channelAvatar: String? = null,
    val artistAvatars: Map<String, String> = emptyMap(),
    val votePending: Boolean = false,
    val pendingRating: VideoRating? = null,
)

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun MusicPlayerScreen(
    player: PlayerViewModel,
    onBack: () -> Unit,
    onMenu: (MusicEntry) -> Unit,
    onOpen: (MusicEntry) -> Unit,
    onAlternative: (MusicEntry) -> Unit,
    onCast: () -> Unit,
    extras: MusicPlayerExtras = MusicPlayerExtras(),
    onLike: () -> Unit = {},
    onDislike: () -> Unit = {},
    onOpenComments: () -> Unit = {},
    onSave: (MusicEntry?) -> Unit = {},
    onShare: () -> Unit = {},
    onDownload: () -> Unit = {},
    onRadio: (MusicEntry) -> Unit = {},
    onQueueNext: (MusicEntry) -> Unit = {},
    onAddToQueue: (MusicEntry) -> Unit = {},
    onBrowseArtistOrAlbum: (MusicRequest) -> Unit = {},
    onCommand: (MusicCommand) -> Unit = {},
    onTranslateLyrics: (suspend (List<String>) -> List<String>?)? = null,
    onMediaBoundsChanged: (Rect) -> Unit = {},
    onRestoreFramePositioned: (Int) -> Unit = {},
    initialMediaBounds: Rect? = null,
    initialMediaFrame: Bitmap? = null,
    backdrop: Bitmap? = null,
    predictiveProgress: Float? = null,
    relatedEntryMenu: (@Composable (entry: MusicEntry, dismissMenu: () -> Unit, closePanel: () -> Unit) -> Unit)? = null,
    onMinimizeComplete: (Rect?) -> Unit = { onBack() },
    onPrepareCollapse: () -> Unit = {},
    onCancelCollapse: () -> Unit = {},
    onVideoSurfaceChanged: (SurfaceView?) -> Unit = {},
    restoreKey: Int = 0,
    minimizeRequestVersion: Int = 0,
    entryAnimationReady: Boolean = true,
    miniStore: MiniPlayerStore? = null,
    minimizeEnabled: Boolean = true,
) {
    val state by player.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val music = player.musicPlayback?.state?.collectAsStateWithLifecycle()?.value ?: MusicPlaybackState()
    val item = music.item?.takeIf {
        it.videoId == state.videoId && (state.queueEntryId == null || it.entryId == state.queueEntryId)
    }
    val itemEntry = remember(item) { item?.entry() }
    val artworkUrl = remember(item?.thumbnailUrl, state.artwork, state.videoId) {
        item?.thumbnailUrl?.takeIf { it.isNotBlank() }
            ?: state.artwork?.takeIf { it.isNotBlank() }
            ?: state.videoId?.let(VideoId::thumbnailUrl).orEmpty()
    }
    val motionScale = LocalMotionScale.current
    val haptic = rememberHapticAction(HapticsController.Event.SELECTION)
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val rootView = LocalView.current.rootView
    val fallbackScreenWidthDp = LocalConfiguration.current.screenWidthDp
    val ambientState = LocalMusicAmbient.current
    val ambient = AppAppearance.mode == ThemeMode.Dynamic || ambientState.active
    val background = DesignTokens.Background
    val ink = musicInk()
    val secondary = musicSecondary()
    val topBg = if (ambient) ambientState.topBg else background
    val midBg = if (ambient) ambientState.midBg else background
    val bottomBg = if (ambient) ambientState.bottomBg else background
    val softBlurredArt = ambientState.blurredArt
    var contentOrigin by remember { mutableStateOf(Offset.Zero) }
    var contentSize by remember { mutableStateOf(IntSize.Zero) }
    var mediaBounds by remember { mutableStateOf(Rect.Zero) }
    var coverAspectRatio by remember(state.videoId, artworkUrl) { mutableFloatStateOf(1f) }
    var coverFrame by remember { mutableStateOf<Bitmap?>(null) }
    var trackDragY by remember { mutableFloatStateOf(0f) }
    var trackChanging by remember { mutableStateOf(false) }
    var trackMotion by remember { mutableStateOf<Job?>(null) }
    var trackStageHeight by remember { mutableIntStateOf(0) }
    var trackSeekBounds by remember { mutableStateOf(Rect.Zero) }
    var nextTrackPreview by remember { mutableStateOf<QueueItem?>(null) }
    var previousTrackPreview by remember { mutableStateOf<QueueItem?>(null) }
    val ready by rememberUpdatedState(entryAnimationReady)
    val entry = remember(restoreKey, initialMediaBounds) { Animatable(if (initialMediaBounds == null) 1f else 0f) }
    val restoreVideoId = remember(restoreKey) { state.videoId }
    val restoreBounds = initialMediaBounds?.takeIf { motionScale > 0f && entry.value < 1f }
    val restoring = restoreBounds != null
    LaunchedEffect(restoreKey, initialMediaBounds, mediaBounds.isEmpty, motionScale) {
        if (initialMediaBounds == null || motionScale <= 0f) {
            entry.snapTo(1f)
        } else if (!mediaBounds.isEmpty) {
            kotlinx.coroutines.withTimeoutOrNull(450L) { snapshotFlow { ready }.first { it } }
            entry.animateTo(1f, tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial))
        }
    }
    val captureMediaBounds = Modifier.onGloballyPositioned {
        if (trackDragY != 0f || trackChanging) return@onGloballyPositioned
        it.boundsInWindow().takeUnless(Rect::isEmpty)?.let { bounds ->
            mediaBounds = bounds
            onMediaBoundsChanged(bounds)
        }
    }

    var sheetTab by rememberSaveable { mutableIntStateOf(0) }
    var panelOpen by rememberSaveable { mutableStateOf(false) }
    var lyricsOpen by rememberSaveable(state.videoId) { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }
    var qualityDialogOpen by remember { mutableStateOf(false) }
    var speedDialogOpen by remember { mutableStateOf(false) }
    var audioTrackDialogOpen by remember { mutableStateOf(false) }
    var infoDialogOpen by remember { mutableStateOf(false) }
    var sleepTimerDialogOpen by remember { mutableStateOf(false) }

    var dragCollapse by remember(restoreKey) { mutableFloatStateOf(0f) }
    var dragDx by remember(restoreKey) { mutableFloatStateOf(0f) }
    var collapseOffset by remember(restoreKey) { mutableStateOf(Offset.Zero) }
    var dragCenter by remember(restoreKey) { mutableStateOf(Offset.Zero) }
    var draggingCollapse by remember(restoreKey) { mutableStateOf(false) }
    var closingPlayer by remember(restoreKey) { mutableStateOf(false) }
    var collapseJob by remember(restoreKey) { mutableStateOf<Job?>(null) }
    val animatedCollapse = maxOf(dragCollapse, predictiveProgress?.coerceIn(0f, 1f) ?: 0f)
    val collapsing = animatedCollapse > 0.001f || draggingCollapse || closingPlayer && motionScale > 0f

    val isVideoMode = state.musicVideoView
    val fullscreenMotion = remember { Animatable(if (state.fullscreen && isVideoMode) 1f else 0f) }
    var fullscreenFrame by remember(state.videoId, isVideoMode) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(state.fullscreen, isVideoMode, motionScale) {
        val target = if (state.fullscreen && isVideoMode) 1f else 0f
        if (motionScale <= 0f) fullscreenMotion.snapTo(target)
        else if (target != fullscreenMotion.value) {
            if (isVideoMode) {
                val captured = CompletableDeferred<Unit>()
                player.prepareWindowHandoff(onCancelled = { captured.complete(Unit) }) { captured.complete(Unit) }
                captured.await()
                fullscreenFrame = WatchTransition.videoFrame?.takeIf { it.videoId == state.videoId }?.image
            }
            fullscreenMotion.animateTo(target, tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial))
        }
    }
    val fullscreenAmount = fullscreenMotion.value
    val fullscreenBounds = Rect(contentOrigin, Size(
        contentSize.width.toFloat(), contentSize.height.toFloat()))
    val pictureOrigin = if (isVideoMode && fullscreenAmount > 0f) lerp(mediaBounds, fullscreenBounds, fullscreenAmount) else mediaBounds
    val safeDrawing = WindowInsets.safeDrawing
    val safeLeftPx = safeDrawing.getLeft(density, layoutDirection).toFloat()
    val safeTopPx = safeDrawing.getTop(density).toFloat()
    val safeRightPx = safeDrawing.getRight(density, layoutDirection).toFloat()
    val safeBottomPx = safeDrawing.getBottom(density).toFloat()
    val parentWidthPx = (rootView.width - safeLeftPx - safeRightPx).coerceAtLeast(0f)
    val parentHeightPx = (rootView.height - safeTopPx - safeBottomPx).coerceAtLeast(0f)
    val browseDock = WatchTransition.browseMiniBounds()?.takeIf {
        abs(it.width - rootView.width) <= 2f && it.bottom <= rootView.height
    }
    val miniTopInsetDp = if (browseDock != null) {
        ((browseDock.top - safeTopPx).coerceAtLeast(0f) / density.density).roundToInt()
    } else 0
    val miniBottomInsetDp = if (browseDock != null) {
        ((rootView.height - safeBottomPx - browseDock.bottom).coerceAtLeast(0f) / density.density).roundToInt()
    } else 56
    val miniScreenWidthDp = if (parentWidthPx > 0f) {
        (parentWidthPx / density.density).toInt().coerceAtLeast(1)
    } else fallbackScreenWidthDp
    val miniAvailableHeightDp = ((parentHeightPx / density.density).toInt() -
        miniTopInsetDp - miniBottomInsetDp - 2 * MiniPlayerLayout.outerMarginDp(miniScreenWidthDp))
        .coerceAtLeast(1)
    val loadedMini = remember(miniStore) { miniStore?.load() }
    val miniWidthOverrideDp = loadedMini?.widthDp?.takeIf { it > 0 }?.let {
        MiniPlayerLayout.clampWidthDp(miniScreenWidthDp, it)
    } ?: MiniPlayerLayout.defaultWidthDp(miniScreenWidthDp)
    val savedCorner = loadedMini?.corner?.let { name ->
        MiniPlayerLayout.Corner.entries.firstOrNull { it.name == name }
    } ?: MiniPlayerLayout.Corner.BOTTOM_RIGHT
    val baseBottomCorner = MiniPlayerLayout.bottomCornerFor(savedCorner)
    var pullBaseCorner by remember(restoreKey) { mutableStateOf(baseBottomCorner) }
    val renderedCoverRatio = mediaBounds.takeUnless(Rect::isEmpty)?.let { it.width / it.height } ?: coverAspectRatio
    val collapsingCoverRatio = remember(collapsing, state.videoId, restoreKey) {
        renderedCoverRatio.takeIf { collapsing }
    }
    val miniRatio = if (isVideoMode) MiniPlayerLayout.DEFAULT_ASPECT_RATIO else collapsingCoverRatio ?: renderedCoverRatio
    val miniSpec = MiniPlayerLayout.computeSpec(
        miniScreenWidthDp,
        miniBottomInsetDp,
        miniWidthOverrideDp,
        miniRatio,
        miniAvailableHeightDp,
    )
    val bottomLeftMiniBounds = if (parentWidthPx > 0f && parentHeightPx > 0f) {
        MiniPlayerLayout.dockBoundsPx(
            parentWidthPx = parentWidthPx,
            parentHeightPx = parentHeightPx,
            windowOffsetX = safeLeftPx,
            windowOffsetY = safeTopPx,
            density = density.density,
            spec = miniSpec,
            topInsetDp = miniTopInsetDp,
            corner = MiniPlayerLayout.Corner.BOTTOM_LEFT,
        )
    } else Rect.Zero
    val bottomRightMiniBounds = if (parentWidthPx > 0f && parentHeightPx > 0f) {
        MiniPlayerLayout.dockBoundsPx(
            parentWidthPx = parentWidthPx,
            parentHeightPx = parentHeightPx,
            windowOffsetX = safeLeftPx,
            windowOffsetY = safeTopPx,
            density = density.density,
            spec = miniSpec,
            topInsetDp = miniTopInsetDp,
            corner = MiniPlayerLayout.Corner.BOTTOM_RIGHT,
        )
    } else Rect.Zero
    val (dockedCollapseBounds, chosenBottomCorner) = if (
        !mediaBounds.isEmpty && bottomLeftMiniBounds != Rect.Zero && bottomRightMiniBounds != Rect.Zero
    ) {
        MiniPlayerLayout.pullDownBounds(
            origin = pictureOrigin,
            bottomLeft = bottomLeftMiniBounds,
            bottomRight = bottomRightMiniBounds,
            baseCorner = pullBaseCorner,
            progress = animatedCollapse,
            horizontalDx = dragDx,
            parentWidthPx = parentWidthPx,
        )
    } else Rect.Zero to baseBottomCorner
    // Layout can change while held; keep the grab point attached to the finger, not the re-measured picture or dock.
    val liveCollapseOffset = if (draggingCollapse) dragCenter - dockedCollapseBounds.center else collapseOffset
    val pullCollapseBounds = dockedCollapseBounds.translate(liveCollapseOffset)
    val targetMiniBounds = if (chosenBottomCorner == MiniPlayerLayout.Corner.BOTTOM_LEFT) {
        bottomLeftMiniBounds
    } else {
        bottomRightMiniBounds
    }

    val latestOnBack by rememberUpdatedState(onBack)
    val latestMinimizeEnabled by rememberUpdatedState(minimizeEnabled && !lyricsOpen && !panelOpen && !overflowOpen)
    val latestOnPrepareCollapse by rememberUpdatedState(onPrepareCollapse)
    val latestOnCancelCollapse by rememberUpdatedState(onCancelCollapse)
    val latestOnMinimizeComplete by rememberUpdatedState(onMinimizeComplete)
    val latestTargetMiniBounds by rememberUpdatedState(targetMiniBounds)
    val latestChosenBottomCorner by rememberUpdatedState(chosenBottomCorner)
    val latestParentWidthPx by rememberUpdatedState(parentWidthPx)
    val latestParentHeightPx by rememberUpdatedState(parentHeightPx)
    val latestSafeLeftPx by rememberUpdatedState(safeLeftPx)
    val latestSafeTopPx by rememberUpdatedState(safeTopPx)
    val latestMiniSpec by rememberUpdatedState(miniSpec)
    val latestMediaBounds by rememberUpdatedState(pictureOrigin)
    val latestBottomLeftMiniBounds by rememberUpdatedState(bottomLeftMiniBounds)
    val latestBottomRightMiniBounds by rememberUpdatedState(bottomRightMiniBounds)

    fun currentCollapseOffset(): Offset {
        if (!draggingCollapse) return collapseOffset
        val docked = MiniPlayerLayout.pullDownBounds(latestMediaBounds,
            latestBottomLeftMiniBounds, latestBottomRightMiniBounds, pullBaseCorner,
            dragCollapse, dragDx, latestParentWidthPx).first
        return dragCenter - docked.center
    }

    fun triggerAnimatedMinimize() {
        if (closingPlayer) return
        if (!latestMinimizeEnabled) {
            latestOnBack()
            return
        }
        val startOffset = currentCollapseOffset()
        collapseOffset = startOffset
        collapseJob?.cancel()
        closingPlayer = true
        draggingCollapse = false
        fullscreenFrame = null
        latestOnPrepareCollapse()
        val chosenCorner = latestChosenBottomCorner
        val finalDockBounds = latestTargetMiniBounds.takeUnless { it.isEmpty || motionScale <= 0f }
        val parentWidth = latestParentWidthPx
        val parentHeight = latestParentHeightPx
        val spec = latestMiniSpec
        val targetDx = if (chosenCorner == MiniPlayerLayout.Corner.BOTTOM_LEFT) {
            -max(parentWidth, 1f)
        } else {
            max(parentWidth, 1f)
        }
        if (parentWidth > 0f && parentHeight > 0f && finalDockBounds != null) {
            val restX = parentWidth - spec.rightMarginDp * density.density - spec.widthDp * density.density
            val restY = parentHeight - spec.bottomMarginDp * density.density - spec.heightDp * density.density
            val txDp = (finalDockBounds.left - latestSafeLeftPx - restX) / density.density
            val tyDp = (finalDockBounds.top - latestSafeTopPx - restY) / density.density
            miniStore?.save(spec.widthDp, txDp, tyDp, chosenCorner)
        }
        val startProgress = maxOf(dragCollapse, predictiveProgress?.coerceIn(0f, 1f) ?: 0f)
        val startDx = dragDx
        collapseJob = scope.launch {
            var completed = false
            try {
                if (finalDockBounds != null && (startProgress < 1f || startDx != targetDx)) {
                    val durationMs = (motionDuration(AppMotion.WINDOW_MS, motionScale) * (1f - startProgress * 0.5f))
                        .roundToInt().coerceAtLeast(100)
                    Animatable(0f).animateTo(1f, tween(durationMs, easing = AppMotion.Spatial)) {
                        dragCollapse = lerp(startProgress, 1f, value)
                        dragDx = lerp(startDx, targetDx, value)
                        collapseOffset = startOffset * (1f - value)
                    }
                }
                completed = true
                latestOnMinimizeComplete(finalDockBounds)
            } catch (cancelled: CancellationException) {
                if (!completed) closingPlayer = false
                throw cancelled
            }
        }
    }

    val latestMinimize by rememberUpdatedState(::triggerAnimatedMinimize)
    LaunchedEffect(minimizeRequestVersion) {
        if (minimizeRequestVersion > 0) latestMinimize()
    }

    val touchSlop = LocalViewConfiguration.current.touchSlop
    val dragThreshold = with(density) { 72.dp.toPx() }
    val densityValue = density.density

    fun cancelCollapseDrag() {
        val fromOffset = currentCollapseOffset()
        draggingCollapse = false
        if (closingPlayer) return
        collapseOffset = fromOffset
        val fromProgress = dragCollapse
        val fromDx = dragDx
        collapseJob?.cancel()
        collapseJob = scope.launch {
            Animatable(0f).animateTo(1f,
                tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial)) {
                dragCollapse = fromProgress * (1f - value)
                dragDx = fromDx * (1f - value)
                collapseOffset = fromOffset * (1f - value)
            }
            latestOnCancelCollapse()
        }
    }

    val swipeMinimizeModifier = Modifier.pointerInput(motionScale, restoreKey, dragThreshold, touchSlop) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // Suspend for the next down before checking dismissal so the main thread can draw.
            if (closingPlayer || !latestMinimizeEnabled || latestTargetMiniBounds.isEmpty || latestMediaBounds.isEmpty) {
                return@awaitEachGesture
            }
            if (trackChanging) return@awaitEachGesture
            val picture = latestMediaBounds.translate(-contentOrigin)
            if (!picture.contains(down.position)) return@awaitEachGesture
            // Keep the point grabbed at DOWN while hold recognition waits through relayout.
            val downPictureCenter = latestMediaBounds.center
            val grabOffset = downPictureCenter - (down.position + contentOrigin)
            // Embedded video consumes taps; observe hold intent before its Main pass so a short swipe still belongs to the pager or vertical track gesture.
            val cancelled = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                var interrupted = false
                while (!interrupted) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id }
                    interrupted = change == null || !change.pressed ||
                        event.changes.count { it.pressed } > 1 ||
                        (change.position - down.position).getDistance() > touchSlop
                }
                true
            }
            if (cancelled == true) return@awaitEachGesture
            if (closingPlayer || trackChanging) return@awaitEachGesture
            down.consume()
            collapseJob?.cancel()
            dragCenter = downPictureCenter
            draggingCollapse = true
            fullscreenFrame = null
            latestOnPrepareCollapse()
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            var crossedThreshold = false
            var committed = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } >= 2) return@awaitEachGesture
                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    val travel = change.position - down.position
                    tracker.addPosition(change.uptimeMillis, change.position)
                    if (!change.pressed) {
                        change.consume()
                        if (!closingPlayer &&
                            GestureResistance.commits(travel.y, tracker.calculateVelocity().y, dragThreshold, densityValue)
                        ) {
                            committed = true
                            if (!crossedThreshold) haptic()
                            latestMinimize()
                        }
                        return@awaitEachGesture
                    }
                    if (!change.positionChanged()) continue
                    if (closingPlayer) return@awaitEachGesture
                    change.consume()
                    if (!crossedThreshold && travel.y >= dragThreshold) {
                        crossedThreshold = true
                        haptic()
                    }
                    dragCollapse = MiniPlayerLayout.pullDownProgress(latestMediaBounds, latestTargetMiniBounds, travel.y)
                    dragDx = travel.x
                    if (abs(travel.x) > touchSlop) pullBaseCorner = if (travel.x < 0f) {
                        MiniPlayerLayout.Corner.BOTTOM_LEFT
                    } else MiniPlayerLayout.Corner.BOTTOM_RIGHT
                    dragCenter = change.position + contentOrigin + grabOffset
                }
            } finally {
                if (!committed) cancelCollapseDrag()
            }
        }
    }

    fun settleTrack(direction: Float?) {
        val targetDirection = direction?.takeIf {
            if (it < 0f) player.uiState.value.hasNext else player.hasPreviousMusicEntry()
        }
        trackMotion?.cancel()
        trackMotion = scope.launch {
            trackChanging = true
            try {
                if (targetDirection != null) {
                    val height = trackStageHeight.toFloat().coerceAtLeast(1f)
                    if (motionScale > 0f) {
                        Animatable(trackDragY).animateTo(targetDirection * height,
                            tween(motionDuration(AppMotion.WINDOW_MS / 2, motionScale), easing = AppMotion.Spatial)) {
                            trackDragY = value
                        }
                    }
                    val previous = player.uiState.value.queueEntryId to player.uiState.value.videoId
                    val preview = if (targetDirection < 0f) nextTrackPreview else previousTrackPreview
                    if (preview != null) player.playMusicNeighbor(preview.entryId, forward = targetDirection < 0f)
                    else if (targetDirection < 0f) player.onNext() else player.skipToPreviousMusicEntry()
                    val repeatsSingle = player.uiState.value.let {
                        it.musicRepeatAll && it.queueItems.singleOrNull()?.entryId == it.queueEntryId
                    }
                    val changed = repeatsSingle || kotlinx.coroutines.withTimeoutOrNull(1_500L) {
                        player.uiState.first { (it.queueEntryId to it.videoId) != previous }
                    } != null
                    trackDragY = if (changed) 0f else trackDragY
                }
                if (motionScale > 0f) {
                    Animatable(trackDragY).animateTo(0f,
                        tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial)) {
                        trackDragY = value
                    }
                } else trackDragY = 0f
            } finally {
                trackDragY = 0f
                trackChanging = false
            }
        }
    }
    val canChangeTrack by rememberUpdatedState(state.videoId != null && !restoring &&
        !collapsing && !lyricsOpen && !panelOpen && !overflowOpen && !trackChanging && fullscreenAmount <= 0.001f)
    val swipeTrackModifier = Modifier.pointerInput(player, dragThreshold, touchSlop) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!canChangeTrack || trackSeekBounds.contains(down.position + contentOrigin)) return@awaitEachGesture
            nextTrackPreview = player.previewMusicNeighbor(forward = true)
            previousTrackPreview = player.previewMusicNeighbor(forward = false)
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            var vertical = false
            var completed = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } > 1) return@awaitEachGesture
                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    if (draggingCollapse) return@awaitEachGesture
                    val travel = change.position - down.position
                    tracker.addPosition(change.uptimeMillis, change.position)
                    if (!change.pressed) {
                        if (vertical && canChangeTrack) {
                            val direction = if (travel.y < 0f) -1f else 1f
                            val commit = GestureResistance.commits(abs(travel.y),
                                tracker.calculateVelocity().y * direction, dragThreshold, densityValue)
                            completed = true
                            if (commit) haptic()
                            settleTrack(direction.takeIf { commit })
                            change.consume()
                        }
                        return@awaitEachGesture
                    }
                    if (!vertical && max(abs(travel.x), abs(travel.y)) > touchSlop) {
                        if (change.isConsumed || abs(travel.y) <= abs(travel.x) * 1.15f) return@awaitEachGesture
                        vertical = true
                    }
                    if (vertical) {
                        val available = if (travel.y < 0f) player.uiState.value.hasNext else player.hasPreviousMusicEntry()
                        trackDragY = if (available) travel.y else travel.y * .2f
                        change.consume()
                    }
                }
            } finally {
                if (vertical && !completed) settleTrack(null)
            }
        }
    }

    val pagerState = rememberPagerState(initialPage = if (isVideoMode) 1 else 0, pageCount = { 2 })
    val currentIsVideoMode by rememberUpdatedState(isVideoMode)
    var requestedPage by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(isVideoMode, motionScale) {
        val target = if (isVideoMode) 1 else 0
        if (pagerState.currentPage != target && !pagerState.isScrollInProgress) {
            requestedPage = target
            try {
                if (motionScale > 0f) {
                    pagerState.animateScrollToPage(
                        target,
                        animationSpec = tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial),
                    )
                } else {
                    pagerState.scrollToPage(target)
                }
            } finally {
                if (requestedPage == target) requestedPage = null
            }
        }
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage to pagerState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { (page, scrolling) ->
                if (!scrolling && requestedPage == null && (page == 1) != currentIsVideoMode) {
                    haptic()
                    player.onMusicVideoView(page == 1)
                }
            }
    }
    val pagerSelection = (pagerState.currentPage + pagerState.currentPageOffsetFraction).coerceIn(0f, 1f)

    val activeKbps = state.audioBitrate.takeIf { it > 0 }?.let(PlayerUi::audioBitrateKbps)
    val qualityValueLabel = activeKbps?.let { "$it kbps" } ?: stringResource(R.string.player_quality_auto)
    val openQuality = { qualityDialogOpen = true }
    LaunchedEffect(qualityDialogOpen, state.videoId, state.prepared) {
        if (qualityDialogOpen && state.prepared) player.onAudioQualityMenuOpened()
    }

    val morphingMedia = restoring ||
        (collapsing && !mediaBounds.isEmpty && targetMiniBounds != Rect.Zero)

    Box(Modifier.fillMaxSize().onGloballyPositioned { contentOrigin = it.positionInWindow(); contentSize = it.size }
        .then(swipeMinimizeModifier).then(swipeTrackModifier)) {
        if (backdrop != null && (restoring || collapsing)) {
            Image(
                bitmap = backdrop.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
            )
        }
        val bgAlpha = if (restoring) {
            ((entry.value - 0.08f) / 0.92f).coerceIn(0f, 1f)
        } else {
            val rem = (1f - animatedCollapse).coerceIn(0f, 1f)
            rem * rem * (1f - animatedCollapse * 0.25f).coerceAtLeast(0f)
        }
        val fullContentAlpha = if (restoring) {
            ((entry.value - 0.18f) / 0.82f).coerceIn(0f, 1f)
        } else {
            (1f - animatedCollapse / 0.36f).coerceIn(0f, 1f)
        }

        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = if (backdrop == null) 1f else bgAlpha }
                .then(if (ambient) Modifier.background(Brush.verticalGradient(listOf(topBg, midBg, bottomBg))) else Modifier.background(background)),
        )

        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .testTag("music-player")
                .onSizeChanged { trackStageHeight = it.height },
        ) {
            val viewportHeight = (maxHeight - with(density) { (safeTopPx + safeBottomPx).toDp() }).coerceAtLeast(0.dp)
            val viewportWidth = (maxWidth - with(density) { (safeLeftPx + safeRightPx).toDp() }).coerceAtLeast(0.dp)
            val controlInset = if (viewportWidth < 340.dp) 8.dp else 24.dp
            val coverSize = (viewportHeight - 414.dp).coerceIn(140.dp, 380.dp)
                .coerceAtMost((viewportWidth - 48.dp).coerceAtLeast(0.dp))
            val displayTitle = item?.title?.takeIf { it.isNotBlank() } ?: state.title
            val displayAuthor = item?.music?.artists?.joinToString(", ") { it.title }?.takeIf { it.isNotBlank() }
                ?: item?.author?.takeIf { it.isNotBlank() } ?: state.author.orEmpty()
            val playbackNotice = when (state.notice) {
                PlaybackNotice.PAYMENT_REQUIRED -> stringResource(R.string.player_payment_required)
                null -> null
            }
            val renderTrackPage: @Composable (QueueItem?, Boolean, Modifier) -> Unit = { previewItem, preview, pageModifier ->
                val item = if (preview) previewItem else item
                val itemEntry = if (preview) previewItem?.entry() else itemEntry
                val artworkUrl = if (preview) previewItem?.thumbnailUrl.orEmpty() else artworkUrl
                val state = if (preview) state.copy(videoId = previewItem?.videoId,
                    queueEntryId = previewItem?.entryId, title = previewItem?.title.orEmpty(),
                    author = previewItem?.author, artwork = previewItem?.thumbnailUrl,
                    durationMs = 0L, isPlaying = false, loading = false, notice = null, error = null) else state
                val extras = if (preview) MusicPlayerExtras() else extras
                val music = if (preview) MusicPlaybackState(item = previewItem) else music
                val displayTitle = item?.title?.takeIf { it.isNotBlank() } ?: state.title
                val displayAuthor = item?.music?.artists?.joinToString(", ") { it.title }?.takeIf { it.isNotBlank() }
                    ?: item?.author?.takeIf { it.isNotBlank() }
                    ?: state.author?.takeIf { it.isNotBlank() }
                    ?: extras.channelName.orEmpty()
                val playbackNotice = when (state.notice) {
                    PlaybackNotice.PAYMENT_REQUIRED -> stringResource(R.string.player_payment_required)
                    null -> null
                }
                val firstArtistId = item?.music?.artists?.firstOrNull { !it.id.isNullOrBlank() }?.id
                    ?: extras.channelId.takeIf { it.isNotBlank() }

                Column(
                    Modifier
                        .fillMaxSize()
                        .then(pageModifier)
                        .graphicsLayer {
                            alpha = fullContentAlpha * (1f - fullscreenAmount)
                        }
                        .then(if (ambient) Modifier.background(Brush.verticalGradient(listOf(topBg, midBg, bottomBg))) else Modifier.background(background))
                        .windowInsetsPadding(safeDrawing)
                        .then(if (lyricsOpen || state.fullscreen) Modifier.clearAndSetSemantics {} else Modifier),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .testTag("music-player-top-bar")
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppIconButton(
                            icon = AppIcon.ChevronDown,
                            description = stringResource(R.string.a11y_back),
                            color = ink,
                            onClick = { triggerAnimatedMinimize() },
                        )
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            if (state.videoId != null) {
                                MusicModeToggle(
                                    isVideo = isVideoMode,
                                    selectionFraction = pagerSelection,
                                    onSelect = { wantVideo ->
                                        if (wantVideo != isVideoMode) {
                                            haptic()
                                            player.onMusicVideoView(wantVideo)
                                        }
                                    },
                                )
                            }
                        }
                        if (state.castAvailable || state.casting) {
                            IconButton(onClick = onCast) {
                                Icon(
                                    painter = painterResource(if (state.casting) R.drawable.ic_cast_connected else R.drawable.ic_cast),
                                    contentDescription = stringResource(R.string.cast),
                                    tint = ink,
                                )
                            }
                        }
                        AppIconButton(
                            icon = AppIcon.More,
                            description = stringResource(R.string.a11y_more_options),
                            color = ink,
                            onClick = { overflowOpen = true },
                        )
                    }

                    val mediaStage: @Composable (Modifier) -> Unit = { stageModifier ->
                        BoxWithConstraints(
                            stageModifier
                                .fillMaxWidth()
                                .testTag("music-media-stage")
                                .graphicsLayer {
                                    alpha = if (morphingMedia) 0f else 1f
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            val pagerModifier = if (viewportHeight >= 560.dp) {
                                Modifier.fillMaxSize()
                            } else {
                                Modifier.fillMaxWidth().height(coverSize)
                            }
                            val stageCoverSize = if (viewportHeight >= 560.dp) {
                                minOf((maxWidth - 48.dp).coerceAtLeast(0.dp), maxHeight, 380.dp).coerceAtLeast(140.dp)
                            } else {
                                coverSize
                            }
                            val videoMaxHeight = if (viewportHeight >= 560.dp) maxHeight else coverSize
                            val stageVideoWidth = minOf((maxWidth - 40.dp).coerceAtLeast(0.dp), videoMaxHeight * 16f / 9f, 520.dp)

                            if (preview) {
                                Box(pagerModifier, contentAlignment = Alignment.Center) {
                                    Artwork(artworkUrl, Modifier.size(stageCoverSize).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
                                }
                            } else HorizontalPager(
                                state = pagerState,
                                modifier = pagerModifier,
                                userScrollEnabled = state.videoId != null && !closingPlayer && !draggingCollapse && !restoring,
                                beyondViewportPageCount = 1,
                            ) { page ->
                                if (page == 0) {
                                    var coverPressed by remember { mutableStateOf(false) }
                                    val pauseScale by animateFloatAsState(
                                        targetValue = if (motionScale <= 0f || state.isPlaying || state.loading) 1f else 0.93f,
                                        animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
                                        label = "music-cover-scale",
                                    )
                                    val pressScale by animateFloatAsState(
                                        targetValue = if (coverPressed && motionScale > 0f) 0.95f else 1f,
                                        animationSpec = spring(dampingRatio = 0.54f, stiffness = 540f),
                                        label = "music-cover-press-scale",
                                    )
                                    val coverBump = remember { Animatable(1f) }
                                    val coverScale = pauseScale * pressScale * coverBump.value
                                    var doubleTapLikeBurst by remember(state.videoId) { mutableIntStateOf(0) }
                                    val burstScale = remember { Animatable(0f) }
                                    val burstAlpha = remember { Animatable(0f) }
                                    val burstTilt = remember { Animatable(0f) }
                                    val burstRing = remember { Animatable(0f) }
                                    LaunchedEffect(doubleTapLikeBurst) {
                                        if (doubleTapLikeBurst <= 0) {
                                            burstAlpha.snapTo(0f)
                                            burstScale.snapTo(0f)
                                            burstTilt.snapTo(0f)
                                            burstRing.snapTo(0f)
                                            coverBump.snapTo(1f)
                                        } else if (motionScale > 0f) {
                                            burstAlpha.snapTo(1f)
                                            burstScale.snapTo(0.48f)
                                            burstTilt.snapTo(-14f)
                                            burstRing.snapTo(0.01f)
                                            coroutineScope {
                                                launch {
                                                    coverBump.snapTo(0.95f)
                                                    coverBump.animateTo(1.035f, spring(dampingRatio = 0.5f, stiffness = 540f))
                                                    coverBump.animateTo(1f, spring(dampingRatio = 0.56f, stiffness = 420f))
                                                }
                                                launch {
                                                    burstScale.animateTo(1.12f, spring(dampingRatio = 0.46f, stiffness = 460f))
                                                    burstScale.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 420f))
                                                }
                                                launch {
                                                    burstTilt.animateTo(0f, spring(dampingRatio = 0.48f, stiffness = 420f))
                                                }
                                                launch {
                                                    burstRing.animateTo(1f, tween(motionDuration(460, motionScale), easing = FastOutSlowInEasing))
                                                    burstRing.snapTo(0f)
                                                }
                                                launch {
                                                    delay(motionDuration(460, motionScale).toLong())
                                                    burstAlpha.animateTo(0f, tween(motionDuration(240, motionScale)))
                                                }
                                            }
                                        } else {
                                            burstScale.snapTo(1f)
                                            burstTilt.snapTo(0f)
                                            burstRing.snapTo(0f)
                                            burstAlpha.snapTo(1f)
                                            delay(360L)
                                            burstAlpha.snapTo(0f)
                                        }
                                    }
                                    val latestVideoId by rememberUpdatedState(state.videoId)
                                    val latestRating by rememberUpdatedState(extras.rating)
                                    val latestVotePending by rememberUpdatedState(extras.votePending)
                                    val latestOnLike by rememberUpdatedState(onLike)
                                    val latestHaptic by rememberUpdatedState(haptic)
                                    val doubleTapSlopPx = with(density) { 72.dp.toPx() }
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Box(
                                            Modifier
                                                .size(stageCoverSize)
                                                .graphicsLayer {
                                                    scaleX = coverScale
                                                    scaleY = coverScale
                                                }
                                                .then(if (!isVideoMode) captureMediaBounds else Modifier)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(ink.copy(alpha = 0.08f))
                                                .testTag("music-cover-artwork")
                                                .pointerInput(Unit) {
                                                    var lastTapTime = 0L
                                                    var lastTapPos = Offset.Zero
                                                    awaitEachGesture {
                                                        val down = awaitFirstDown(requireUnconsumed = false)
                                                        coverPressed = true
                                                        val downPos = down.position
                                                        var moved = false
                                                        try {
                                                            while (true) {
                                                                val event = awaitPointerEvent()
                                                                if (event.changes.count { it.pressed } >= 2) {
                                                                    moved = true
                                                                    coverPressed = false
                                                                    return@awaitEachGesture
                                                                }
                                                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                                if (change.isConsumed) {
                                                                    moved = true
                                                                    coverPressed = false
                                                                    return@awaitEachGesture
                                                                }
                                                                if ((change.position - downPos).getDistance() > touchSlop) {
                                                                    moved = true
                                                                    coverPressed = false
                                                                }
                                                                if (!change.pressed) {
                                                                    coverPressed = false
                                                                    if (!moved) {
                                                                        val now = change.uptimeMillis
                                                                        val dt = now - lastTapTime
                                                                        if (lastTapTime > 0L && dt in 20L..420L && (change.position - lastTapPos).getDistance() <= doubleTapSlopPx) {
                                                                            lastTapTime = 0L
                                                                            if (latestVideoId != null) {
                                                                                latestHaptic()
                                                                                doubleTapLikeBurst++
                                                                                if (latestRating != VideoRating.Like && !latestVotePending) {
                                                                                    latestOnLike()
                                                                                }
                                                                            }
                                                                        } else {
                                                                            lastTapTime = now
                                                                            lastTapPos = change.position
                                                                        }
                                                                    }
                                                                    return@awaitEachGesture
                                                                }
                                                            }
                                                        } finally {
                                                            coverPressed = false
                                                        }
                                                    }
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            MusicCoverArtwork(
                                                artworkUrl = artworkUrl,
                                                motionScale = if (trackChanging) 0f else motionScale,
                                                secondary = secondary,
                                                onAspectRatio = { coverAspectRatio = it },
                                                onFrame = { image ->
                                                    coverFrame = image
                                                    if (image != null) state.videoId?.let {
                                                        WatchTransition.retainMusicCover(it, artworkUrl, image)
                                                    }
                                                },
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                            if (burstAlpha.value > 0.01f) {
                                                Box(
                                                    Modifier
                                                        .size(88.dp)
                                                        .testTag("music-cover-like-burst")
                                                        .drawBehind {
                                                            val p = burstRing.value
                                                            if (p > 0f && p < 1f) {
                                                                drawCircle(
                                                                    color = Color.White.copy(alpha = (1f - p) * 0.55f),
                                                                    radius = (size.minDimension * 0.5f) * (1f + p * 0.65f),
                                                                    style = Stroke(width = (3f * (1f - p * 0.5f)).dp.toPx()),
                                                                )
                                                            }
                                                        }
                                                        .graphicsLayer {
                                                            alpha = burstAlpha.value
                                                            scaleX = burstScale.value
                                                            scaleY = burstScale.value
                                                        }
                                                        .clip(CircleShape)
                                                        .background(Color.Black.copy(alpha = 0.62f))
                                                        .border(1.dp, Color.White.copy(alpha = 0.24f), CircleShape),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    AppIcon(
                                                        AppIcon.LikeFilled,
                                                        Modifier
                                                            .size(42.dp)
                                                            .graphicsLayer { rotationZ = burstTilt.value },
                                                        color = Color.White,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Box(
                                            Modifier
                                                .width(stageVideoWidth)
                                                .aspectRatio(16f / 9f)
                                                .then(if (isVideoMode) captureMediaBounds else Modifier)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(Color.Black),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (!isVideoMode) {
                                                when {
                                                    artworkUrl.isNotBlank() -> Artwork(
                                                        asset = artworkUrl,
                                                        modifier = Modifier.fillMaxSize(),
                                                        contentScale = ContentScale.Crop,
                                                    )
                                                    else -> AppIcon(AppIcon.Music, Modifier.size(48.dp), color = Color.White.copy(alpha = 0.72f))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val metadataAndPills: @Composable () -> Unit = {
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Column(
                                Modifier
                                    .widthIn(max = 520.dp)
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp),
                            ) {
                                AppText(
                                    text = displayTitle,
                                    modifier = Modifier.testTag("music-track-title"),
                                    size = 24,
                                    line = 30,
                                    weight = FontWeight.Bold,
                                    maxLines = 2,
                                    color = ink,
                                )
                                if (displayAuthor.isNotBlank()) {
                                    Spacer(Modifier.height(4.dp))
                                    AppText(
                                        text = displayAuthor,
                                        size = 16,
                                        line = 22,
                                        maxLines = 1,
                                        color = secondary,
                                        modifier = if (firstArtistId != null) {
                                            Modifier.clickable(role = Role.Button) {
                                                onBrowseArtistOrAlbum(MusicRequest(firstArtistId))
                                            }
                                        } else Modifier,
                                    )
                                }
                                playbackNotice?.let { message ->
                                    AppText(
                                        message,
                                        modifier = Modifier.padding(top = 8.dp).testTag("music-playback-notice"),
                                        color = secondary,
                                    )
                                }
                            }

                            Spacer(Modifier.height(14.dp))

                            Row(
                                Modifier
                                    .widthIn(max = 520.dp)
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 24.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MusicVotePill(
                                    rating = extras.rating,
                                    pendingRating = extras.pendingRating,
                                    likeLabel = extras.likeLabel,
                                    dislikeLabel = extras.dislikeLabel,
                                    enabled = state.videoId != null && !extras.votePending,
                                    onLike = onLike,
                                    onDislike = onDislike,
                                )
                                if (music.failed || music.extensionFailed) {
                                    MusicActionPill(
                                        icon = AppIcon.Refresh,
                                        label = stringResource(R.string.retry),
                                        onClick = {
                                            if (music.extensionFailed) player.skipToNext() else player.musicPlayback?.retry()
                                        },
                                    )
                                }
                                MusicActionPill(
                                    icon = AppIcon.Lyrics,
                                    label = stringResource(R.string.music_lyrics),
                                    onClick = { haptic(); lyricsOpen = true },
                                )
                                MusicActionPill(
                                    icon = AppIcon.Comment,
                                    label = extras.commentCount.ifBlank { stringResource(R.string.comments_title) },
                                    onClick = { haptic(); onOpenComments() },
                                )
                                MusicIconActionPill(
                                    painter = R.drawable.ic_quality,
                                    label = qualityValueLabel,
                                    onClick = {
                                        haptic()
                                        openQuality()
                                    },
                                )
                                if (state.sleepTimerActive) {
                                    MusicActionPill(
                                        icon = AppIcon.Clock,
                                        label = formatSleepTimerBadge(state).orEmpty(),
                                        onClick = { haptic(); sleepTimerDialogOpen = true },
                                    )
                                }
                                if (abs(state.speed - 1f) > 0.01f) {
                                    MusicIconActionPill(
                                        painter = R.drawable.ic_playback_speed,
                                        label = PlayerUi.speedLabel(state.speed),
                                        onClick = { haptic(); speedDialogOpen = true },
                                        onLongClick = { haptic(); player.onSpeed(1f) },
                                    )
                                }
                                MusicActionPill(
                                    icon = AppIcon.Bookmark,
                                    label = stringResource(R.string.comments_composer_save),
                                    onClick = { haptic(); onSave(itemEntry) },
                                )
                                MusicActionPill(
                                    icon = AppIcon.Share,
                                    label = stringResource(R.string.share),
                                    onClick = { haptic(); onShare() },
                                )
                                MusicActionPill(
                                    icon = AppIcon.Download,
                                    label = stringResource(R.string.download),
                                    onClick = { haptic(); onDownload() },
                                )
                            }

                            state.error?.let { message ->
                                Spacer(Modifier.height(10.dp))
                                Row(
                                    Modifier.padding(horizontal = 24.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    AppText(message, Modifier.weight(1f, fill = false), color = secondary, maxLines = 2)
                                    TextButton(onClick = player::onRetry) {
                                        AppText(stringResource(R.string.retry), weight = FontWeight.Medium, color = ink)
                                    }
                                }
                            }
                        }
                    }

                    if (viewportHeight >= 560.dp) {
                        mediaStage(Modifier.weight(1f))
                        Spacer(Modifier.height(12.dp))
                        metadataAndPills()
                        Spacer(Modifier.height(10.dp))
                    } else {
                        Column(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(top = 8.dp, bottom = 12.dp)
                                .testTag("music-player-content"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            mediaStage(Modifier)
                            Spacer(Modifier.height(16.dp))
                            metadataAndPills()
                        }
                    }

                Column(
                    Modifier.fillMaxWidth().testTag("music-transport-controls"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CurrentMusicProgress(
                        entryKey = state.queueEntryId ?: state.videoId,
                        positionMs = if (preview) remember { mutableStateOf(0L) } else player.positionState,
                        durationMs = state.durationMs,
                        playing = state.isPlaying,
                        onSeek = player::onSeek,
                        modifier = Modifier
                            .widthIn(max = 520.dp)
                            .fillMaxWidth()
                            .padding(horizontal = controlInset)
                            .then(if (preview) Modifier else Modifier.onGloballyPositioned { trackSeekBounds = it.boundsInWindow() }),
                    )

                    Spacer(Modifier.height(8.dp))

                    val shuffleActive = state.musicShuffle
                    val repeatIcon = if (state.loopMode == LoopMode.LOOP_ONE) AppIcon.RepeatOne else AppIcon.RepeatAll
                    val repeatActive = state.loopMode == LoopMode.LOOP_ONE || state.musicRepeatAll

                    Row(
                        Modifier
                            .widthIn(max = 520.dp)
                            .fillMaxWidth()
                            .padding(horizontal = controlInset),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        MusicTransportToggleButton(
                            icon = AppIcon.Shuffle,
                            description = stringResource(R.string.music_shuffle),
                            active = shuffleActive,
                            onClick = { haptic(); player.toggleMusicShuffle() },
                        )
                        IconButton(
                            onClick = { haptic(); player.onPrevious() },
                            enabled = state.hasPrevious,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_player_previous),
                                contentDescription = stringResource(R.string.music_previous),
                                tint = ink.copy(alpha = if (state.hasPrevious) 1f else 0.36f),
                                modifier = Modifier.size(30.dp),
                            )
                        }
                        val playPause = PlayerUi.playPauseAction(state)
                        val transportEnabled = state.videoId != null && playbackNotice == null
                        val playInteraction = remember { MutableInteractionSource() }
                        val playPressed by playInteraction.collectIsPressedAsState()
                        val playScale by animateFloatAsState(
                            targetValue = if (playPressed && motionScale > 0f) 0.92f else 1f,
                            animationSpec = spring(dampingRatio = 0.7f, stiffness = 600f),
                            label = "music-play-scale",
                        )
                        Box(
                            Modifier
                                .size(68.dp)
                                .graphicsLayer {
                                    scaleX = playScale
                                    scaleY = playScale
                                }
                                .clip(CircleShape)
                                .background(ink.copy(alpha = if (transportEnabled) 1f else 0.45f))
                                .testTag("music-play-pause")
                                .clickable(
                                    interactionSource = playInteraction,
                                    indication = ripple(bounded = true),
                                    enabled = transportEnabled,
                                    role = Role.Button,
                                ) {
                                    haptic()
                                    player.onPlayPause()
                                }
                                .appDescription(playPause.label),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (playPause == PlayerUi.PlayPauseAction.Loading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(28.dp),
                                    color = if (ambient) bottomBg else background,
                                    strokeWidth = 2.5.dp,
                                )
                            } else {
                                Icon(
                                    painter = painterResource(playPause.playerIcon),
                                    contentDescription = null,
                                    modifier = Modifier.size(30.dp),
                                    tint = if (ambient) bottomBg else background,
                                )
                            }
                        }
                        IconButton(
                            onClick = { haptic(); player.onNext() },
                            enabled = state.hasNext || music.extensionFailed,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_player_next),
                                contentDescription = stringResource(R.string.music_next),
                                tint = ink.copy(alpha = if (state.hasNext || music.extensionFailed) 1f else 0.36f),
                                modifier = Modifier.size(30.dp),
                            )
                        }
                        MusicTransportToggleButton(
                            icon = repeatIcon,
                            description = stringResource(R.string.music_repeat),
                            active = repeatActive,
                            onClick = {
                                haptic()
                                player.cycleMusicRepeat()
                            },
                        )
                    }
                }

                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .padding(horizontal = controlInset, vertical = 4.dp)
                        .testTag("music-panel-tabs"),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BottomSheetTriggerTab(
                        label = stringResource(R.string.music_up_next),
                        onClick = { sheetTab = 0; panelOpen = true },
                        modifier = Modifier.weight(1f).testTag("music-open-queue"),
                    )
                    BottomSheetTriggerTab(
                        label = stringResource(R.string.music_lyrics),
                        onClick = { lyricsOpen = true },
                        modifier = Modifier.weight(1f).testTag("music-open-lyrics"),
                    )
                    BottomSheetTriggerTab(
                        label = stringResource(R.string.music_related),
                        onClick = { sheetTab = 2; panelOpen = true },
                        modifier = Modifier.weight(1f).testTag("music-open-related"),
                    )
                }
            }
            }
            val pageHeight = with(density) { maxHeight.toPx() }
            val incoming = if (trackDragY < 0f) nextTrackPreview else previousTrackPreview
            if (trackDragY != 0f && incoming != null) {
                key(incoming.entryId) {
                    renderTrackPage(incoming, true, Modifier
                        .graphicsLayer { translationY = trackDragY + if (trackDragY < 0f) pageHeight else -pageHeight }
                        .clearAndSetSemantics {})
                }
            }
            renderTrackPage(null, false, Modifier.graphicsLayer { translationY = trackDragY })

        // Only the column owns safe-area padding; the picture uses the full host's constraints and the stage's window coordinates.
        val originOffset = contentOrigin
        if (isVideoMode && !mediaBounds.isEmpty) {
            // One surface follows all three geometries; moving it out of the fading page avoids replacing live video with album artwork while frame capture is pending.
            val normalBounds = if (restoreBounds != null) lerp(restoreBounds, mediaBounds, entry.value) else mediaBounds
            val bounds = if (collapsing && pullCollapseBounds != Rect.Zero) pullCollapseBounds
                else lerp(normalBounds, fullscreenBounds, fullscreenAmount)
            val cornerDp = when {
                restoring -> lerp(MiniPlayerLayout.CORNER_DP.toFloat(), 12f, entry.value)
                collapsing -> lerp(lerp(12f, 0f, fullscreenAmount), MiniPlayerLayout.CORNER_DP.toFloat(), animatedCollapse)
                else -> lerp(12f, 0f, fullscreenAmount)
            }.dp
            val collapseFrame = WatchTransition.videoFrame?.takeIf {
                collapsing && it.videoId == state.videoId && !it.image.isRecycled
            }?.image
            Box(Modifier
                .align(AbsoluteAlignment.TopLeft)
                .absoluteOffset { IntOffset((bounds.left - originOffset.x).roundToInt(), (bounds.top - originOffset.y).roundToInt()) }
                .size(with(density) { bounds.width.toDp() }, with(density) { bounds.height.toDp() })
                .graphicsLayer { translationY = if (!collapsing && !restoring && fullscreenAmount <= 0.001f) trackDragY else 0f }
                .testTag(if (collapsing) "music-floating-picture" else "music-video-picture")
                .onGloballyPositioned {
                    if (restoring && it.size.width > 0 && it.size.height > 0) onRestoreFramePositioned(restoreKey)
                }
                .clip(RoundedCornerShape(cornerDp))
                .background(Color.Black)) {
                WatchPlayer(Modifier.fillMaxSize(), onBack = {
                    if (state.fullscreen) player.onFullscreenToggle() else triggerAnimatedMinimize()
                }, embeddedInMusic = !state.fullscreen, inheritTheme = true,
                    entryFrame = if (collapsing) null else fullscreenFrame ?: initialMediaFrame.takeIf { state.videoId == restoreVideoId },
                    handoffInMotion = restoring || collapsing || fullscreenMotion.isRunning,
                    onSwitchToCover = { haptic(); player.onMusicVideoView(false) },
                    onSurfaceChanged = onVideoSurfaceChanged)
                collapseFrame?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            }
        }
        if (!isVideoMode && restoreBounds != null) {
            val dest = if (mediaBounds.isEmpty) restoreBounds else mediaBounds
            val bounds = lerp(restoreBounds, dest, entry.value)
            val cornerDp = lerp(MiniPlayerLayout.CORNER_DP.toFloat(), 12f, entry.value).dp
            Box(
                Modifier
                    .align(AbsoluteAlignment.TopLeft)
                    .absoluteOffset { IntOffset((bounds.left - originOffset.x).roundToInt(), (bounds.top - originOffset.y).roundToInt()) }
                    .size(with(density) { bounds.width.toDp() }, with(density) { bounds.height.toDp() })
                    .onGloballyPositioned { if (it.size.width > 0 && it.size.height > 0) onRestoreFramePositioned(restoreKey) }
                    .clip(RoundedCornerShape(cornerDp))
                    .background(Color(0xFF141418)),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    initialMediaFrame != null -> Image(
                        initialMediaFrame.asImageBitmap(),
                        null,
                        Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                    artworkUrl.isNotBlank() -> Artwork(
                        artworkUrl,
                        Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                    else -> AppIcon(AppIcon.Music, color = Color.White.copy(alpha = 0.85f))
                }
            }
        } else if (!isVideoMode && collapsing && !mediaBounds.isEmpty && pullCollapseBounds != Rect.Zero) {
            val bounds = pullCollapseBounds
            val cornerDp = lerp(12f, MiniPlayerLayout.CORNER_DP.toFloat(), animatedCollapse).dp
            val collapseFrame = coverFrame?.takeUnless { it.isRecycled }
            Box(
                Modifier
                    .align(AbsoluteAlignment.TopLeft)
                    .absoluteOffset { IntOffset((bounds.left - originOffset.x).roundToInt(), (bounds.top - originOffset.y).roundToInt()) }
                    .size(with(density) { bounds.width.toDp() }, with(density) { bounds.height.toDp() })
                    .testTag("music-floating-picture")
                    .clip(RoundedCornerShape(cornerDp))
                    .background(if (isVideoMode) Color.Black else Color(0xFF141418)),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    collapseFrame != null -> Image(
                        collapseFrame.asImageBitmap(),
                        null,
                        Modifier.fillMaxSize(),
                        contentScale = if (isVideoMode) ContentScale.Fit else ContentScale.Crop,
                    )
                    artworkUrl.isNotBlank() -> Artwork(
                        artworkUrl,
                        Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                    else -> AppIcon(AppIcon.Music, color = Color.White.copy(alpha = 0.85f))
                }
            }
        }

        if (panelOpen) {
            var relatedMenu by remember(state.videoId) { mutableStateOf<MusicEntry?>(null) }
            val panelPager = rememberPagerState(if (sheetTab == 2) 1 else 0) { 2 }
            LaunchedEffect(panelPager) {
                snapshotFlow { panelPager.settledPage }.collect { sheetTab = if (it == 0) 0 else 2 }
            }
            PlayerModalSheet(onDismiss = { panelOpen = false }, expanded = true) {
                Column(
                    Modifier.fillMaxWidth().fillMaxHeight()
                        .then(if (relatedMenu == null) Modifier else Modifier.clearAndSetSemantics {}),
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        listOf(0 to R.string.music_up_next, 2 to R.string.music_related).forEach { (idx, label) ->
                            val selected = panelPager.currentPage == if (idx == 0) 0 else 1
                            val tabLabel = if (idx == 0 && state.queueItems.isNotEmpty()) {
                                "${stringResource(label)} · ${state.queueItems.size}"
                            } else {
                                stringResource(label)
                            }
                            Box(
                                Modifier
                                    .testTag("music-panel-tab-$idx")
                                    .clip(RoundedCornerShape(10.dp))
                                    .selectable(selected = selected, role = Role.Tab) {
                                        scope.launch {
                                            panelPager.animateScrollToPage(if (idx == 0) 0 else 1,
                                                animationSpec = tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial))
                                        }
                                    }
                                    .padding(horizontal = 20.dp, vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                AppText(
                                    tabLabel,
                                    size = 14,
                                    weight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (selected) DesignTokens.Ink else DesignTokens.Secondary,
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = DesignTokens.Border.copy(alpha = 0.4f))
                    LaunchedEffect(panelOpen, panelPager.currentPage) {
                        if (panelOpen && panelPager.currentPage == 1) player.musicPlayback?.ensureRelated()
                    }
                    HorizontalPager(panelPager, Modifier.weight(1f).fillMaxWidth().testTag("music-panel-pager"),
                        userScrollEnabled = relatedMenu == null, beyondViewportPageCount = 1) { panelPage ->
                        when (panelPage) {
                            0 -> QueueSheet(
                                items = state.queueItems,
                                currentId = state.queueEntryId,
                                loopMode = state.loopMode,
                                isPlaying = state.isPlaying,
                                onItem = { player.onQueueEntry(it); panelOpen = false },
                                onClear = player::onQueueClear,
                                onRemove = player::onQueueRemove,
                                onLoop = player::cycleMusicRepeat,
                                repeatAll = state.musicRepeatAll,
                                onClose = { panelOpen = false },
                                onMove = player::onQueueMove,
                                owner = state.queueOwner,
                                onDownloadAll = {
                                    DownloadUi.showBatchConfirm(context, DownloadEntries.queueSnapshot(state.queueItems))
                                },
                                onDownloadItem = { entry ->
                                    DownloadEntries.single(entry)?.let { spec -> DownloadEntries.show(context, spec) }
                                },
                                onClearRecommendations = player::onQueueClearRecommendations,
                            )
                            1 -> MusicRelated(
                                music = music,
                                onOpen = { panelOpen = false; onOpen(it) },
                                onMenu = { entry ->
                                    if (relatedEntryMenu != null) relatedMenu = entry
                                    else { panelOpen = false; onMenu(entry) }
                                },
                                onRetry = { player.musicPlayback?.retryRelated() },
                                onMore = { player.musicPlayback?.moreRelated() },
                                onQueueAll = { entries ->
                                    val queueItems = entries.mapNotNull { it.queueItem() }
                                    if (queueItems.isNotEmpty()) {
                                        haptic()
                                        val added = player.onQueueAddAll(queueItems)
                                        rootView.showMessage(
                                            context.getString(
                                                if (added > 0) R.string.queue_item_added else R.string.queue_item_already,
                                            ),
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
            relatedMenu?.let { selected ->
                Dialog(
                    onDismissRequest = { relatedMenu = null },
                    properties = DialogProperties(usePlatformDefaultWidth = false),
                ) {
                    Box(Modifier.fillMaxSize()) {
                        relatedEntryMenu?.invoke(
                            selected,
                            { relatedMenu = null },
                            { relatedMenu = null; panelOpen = false },
                        )
                    }
                }
            }
        }

        var skipLyricsExitAnim by remember(state.videoId) { mutableStateOf(false) }
        LaunchedEffect(lyricsOpen) {
            if (lyricsOpen) {
                skipLyricsExitAnim = false
                player.musicPlayback?.ensureLyrics()
            }
        }
        AnimatedVisibility(
            visible = lyricsOpen,
            enter = if (motionScale > 0f) slideInVertically(tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial)) { it / 4 } +
                fadeIn(tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial)) else fadeIn(tween(0)),
            exit = if (motionScale > 0f && !skipLyricsExitAnim) {
                slideOutVertically(tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial)) { it } +
                    fadeOut(tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial))
            } else {
                fadeOut(tween(0))
            },
        ) {
            MusicLyricsSheet(
                title = displayTitle,
                author = displayAuthor,
                artworkUrl = artworkUrl,
                softBlurredArt = softBlurredArt,
                ambientTop = topBg,
                playPause = PlayerUi.playPauseAction(state),
                canPlay = state.videoId != null && playbackNotice == null,
                videoId = state.videoId.orEmpty(),
                playbackState = music,
                positionMs = player.positionState.value,
                onPlayPause = player::onPlayPause,
                onSeek = player::onSeek,
                onRetry = { player.musicPlayback?.retryLyrics() },
                onTranslate = onTranslateLyrics,
                onClose = { fromDrag ->
                    skipLyricsExitAnim = fromDrag
                    lyricsOpen = false
                },
            )
        }

        if (overflowOpen) {
            PlayerModalSheet(onDismiss = { overflowOpen = false }) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 16.dp),
                ) {
                    MusicOverflowRow(
                        icon = null,
                        iconRes = R.drawable.ic_quality,
                        label = stringResource(R.string.player_info_quality),
                        detail = qualityValueLabel,
                    ) {
                        overflowOpen = false
                        openQuality()
                    }
                    MusicOverflowRow(
                        icon = null,
                        iconRes = R.drawable.ic_playback_speed,
                        label = stringResource(R.string.info_playback_speed),
                        detail = PlayerUi.speedLabel(state.speed),
                    ) {
                        overflowOpen = false
                        speedDialogOpen = true
                    }
                    MusicOverflowRow(
                        icon = AppIcon.Clock,
                        iconRes = null,
                        label = stringResource(R.string.sleep_timer),
                        detail = formatSleepTimerBadge(state),
                    ) {
                        overflowOpen = false
                        sleepTimerDialogOpen = true
                    }
                    if (state.audioTracks.size > 1) {
                        val activeTrack = state.audioTracks.firstOrNull { it.key == state.audioTrackKey }
                        MusicOverflowRow(
                            icon = null,
                            iconRes = R.drawable.ic_track,
                            label = stringResource(R.string.audio_track),
                            detail = activeTrack?.let { audioTrackLabel(it) },
                        ) {
                            overflowOpen = false
                            player.onAudioMenuOpened()
                            audioTrackDialogOpen = true
                        }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = DesignTokens.Border.copy(alpha = 0.4f))
                    itemEntry?.let { entry ->
                        if (entry.videoId != null) {
                            MusicOverflowRow(AppIcon.Mix, null, stringResource(R.string.music_start_radio)) {
                                overflowOpen = false; onRadio(entry)
                            }
                            MusicOverflowRow(AppIcon.PlayNext, null, stringResource(R.string.music_play_next)) {
                                overflowOpen = false; onQueueNext(entry)
                            }
                            MusicOverflowRow(AppIcon.QueueAdd, null, stringResource(R.string.add_to_queue)) {
                                overflowOpen = false; onAddToQueue(entry)
                            }
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = DesignTokens.Border.copy(alpha = 0.4f))
                        MusicOverflowRow(AppIcon.Bookmark, null, stringResource(R.string.save_to_playlist)) {
                            overflowOpen = false; onSave(entry)
                        }
                        entry.album?.id?.let { albumId ->
                            MusicOverflowRow(AppIcon.Music, null, stringResource(R.string.music_go_album)) {
                                overflowOpen = false; onBrowseArtistOrAlbum(MusicRequest(albumId))
                            }
                        }
                        val artistsWithIds = entry.artists.filter { !it.id.isNullOrBlank() }
                        if (artistsWithIds.isNotEmpty()) {
                            artistsWithIds.forEach { artist ->
                                val avatar = artist.id?.let { extras.artistAvatars[it] } ?: extras.channelAvatar
                                MusicOverflowRow(AppIcon.You, null, artist.title, avatarUrl = avatar) {
                                    overflowOpen = false; onBrowseArtistOrAlbum(MusicRequest(artist.id!!))
                                }
                            }
                        } else if (!extras.channelName.isNullOrBlank() && extras.channelId.isNotBlank()) {
                            MusicOverflowRow(AppIcon.You, null, extras.channelName, avatarUrl = extras.channelAvatar) {
                                overflowOpen = false; onBrowseArtistOrAlbum(MusicRequest(extras.channelId))
                            }
                        }
                        entry.commands.filter { it.title.isNotBlank() }.forEach { cmd ->
                            MusicOverflowRow(if (cmd.selected) AppIcon.Check else AppIcon.Bookmark, null, cmd.title) {
                                overflowOpen = false; onCommand(cmd)
                            }
                        }
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = DesignTokens.Border.copy(alpha = 0.4f))
                    }
                    MusicOverflowRow(null, if (state.casting) R.drawable.ic_cast_connected else R.drawable.ic_cast, stringResource(R.string.cast)) {
                        overflowOpen = false; onCast()
                    }
                    MusicOverflowRow(AppIcon.Download, null, stringResource(R.string.download)) {
                        overflowOpen = false; onDownload()
                    }
                    MusicOverflowRow(AppIcon.Share, null, stringResource(R.string.share)) {
                        overflowOpen = false; onShare()
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = DesignTokens.Border.copy(alpha = 0.4f))
                    MusicOverflowRow(AppIcon.Info, null, stringResource(R.string.info)) {
                        overflowOpen = false; infoDialogOpen = true
                    }
                }
            }
        }

        // Quality adjusts audio bitrate (kbps), even in video view.
        if (qualityDialogOpen) {
            val autoAudio = state.audioBitrate.takeIf { it > 0 }?.let {
                "${stringResource(R.string.player_quality_auto)} (${PlayerUi.audioBitrateKbps(it)} kbps)"
            } ?: stringResource(R.string.player_quality_auto)
            val rows = buildList {
                add(OptionRow<Int>(null, autoAudio))
                state.audioQualities.forEach { bps ->
                    val kbps = PlayerUi.audioBitrateKbps(bps)
                    add(OptionRow(bps, "$kbps kbps"))
                }
                if (state.audioQualityLoading) {
                    add(OptionRow(Int.MIN_VALUE, stringResource(R.string.a11y_loading), enabled = false))
                }
            }
            OptionDialog(
                title = stringResource(R.string.player_info_quality),
                rows = rows,
                selected = state.audioQualityBitrate?.takeIf { it in state.audioQualities },
                onPick = { picked ->
                    player.onAudioQuality(picked)
                    qualityDialogOpen = false
                },
                onDismiss = { qualityDialogOpen = false },
            )
        }

        if (speedDialogOpen) {
            OptionDialog(
                title = stringResource(R.string.info_playback_speed),
                rows = PlayerUi.SpeedChoices.map { OptionRow(it, PlayerUi.speedLabel(it)) },
                selected = state.speed,
                onPick = { picked ->
                    picked?.let(player::onSpeed)
                    speedDialogOpen = false
                },
                onDismiss = { speedDialogOpen = false },
            )
        }

        if (audioTrackDialogOpen) {
            OptionDialog(
                title = stringResource(R.string.audio_track),
                rows = state.audioTracks.map { OptionRow(it.key, audioTrackLabel(it)) },
                selected = state.audioTrackKey,
                onPick = { picked ->
                    picked?.let(player::onAudioTrack)
                    audioTrackDialogOpen = false
                },
                onDismiss = { audioTrackDialogOpen = false },
            )
        }

        if (infoDialogOpen) {
            InfoDialog(
                state = state,
                onDismiss = { infoDialogOpen = false },
                onCopyHint = { msg -> rootView.showMessage(msg) },
                diagnosticsFlow = player.diagnosticsState,
            )
        }

        if (sleepTimerDialogOpen) {
            SleepTimerDialog(
                state = state,
                onMinutes = player::onSleepTimerMinutes,
                onExtend = player::onSleepTimerExtend,
                onEndOfTrack = player::onSleepTimerEndOfTrack,
                onCancel = player::onSleepTimerCancel,
                onDismiss = { sleepTimerDialogOpen = false },
            )
        }
        }
    }
}

@Composable
private fun MusicRelated(
    music: MusicPlaybackState,
    onOpen: (MusicEntry) -> Unit,
    onMenu: (MusicEntry) -> Unit,
    onRetry: () -> Unit,
    onMore: () -> Unit,
    onQueueAll: (List<MusicEntry>) -> Unit = {},
) {
    val page = music.related
    val list = rememberLazyListState()
    val nearEnd by remember(list) {
        derivedStateOf {
            val layout = list.layoutInfo
            layout.totalItemsCount > 0 &&
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 3
        }
    }
    LaunchedEffect(nearEnd, page?.next, music.relatedAppending, music.relatedAppendFailed) {
        if (nearEnd && page?.next != null && !music.relatedAppending && !music.relatedAppendFailed) onMore()
    }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
        when {
            music.relatedLoading -> item {
                val brush = rememberShimmerBrush(darkSurface = false)
                Column(
                    Modifier.fillMaxWidth().clearAndSetSemantics {}.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    repeat(6) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SkeletonBox(Modifier.size(48.dp), SkeletonRadius.THUMB, brush)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                SkeletonTextLine(0.74f, 14.dp, SkeletonRadius.SUBTITLE, brush)
                                SkeletonTextLine(0.46f, 12.dp, SkeletonRadius.SUBTITLE, brush)
                            }
                            SkeletonBox(Modifier.width(34.dp).height(12.dp), SkeletonRadius.SUBTITLE, brush)
                        }
                    }
                }
            }
            music.relatedFailed -> item {
                Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                    TextButton(onClick = onRetry) { AppText(stringResource(R.string.retry)) }
                }
            }
            page?.entries.isNullOrEmpty() -> item {
                AppText(
                    stringResource(R.string.music_empty),
                    Modifier.fillMaxWidth().padding(24.dp),
                    color = DesignTokens.Secondary,
                    align = TextAlign.Center,
                )
            }
        }
        page?.sections?.forEach { section ->
            val hasQueueable = section.entries.any { it.videoId != null }
            if (section.title.isNotBlank() || hasQueueable) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (section.title.isNotBlank()) {
                            AppText(
                                section.title,
                                Modifier.weight(1f),
                                size = 18,
                                line = 24,
                                weight = FontWeight.Bold,
                            )
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        if (hasQueueable) {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DesignTokens.Ink.copy(alpha = 0.10f))
                                    .clickable(role = Role.Button) { onQueueAll(section.entries) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                AppIcon(AppIcon.QueueAdd, Modifier.size(16.dp), color = DesignTokens.Ink)
                                AppText(
                                    stringResource(R.string.queue_all),
                                    size = 13,
                                    line = 16,
                                    weight = FontWeight.Medium,
                                    color = DesignTokens.Ink,
                                )
                            }
                        }
                    }
                }
            }
            itemsIndexed(section.entries) { _, entry ->
                MusicRow(entry, { onOpen(entry) }, { onMenu(entry) })
            }
        }
        if (music.relatedAppending || music.relatedAppendFailed) item {
            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                if (music.relatedAppending) LoadingSpinner()
                else TextButton(onClick = onMore) { AppText(stringResource(R.string.retry)) }
            }
        }
    }
}

@Composable
private fun MusicModeToggle(
    isVideo: Boolean,
    selectionFraction: Float = if (isVideo) 1f else 0f,
    onSelect: (Boolean) -> Unit,
) {
    val inkColor = musicInk()
    val secondary = musicSecondary()
    val density = LocalDensity.current
    val fraction = selectionFraction.coerceIn(0f, 1f)
    var songWidthPx by remember { mutableIntStateOf(0) }
    var videoWidthPx by remember { mutableIntStateOf(0) }
    var rowHeightPx by remember { mutableIntStateOf(0) }
    Box(
        Modifier
            .clip(CircleShape)
            .background(inkColor.copy(alpha = 0.10f))
            .padding(3.dp),
    ) {
        if (songWidthPx > 0 && videoWidthPx > 0 && rowHeightPx > 0) {
            val pillX = lerp(0f, songWidthPx.toFloat(), fraction)
            val pillW = lerp(songWidthPx.toFloat(), videoWidthPx.toFloat(), fraction)
            Box(
                Modifier
                    .offset { IntOffset(pillX.roundToInt(), 0) }
                    .size(with(density) { pillW.toDp() }, with(density) { rowHeightPx.toDp() })
                    .clip(CircleShape)
                    .background(inkColor.copy(alpha = 0.22f)),
            )
        }
        Row(
            Modifier.onSizeChanged { rowHeightPx = it.height },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(
                false to R.string.music_song,
                true to R.string.music_video,
            ).forEach { (videoOption, labelRes) ->
                val selected = isVideo == videoOption
                val activeWeight = if (videoOption) fraction else 1f - fraction
                val labelColor = lerp(secondary, inkColor, activeWeight)
                Box(
                    Modifier
                        .onSizeChanged { size ->
                            if (videoOption) videoWidthPx = size.width else songWidthPx = size.width
                        }
                        .clip(CircleShape)
                        .selectable(selected = selected, role = Role.Tab) {
                            if (!selected) onSelect(videoOption)
                        }
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(
                        text = stringResource(labelRes),
                        size = 13,
                        line = 18,
                        weight = if (activeWeight >= 0.5f) FontWeight.SemiBold else FontWeight.Medium,
                        color = labelColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun MusicVotePill(
    rating: VideoRating,
    pendingRating: VideoRating? = null,
    likeLabel: String?,
    dislikeLabel: String?,
    enabled: Boolean,
    onLike: () -> Unit,
    onDislike: () -> Unit,
) {
    val ink = musicInk()
    VotePill(
        rating = rating,
        pendingRating = pendingRating,
        likeLabel = likeLabel,
        dislikeLabel = dislikeLabel,
        enabled = enabled,
        onLike = onLike,
        onDislike = onDislike,
        containerColor = ink.copy(alpha = 0.12f),
        contentColor = ink,
        activeContentColor = ink,
        dividerColor = ink.copy(alpha = 0.20f),
        pillHeight = 38.dp,
        iconSize = 18.dp,
    )
}

@Composable
private fun MusicCoverArtwork(
    artworkUrl: String,
    motionScale: Float,
    secondary: Color,
    onAspectRatio: (Float) -> Unit,
    onFrame: (Bitmap?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val normalized = remember(artworkUrl) {
        if (artworkUrl.startsWith("//")) "https:$artworkUrl" else artworkUrl
    }
    val isRemote = normalized.startsWith("https://") || normalized.startsWith("http://")
    if (!isRemote) {
        LaunchedEffect(normalized) { onFrame(null) }
        AnimatedContent(
            targetState = artworkUrl,
            transitionSpec = {
                if (motionScale > 0f) {
                    (fadeIn(tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial)) +
                        scaleIn(
                            animationSpec = tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial),
                            initialScale = 0.94f,
                        ))
                        .togetherWith(
                            fadeOut(tween(motionDuration(AppMotion.WINDOW_MS, motionScale))) +
                                scaleOut(
                                    animationSpec = tween(motionDuration(AppMotion.WINDOW_MS, motionScale)),
                                    targetScale = 1.03f,
                                ),
                        )
                } else {
                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                }
            },
            label = "music-cover-local-transition",
            modifier = modifier,
        ) { targetUrl ->
            if (targetUrl.isNotBlank()) {
                Artwork(
                    asset = targetUrl,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    onAspectRatio = onAspectRatio,
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    AppIcon(AppIcon.Music, Modifier.size(64.dp), color = secondary)
                }
            }
        }
        return
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val cacheVersion by YoutubeThumbnail.version.collectAsState()
        val maxDim = with(LocalDensity.current) {
            artworkDecodeDimension(maxOf(maxWidth, maxHeight).toPx().toInt().coerceAtLeast(128))
        }
        val sources = remember(normalized, maxDim) {
            artworkSources(normalized, maxDim).distinct()
        }
        fun acceptable(source: String, image: Bitmap): Boolean =
            source == normalized || maxOf(image.width, image.height) > 120
        val cached = remember(normalized, maxDim, cacheVersion) {
            sources.firstNotNullOfOrNull { source ->
                (YoutubeThumbnail.cached(source, maxDim) ?: YoutubeThumbnail.cachedForDisplay(source))
                    ?.takeIf { acceptable(source, it) }
            }
        }
        var loadedCover by remember { mutableStateOf<Pair<String, Bitmap>?>(null) }
        LaunchedEffect(normalized, maxDim, cacheVersion) {
            if (cached != null) {
                loadedCover = normalized to cached
                return@LaunchedEffect
            }
            repeat(3) { attempt ->
                for (source in sources) {
                    val image = YoutubeThumbnail.await(source, maxDim)
                    if (image != null && acceptable(source, image)) {
                        loadedCover = normalized to image
                        return@LaunchedEffect
                    }
                }
                if (attempt == 2) return@LaunchedEffect
                val retryAfter = sources.mapNotNull(YoutubeThumbnail::retryDelayMillis).minOrNull()
                    ?: return@LaunchedEffect
                delay(retryAfter)
            }
        }
        // Keep previous cover visible until the next track's bitmap arrives so crossfade never flashes blank.
        val displayedCover = if (cached != null) normalized to cached else loadedCover
        LaunchedEffect(displayedCover, normalized) {
            onFrame(displayedCover?.takeIf { it.first == normalized }?.second)
        }
        AnimatedContent(
            targetState = displayedCover,
            contentKey = { it?.first },
            transitionSpec = {
                if (motionScale > 0f) {
                    (fadeIn(tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial)) +
                        scaleIn(
                            animationSpec = tween(motionDuration(AppMotion.WINDOW_MS, motionScale), easing = AppMotion.Spatial),
                            initialScale = 0.94f,
                        ))
                        .togetherWith(
                            fadeOut(tween(motionDuration(AppMotion.WINDOW_MS, motionScale))) +
                                scaleOut(
                                    animationSpec = tween(motionDuration(AppMotion.WINDOW_MS, motionScale)),
                                    targetScale = 1.03f,
                                ),
                        )
                } else {
                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                }
            },
            label = "music-cover-crossfade",
            modifier = Modifier.fillMaxSize(),
        ) { entry ->
            val bitmap = entry?.second
            if (bitmap != null) {
                if (bitmap.height > 0) {
                    LaunchedEffect(bitmap) { onAspectRatio(bitmap.width.toFloat() / bitmap.height) }
                }
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    AppIcon(AppIcon.Music, Modifier.size(64.dp), color = secondary)
                }
            }
        }
    }
}

@Composable
private fun MusicActionPill(
    icon: AppIcon,
    label: String,
    onClick: () -> Unit,
) {
    val ink = musicInk()
    val motionScale = LocalMotionScale.current
    val interactions = rememberAppInteractions()
    val pressed by interactions.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && motionScale > 0f) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.56f, stiffness = 560f),
        label = "music-action-pill-press",
    )
    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                }
                .heightIn(min = 38.dp)
                .clip(CircleShape)
                .background(ink.copy(alpha = 0.12f))
                .appStateLayer(interactions, 19.dp)
                .hoverable(interactions)
                .clickable(interactionSource = interactions, indication = null, role = Role.Button, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AppIcon(icon, Modifier.size(18.dp), color = ink)
            AppText(label, size = 13, line = 18, weight = FontWeight.Medium, color = ink, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MusicIconActionPill(
    painter: Int,
    label: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val ink = musicInk()
    val motionScale = LocalMotionScale.current
    val interactions = rememberAppInteractions()
    val pressed by interactions.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && motionScale > 0f) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.56f, stiffness = 560f),
        label = "music-icon-pill-press",
    )
    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                }
                .heightIn(min = 38.dp)
                .clip(CircleShape)
                .background(ink.copy(alpha = 0.12f))
                .appStateLayer(interactions, 19.dp)
                .hoverable(interactions)
                .then(
                    if (onLongClick != null) Modifier.combinedClickable(
                        interactionSource = interactions,
                        indication = null,
                        role = Role.Button,
                        onClick = onClick,
                        onLongClick = onLongClick,
                    ) else Modifier.clickable(
                        interactionSource = interactions,
                        indication = null,
                        role = Role.Button,
                        onClick = onClick,
                    ),
                )
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painter = painterResource(painter),
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(18.dp),
            )
            AppText(label, size = 13, line = 18, weight = FontWeight.Medium, color = ink, maxLines = 1)
        }
    }
}

@Composable
private fun MusicTransportToggleButton(
    icon: AppIcon,
    description: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val ink = musicInk()
    Column(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .toggleable(value = active, role = Role.Checkbox) { onClick() }
            .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        AppIcon(
            icon = icon,
            modifier = Modifier.size(24.dp),
            color = ink.copy(alpha = if (active) 1f else 0.58f),
        )
        Spacer(Modifier.height(3.dp))
        Box(
            Modifier
                .size(4.dp)
                .clip(CircleShape)
                .background(if (active) ink else Color.Transparent),
        )
    }
}

@Composable
private fun BottomSheetTriggerTab(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        AppText(
            text = label.uppercase(),
            size = 12,
            line = 16,
            weight = FontWeight.SemiBold,
            color = musicSecondary(),
            align = TextAlign.Center,
        )
    }
}

@Composable
private fun CurrentMusicProgress(
    entryKey: String?,
    positionMs: State<Long>,
    durationMs: Long,
    playing: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier,
) {
    MusicProgress(entryKey, positionMs.value, durationMs, playing, onSeek, modifier)
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun MusicProgress(
    entryKey: String?,
    positionMs: Long,
    durationMs: Long,
    playing: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var seeking by remember(entryKey) { mutableStateOf<Float?>(null) }
    val sliderFraction = seeking ?: if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val shownPosition = seeking?.let { (it * durationMs).toLong() } ?: positionMs
    val enabled = durationMs > 0
    val ink = musicInk()
    val secondary = musicSecondary()
    val trackColor = ink.copy(alpha = if (enabled) 0.24f else 0.16f)
    val waveColor = ink.copy(alpha = if (enabled) 1f else 0.45f)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val motion = LocalMotionScale.current
    val phase = if (playing && enabled && motion > 0f) {
        rememberInfiniteTransition(label = "music-wave").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(motionDuration(1200, motion).coerceAtLeast(1), easing = LinearEasing)),
            label = "music-wave-phase",
        )
    } else null
    Column(modifier) {
        Slider(
            modifier = Modifier.fillMaxWidth().testTag("music-progress"),
            value = sliderFraction,
            onValueChange = { seeking = it },
            enabled = enabled,
            onValueChangeFinished = {
                seeking?.let { onSeek((it * durationMs).toLong()) }
                seeking = null
            },
            colors = SliderDefaults.colors(
                thumbColor = ink,
                disabledThumbColor = waveColor,
            ),
            track = { state ->
                Canvas(Modifier.fillMaxWidth().height(12.dp).padding(horizontal = 2.dp)) {
                    val center = size.height / 2
                    val end = size.width * state.value.coerceIn(0f, 1f)
                    fun x(distance: Float) = if (rtl) size.width - distance else distance
                    val stroke = 4.dp.toPx()
                    if (end < size.width) {
                        drawLine(trackColor, Offset(x(end), center), Offset(x(size.width), center), stroke, StrokeCap.Round)
                    }
                    if (end > 0f) {
                        val waveLength = 20.dp.toPx()
                        val amplitude = 2.dp.toPx()
                        val path = Path().apply { moveTo(x(0f), center) }
                        val phaseRadians = (phase?.value ?: 0f) * 2.0 * PI
                        val step = 1.dp.toPx()
                        var distance = step
                        while (distance < end) {
                            val taper = (minOf(distance, end - distance) / (waveLength / 4f)).coerceIn(0f, 1f)
                            val wave = sin(distance / waveLength * 2.0 * PI - phaseRadians).toFloat()
                            path.lineTo(x(distance), center + wave * amplitude * taper)
                            distance += step
                        }
                        path.lineTo(x(end), center)
                        drawPath(path, waveColor, style = Stroke(stroke, cap = StrokeCap.Round))
                    }
                }
            },
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            AppText(duration(shownPosition), size = 12, line = 16, color = secondary)
            AppText(duration(durationMs), size = 12, line = 16, color = secondary)
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun MusicLyricsSheet(
    title: String,
    author: String,
    artworkUrl: String,
    softBlurredArt: ImageBitmap?,
    ambientTop: Color,
    playPause: PlayerUi.PlayPauseAction,
    canPlay: Boolean,
    videoId: String,
    playbackState: MusicPlaybackState,
    positionMs: Long,
    onPlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onRetry: () -> Unit,
    onTranslate: (suspend (List<String>) -> List<String>?)?,
    onClose: (fromDrag: Boolean) -> Unit,
) {
    BackHandler { onClose(false) }
    val context = LocalContext.current
    val haptic = rememberHapticAction(HapticsController.Event.SELECTION)
    val holdHaptic = rememberHapticAction(HapticsController.Event.HOLD)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val ink = musicInk()
    val secondary = musicSecondary()
    val ambient = AppAppearance.mode == ThemeMode.Dynamic
    val motion = LocalMotionScale.current
    val pane = stringResource(R.string.music_lyrics)
    val lyrics = playbackState.lyrics
    val listState = rememberLazyListState()
    var viewportHeightPx by remember { mutableIntStateOf(0) }
    var manualScrollUntil by remember { mutableLongStateOf(0L) }
    var draggingLyrics by remember { mutableStateOf(false) }
    var selectedUnsyncedIndex by remember(videoId, lyrics) { mutableIntStateOf(-1) }
    var translating by remember(videoId) { mutableStateOf(false) }
    var showTranslated by remember(videoId) { mutableStateOf(false) }
    var translatedLines by remember(videoId) { mutableStateOf<List<String>?>(null) }

    val syncedLines = lyrics?.lines.orEmpty()
    val unsyncedLines = remember(lyrics) {
        if (lyrics == null || lyrics.lines.isNotEmpty() || lyrics.text.isBlank()) emptyList()
        else lyrics.text.lines()
    }
    val nonBlankSourceLines = remember(syncedLines, unsyncedLines) {
        if (syncedLines.isNotEmpty()) syncedLines.map { it.text }.filter { it.isNotBlank() }
        else unsyncedLines.filter { it.isNotBlank() }
    }
    val syncedTranslations = remember(syncedLines, translatedLines, showTranslated) {
        val t = translatedLines
        if (!showTranslated || t == null || t.size != nonBlankSourceLines.size || nonBlankSourceLines.isEmpty()) null
        else {
            var cursor = 0
            syncedLines.map { line ->
                if (line.text.isBlank()) null else t.getOrNull(cursor++)
            }
        }
    }
    val unsyncedTranslations = remember(unsyncedLines, translatedLines, showTranslated) {
        val t = translatedLines
        if (!showTranslated || t == null || t.size != nonBlankSourceLines.size || nonBlankSourceLines.isEmpty()) null
        else {
            var cursor = 0
            unsyncedLines.map { line ->
                if (line.isBlank()) null else t.getOrNull(cursor++)
            }
        }
    }

    val activeSyncedIndex = remember(syncedLines, positionMs) {
        syncedLines.indexOfLast { positionMs >= it.startMs && (it.endMs == null || positionMs < it.endMs) }
    }

    // Track actual touch drags (so programmatic animateScrollToItem does not trigger pause)
    LaunchedEffect(listState.interactionSource) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> draggingLyrics = true
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    manualScrollUntil = SystemClock.uptimeMillis() + 4_000L
                    draggingLyrics = false
                }
                else -> Unit
            }
        }
    }

    LaunchedEffect(activeSyncedIndex, showTranslated, syncedLines.size, viewportHeightPx, draggingLyrics, manualScrollUntil) {
        if (activeSyncedIndex < 0 || draggingLyrics) return@LaunchedEffect
        delay((manualScrollUntil - SystemClock.uptimeMillis()).coerceAtLeast(0))
        snapshotFlow { listState.isScrollInProgress }.first { !it }
        val offset = -(viewportHeightPx / 3).coerceAtLeast(0)
        if (motion > 0f) listState.animateScrollToItem(activeSyncedIndex, scrollOffset = offset)
        else listState.scrollToItem(activeSyncedIndex, scrollOffset = offset)
    }

    val dragDismissThreshold = with(density) { 72.dp.toPx() }
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val sheetDragY = remember { Animatable(0f) }
    var topTrackBarHeightPx by remember { mutableIntStateOf(0) }
    var headerHeightPx by remember { mutableIntStateOf(0) }
    var dismissingSheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        sheetDragY.snapTo(0f)
        dismissingSheet = false
    }

    fun copyLine(text: String) {
        if (text.isBlank()) return
        holdHaptic()
        val quote = buildString {
            append("\u201C").append(text.trim()).append("\u201D")
            if (title.isNotBlank()) {
                append(" \u2014 ").append(title)
                if (author.isNotBlank()) append(" (").append(author).append(")")
            }
        }
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("lyrics", quote))
        context.showMessage(context.getString(R.string.music_lyric_copied))
    }

    val ambientState = LocalMusicAmbient.current
    val backdropColor = if (ambient) ambientState.bottomBg else DesignTokens.Background
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .semantics { paneTitle = pane }
            .pointerInput(listState, topTrackBarHeightPx, headerHeightPx, dragDismissThreshold, touchSlop, motion) {
                val sheetHeight = size.height.toFloat()
                awaitPointerEventScope {
                    while (true) {
                        val firstEvent = awaitPointerEvent(PointerEventPass.Initial)
                        val down = firstEvent.changes.firstOrNull { it.pressed && !it.previousPressed } ?: continue
                        if (dismissingSheet) continue
                        val pointerId = down.id
                        val startPos = down.position
                        var lastPos = startPos
                        var totalDx = 0f
                        var totalDy = 0f
                        var draggingSheet = false
                        var dragOffset = sheetDragY.value
                        val tracker = VelocityTracker().apply {
                            addPosition(down.uptimeMillis, startPos)
                        }
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) {
                                if (draggingSheet) {
                                    change.consume()
                                    val velocityY = tracker.calculateVelocity().y
                                    val finalOffset = dragOffset
                                    scope.launch {
                                        val shouldDismiss = finalOffset > dragDismissThreshold ||
                                            (finalOffset > 0f && velocityY > 1200f)
                                        if (shouldDismiss) {
                                            dismissingSheet = true
                                            if (motion > 0f && sheetHeight > 0f) {
                                                sheetDragY.animateTo(
                                                    sheetHeight,
                                                    tween(motionDuration(180, motion), easing = FastOutSlowInEasing),
                                                )
                                            }
                                            onClose(true)
                                        } else {
                                            sheetDragY.animateTo(
                                                0f,
                                                spring(stiffness = Spring.StiffnessMediumLow),
                                            )
                                        }
                                    }
                                }
                                break
                            }
                            val delta = change.position - lastPos
                            lastPos = change.position
                            tracker.addPosition(change.uptimeMillis, change.position)
                            if (!draggingSheet) {
                                totalDx += delta.x
                                totalDy += delta.y
                                val combinedHeader = (topTrackBarHeightPx + headerHeightPx).toFloat()
                                    .takeIf { it > 0f } ?: with(density) { 140.dp.toPx() }
                                val inHeader = startPos.y <= combinedHeader
                                val atTop = !listState.canScrollBackward
                                if (totalDy > touchSlop && abs(totalDy) > abs(totalDx) && (inHeader || atTop)) {
                                    draggingSheet = true
                                    dragOffset = sheetDragY.value
                                    change.consume()
                                }
                            } else {
                                change.consume()
                                dragOffset = (dragOffset + delta.y).coerceAtLeast(0f)
                                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                    sheetDragY.snapTo(dragOffset)
                                }
                            }
                        }
                    }
                }
            },
    ) {
        val totalHeightPx = with(density) { maxHeight.toPx() }
        val dragFraction = if (totalHeightPx > 0f) (sheetDragY.value / totalHeightPx).coerceIn(0f, 1f) else 0f
        Box(
            Modifier
                .fillMaxSize()
                .background(backdropColor.copy(alpha = (1f - dragFraction).coerceIn(0f, 1f))),
        )
        Column(
            Modifier
                .fillMaxSize()
                .graphicsLayer { translationY = sheetDragY.value.coerceAtLeast(0f) },
        ) {
            // Top mini track bar moves together with the Lyrics sheet to prevent split voids.
            Row(
                Modifier
                    .fillMaxWidth()
                    .onSizeChanged { topTrackBarHeightPx = it.height }
                    .background(ambientTop.copy(alpha = 0.88f))
                    .clickable(role = Role.Button) { onClose(false) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(ink.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (artworkUrl.isNotBlank()) {
                        Artwork(artworkUrl, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        AppIcon(AppIcon.Music, Modifier.size(20.dp), color = secondary)
                    }
                }
                Column(Modifier.weight(1f)) {
                    AppText(title, size = 15, line = 20, weight = FontWeight.SemiBold, maxLines = 1, color = ink)
                    if (author.isNotBlank()) {
                        AppText(author, size = 13, line = 18, maxLines = 1, color = secondary)
                    }
                }
                IconButton(
                    onClick = { haptic(); onPlayPause() },
                    enabled = canPlay,
                    modifier = Modifier.size(48.dp),
                ) {
                    if (playPause == PlayerUi.PlayPauseAction.Loading) {
                        CircularProgressIndicator(Modifier.size(24.dp).appDescription(playPause.label), color = ink, strokeWidth = 2.dp)
                    } else {
                        Icon(painterResource(playPause.playerIcon), stringResource(playPause.label), tint = ink, modifier = Modifier.size(24.dp))
                    }
                }
            }

            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .background(if (ambient) Color(0xFF1A1E26) else DesignTokens.Panel),
            ) {
                if (ambient && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && artworkUrl.isNotBlank()) {
                    Artwork(
                        asset = artworkUrl,
                        modifier = Modifier.fillMaxSize().blur(42.dp),
                        contentScale = ContentScale.Crop,
                    )
                } else if (ambient && softBlurredArt != null) {
                    Image(
                        bitmap = softBlurredArt,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                if (ambient) Box(Modifier.fillMaxSize().background(Color(0xB80E1117)))

                Column(Modifier.fillMaxSize()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .onSizeChanged { headerHeightPx = it.height },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Spacer(Modifier.height(10.dp))
                        Box(
                            Modifier
                                .size(width = 36.dp, height = 4.dp)
                                .clip(CircleShape)
                                .background(ink.copy(alpha = 0.35f)),
                        )
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppText(
                                text = stringResource(R.string.music_lyrics),
                                modifier = Modifier.weight(1f),
                                size = 20,
                                line = 26,
                                weight = FontWeight.Bold,
                                color = ink,
                            )
                            AppIconButton(
                                icon = AppIcon.Close,
                                description = stringResource(R.string.close),
                                color = ink,
                                onClick = { onClose(false) },
                            )
                        }
                        HorizontalDivider(color = ink.copy(alpha = 0.08f))
                    }

                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .onSizeChanged { viewportHeightPx = it.height }
                                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                .drawWithContent {
                                    drawContent()
                                    drawRect(
                                        brush = Brush.verticalGradient(
                                            0f to Color.Transparent,
                                            0.08f to Color.Black,
                                            0.88f to Color.Black,
                                            1f to Color.Transparent,
                                        ),
                                        blendMode = BlendMode.DstIn,
                                    )
                                },
                            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 128.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        when {
                            playbackState.lyricsLoading -> item {
                                val darkBg = ambient || isSystemInDarkTheme()
                                val brush = rememberShimmerBrush(darkSurface = darkBg)
                                val lineWidths = remember { listOf(0.82f, 0.64f, 0.9f, 0.52f, 0.86f, 0.7f, 0.78f, 0.48f) }
                                Column(
                                    Modifier.fillMaxWidth().clearAndSetSemantics {}.padding(vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(20.dp),
                                ) {
                                    lineWidths.forEach { frac ->
                                        SkeletonTextLine(frac, 22.dp, SkeletonRadius.TITLE, brush)
                                    }
                                }
                            }
                            playbackState.lyricsFailed -> item {
                                Column(
                                    Modifier.fillMaxWidth().padding(vertical = 32.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    AppText(
                                        stringResource(R.string.music_lyrics_unavailable),
                                        color = ink.copy(alpha = 0.72f),
                                        align = TextAlign.Center,
                                    )
                                    TextButton(onClick = onRetry) {
                                        AppText(stringResource(R.string.retry), weight = FontWeight.Medium, color = ink)
                                    }
                                }
                            }
                            lyrics == null || (syncedLines.isEmpty() && lyrics.text.isBlank()) -> item {
                                Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                                    AppText(
                                        stringResource(R.string.music_lyrics_unavailable),
                                        color = ink.copy(alpha = 0.65f),
                                        align = TextAlign.Center,
                                    )
                                }
                            }
                            syncedLines.isNotEmpty() -> itemsIndexed(syncedLines) { index, line ->
                                val isActive = index == activeSyncedIndex
                                val lineColor by animateColorAsState(
                                    targetValue = if (isActive) ink else ink.copy(alpha = 0.42f),
                                    animationSpec = tween(motionDuration(180, motion)),
                                    label = "lyric-line-color",
                                )
                                val translated = syncedTranslations?.getOrNull(index)
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .combinedClickable(
                                            onClick = {
                                                haptic()
                                                manualScrollUntil = 0L
                                                onSeek(line.startMs)
                                            },
                                            onLongClick = {
                                                copyLine(translated?.takeIf { it.isNotBlank() } ?: line.text)
                                            },
                                        )
                                        .padding(vertical = 2.dp),
                                ) {
                                    AppText(
                                        text = translated?.takeIf { it.isNotBlank() } ?: line.text,
                                        size = 22,
                                        line = 30,
                                        weight = FontWeight.Bold,
                                        color = lineColor,
                                    )
                                    if (!translated.isNullOrBlank() && line.text.isNotBlank()) {
                                        Spacer(Modifier.height(4.dp))
                                        AppText(
                                            text = line.text,
                                            size = 14,
                                            line = 20,
                                            color = lineColor.copy(alpha = 0.72f),
                                        )
                                    }
                                }
                            }
                            else -> itemsIndexed(unsyncedLines) { index, lineText ->
                                if (lineText.isBlank()) {
                                    Spacer(Modifier.height(6.dp))
                                } else {
                                    val focused = selectedUnsyncedIndex == index
                                    val lineColor by animateColorAsState(
                                        targetValue = if (focused || selectedUnsyncedIndex == -1) ink else ink.copy(alpha = 0.56f),
                                        animationSpec = tween(motionDuration(160, motion)),
                                        label = "unsynced-lyric-color",
                                    )
                                    val translated = unsyncedTranslations?.getOrNull(index)
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .combinedClickable(
                                                onClick = {
                                                    haptic()
                                                    selectedUnsyncedIndex = if (focused) -1 else index
                                                    if (!focused) scope.launch {
                                                        val offset = -(viewportHeightPx / 3).coerceAtLeast(0)
                                                        listState.animateScrollToItem(index, scrollOffset = offset)
                                                    }
                                                },
                                                onLongClick = {
                                                    copyLine(translated?.takeIf { it.isNotBlank() } ?: lineText)
                                                },
                                            )
                                            .padding(vertical = 2.dp),
                                    ) {
                                        AppText(
                                            text = translated?.takeIf { it.isNotBlank() } ?: lineText,
                                            size = 21,
                                            line = 30,
                                            weight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
                                            color = lineColor,
                                        )
                                        if (!translated.isNullOrBlank()) {
                                            Spacer(Modifier.height(4.dp))
                                            AppText(
                                                text = lineText,
                                                size = 14,
                                                line = 20,
                                                color = lineColor.copy(alpha = 0.72f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        lyrics?.source?.takeIf { it.isNotBlank() }?.let { source ->
                            item {
                                AppText(
                                    source,
                                    Modifier.padding(top = 8.dp),
                                    size = 12,
                                    line = 18,
                                    color = ink.copy(alpha = 0.50f),
                                )
                            }
                        }
                    }

                    val showSyncPill by remember(syncedLines, activeSyncedIndex, playbackState.lyricsLoading) {
                        derivedStateOf {
                            !playbackState.lyricsLoading &&
                                syncedLines.isNotEmpty() &&
                                activeSyncedIndex >= 0 &&
                                listState.layoutInfo.visibleItemsInfo.none { it.index == activeSyncedIndex }
                        }
                    }

                    Column(
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AnimatedVisibility(
                            visible = showSyncPill,
                            enter = fadeIn(),
                            exit = fadeOut(),
                        ) {
                            Row(
                                Modifier
                                    .height(40.dp)
                                    .clip(CircleShape)
                                    .background(if (ambient) ambientState.surfaceHigh.copy(alpha = 0.94f) else DesignTokens.Surface)
                                    .border(1.dp, ink.copy(alpha = 0.16f), CircleShape)
                                    .clickable(role = Role.Button) {
                                        haptic()
                                        manualScrollUntil = 0L
                                        scope.launch {
                                            val offset = -(viewportHeightPx / 3).coerceAtLeast(0)
                                            if (motion > 0f) listState.animateScrollToItem(activeSyncedIndex, scrollOffset = offset)
                                            else listState.scrollToItem(activeSyncedIndex, scrollOffset = offset)
                                        }
                                    }
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AppIcon(AppIcon.Lyrics, Modifier.size(16.dp), color = ink)
                                AppText(
                                    text = stringResource(R.string.music_lyrics_jump_current),
                                    size = 13,
                                    line = 18,
                                    weight = FontWeight.Medium,
                                    color = ink,
                                )
                            }
                        }

                        if (onTranslate != null && nonBlankSourceLines.isNotEmpty() && !playbackState.lyricsLoading) {
                            Row(
                                Modifier
                                    .height(42.dp)
                                    .clip(CircleShape)
                                    .background(if (ambient) ambientState.surfaceHigh.copy(alpha = 0.94f) else DesignTokens.Surface)
                                    .border(1.dp, ink.copy(alpha = 0.16f), CircleShape)
                                    .clickable(enabled = !translating, role = Role.Button) {
                                        haptic()
                                        if (showTranslated) {
                                            showTranslated = false
                                        } else if (translatedLines != null) {
                                            showTranslated = true
                                        } else {
                                            translating = true
                                            scope.launch {
                                                val result = try {
                                                    onTranslate(nonBlankSourceLines)
                                                } finally {
                                                    translating = false
                                                }
                                                if (!result.isNullOrEmpty()) {
                                                    translatedLines = result
                                                    showTranslated = true
                                                }
                                            }
                                        }
                                    }
                                    .padding(horizontal = 18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (translating) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        color = ink,
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    AppIcon(AppIcon.Translate, Modifier.size(18.dp), color = ink)
                                }
                                AppText(
                                    text = stringResource(
                                        if (showTranslated) R.string.comment_translation_original
                                        else R.string.comment_translation_translate,
                                    ),
                                    size = 14,
                                    line = 20,
                                    weight = FontWeight.Medium,
                                    color = ink,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun MusicOverflowRow(
    icon: AppIcon?,
    iconRes: Int?,
    label: String,
    detail: String? = null,
    avatarUrl: String? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when {
            !avatarUrl.isNullOrBlank() -> Box(Modifier.size(28.dp).clip(CircleShape)) {
                Artwork(
                    avatarUrl,
                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                    shape = CircleShape,
                )
            }
            icon != null -> AppIcon(icon, Modifier.size(24.dp), color = DesignTokens.Ink)
            iconRes != null -> Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = DesignTokens.Ink,
                modifier = Modifier.size(24.dp),
            )
            else -> Spacer(Modifier.size(24.dp))
        }
        AppText(
            text = label,
            modifier = Modifier.weight(1f),
            size = 15,
            line = 22,
            color = DesignTokens.Ink,
            maxLines = 1,
        )
        if (!detail.isNullOrBlank()) {
            AppText(
                text = detail,
                size = 13,
                line = 18,
                color = DesignTokens.Secondary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun musicInk(): Color =
    if (AppAppearance.mode == ThemeMode.Dynamic) Color.White else DesignTokens.Ink

@Composable
private fun musicSecondary(): Color =
    if (AppAppearance.mode == ThemeMode.Dynamic) Color.White.copy(alpha = 0.72f) else DesignTokens.Secondary

@Composable
fun MusicAudioMiniPlayer(
    player: PlayerViewModel,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by player.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val miniHandle = LocalMiniPlayerHandle.current
    var queueOpen by rememberSaveable { mutableStateOf(false) }
    val music = player.musicPlayback?.state?.collectAsStateWithLifecycle()?.value
    val artworkUrl = music?.item?.takeIf { it.videoId == state.videoId }?.thumbnailUrl?.takeIf(String::isNotBlank)
        ?: state.artwork?.takeIf { it.isNotBlank() } ?: state.videoId?.let(VideoId::thumbnailUrl).orEmpty()
    val retainedCover = WatchTransition.musicCover(state.videoId, artworkUrl)

    Box(modifier.background(Color(0xFF141418))) {
        if (retainedCover != null) {
            Image(retainedCover.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else if (artworkUrl.isNotBlank()) {
            Artwork(
                asset = artworkUrl,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    AppIcon(AppIcon.Music, color = Color.White.copy(alpha = 0.85f))
                }
            }
        }
        MiniPlayerProgressBar(
            positionState = player.positionState,
            durationMs = state.durationMs,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .height(2.dp),
        )
        MiniPlayerChrome(
            state = state,
            onPlayPause = player::onPlayPause,
            onPrevious = player::onPrevious,
            onNext = player::onNext,
            onClose = { miniHandle?.dismiss?.invoke() ?: player.onMiniClose() },
            onRestore = onRestore,
            onQueue = { queueOpen = true },
            modifier = Modifier.fillMaxSize(),
        )
    }
    if (queueOpen) {
        PlayerModalSheet(onDismiss = { queueOpen = false }) {
            QueueSheet(
                items = state.queueItems,
                currentId = state.queueEntryId,
                loopMode = state.loopMode,
                isPlaying = state.isPlaying,
                onItem = { player.onQueueEntry(it); queueOpen = false },
                onClear = player::onQueueClear,
                onRemove = player::onQueueRemove,
                onLoop = if (state.isMusicPlayer) player::cycleMusicRepeat else null,
                repeatAll = state.musicRepeatAll,
                onClose = { queueOpen = false },
                onMove = player::onQueueMove,
                owner = state.queueOwner,
                onDownloadAll = {
                    DownloadUi.showBatchConfirm(context, DownloadEntries.queueSnapshot(state.queueItems))
                },
                onDownloadItem = { entry ->
                    DownloadEntries.single(entry)?.let { DownloadEntries.show(context, it) }
                },
                title = stringResource(R.string.queue),
                onClearRecommendations = player::onQueueClearRecommendations,
            )
        }
    }
}

@Composable
private fun MiniPlayerProgressBar(
    positionState: State<Long>,
    durationMs: Long,
    modifier: Modifier = Modifier,
) {
    if (durationMs <= 0L) return
    val accent = if (AppAppearance.mode == ThemeMode.Dynamic) MaterialTheme.colorScheme.primary else Color.White
    Canvas(modifier) {
        val progress = (positionState.value.toFloat() / durationMs).coerceIn(0f, 1f)
        drawRect(Color.White.copy(alpha = 0.22f))
        if (progress > 0f) {
            drawRect(
                color = accent.copy(alpha = 0.92f),
                size = size.copy(width = size.width * progress),
            )
        }
    }
}

fun QueueItem.entry() = MusicEntry(music?.kind ?: MusicKind.VIDEO, title, videoId,
    artists = music?.artists.orEmpty(), album = music?.album, artwork = thumbnailUrl.orEmpty(),
    subtitle = author.orEmpty(), entryId = entryId, musicContext = music != null)

private fun duration(ms: Long): String = (ms.coerceAtLeast(0) / 1000).let { "%d:%02d".format(it / 60, it % 60) }
