package com.hhst.youtubelite.ui

import android.R as AndroidR
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets as PlatformWindowInsets
import android.widget.FrameLayout
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.hhst.youtubelite.BuildConfig
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.extractor.Extractor
import com.hhst.youtubelite.music.domain.MusicKind
import com.hhst.youtubelite.music.presentation.MusicAudioMiniPlayer
import com.hhst.youtubelite.navigation.WatchTransition
import com.hhst.youtubelite.player.PlaybackSession
import com.hhst.youtubelite.player.surface.MiniPlayerLayout
import com.hhst.youtubelite.player.surface.MiniPlayerStore
import com.hhst.youtubelite.player.surface.MiniPlayerWindow
import com.hhst.youtubelite.shorts.data.ShortsMediaPreloader
import com.hhst.youtubelite.ui.design.FloatingWindowInsetsHost
import com.hhst.youtubelite.ui.theme.AppTheme
import com.hhst.youtubelite.watch.presentation.WatchPlayer
import org.koin.compose.koinInject
import org.koin.core.context.GlobalContext
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp

abstract class ContentActivity : NativeActivity(), FloatingWindowInsetsHost {
    private var keywordRevision = KeywordFilters.state.value.revision
    private var keywordRefreshPending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            KeywordFilters.state.collect {
                if (it.revision != keywordRevision) cancelContentWarmups()
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) refreshKeywordPolicy()
            }
        }
    }

    private fun refreshKeywordPolicy(): Boolean {
        if (keywordRefreshPending) return true
        val revision = KeywordFilters.state.value.revision
        if (revision == keywordRevision || isFinishing || isDestroyed) return false
        keywordRevision = revision
        keywordRefreshPending = true
        // Retire retained rows and their requests before a back-stack page can draw again.
        window.decorView.visibility = View.INVISIBLE
        cancelContentWarmups()
        viewModelStore.clear()
        recreate()
        return true
    }

    private fun cancelContentWarmups() {
        GlobalContext.getOrNull()?.let { koin ->
            koin.getOrNull<ShortsMediaPreloader>()?.cancel()
            koin.getOrNull<Extractor>()?.cancelPreparation()
        }
    }

    private val navigationBars = mutableStateMapOf<Any, Float>()
    private val appBars = mutableStateMapOf<Any, Float>()

    override fun updateNavigationBar(owner: Any, topInWindow: Float?) {
        if (topInWindow == null) navigationBars.remove(owner) else navigationBars[owner] = topInWindow
    }

    override fun updateAppBar(owner: Any, bottomInWindow: Float?) {
        if (bottomInWindow == null) appBars.remove(owner) else appBars[owner] = bottomInWindow
    }

    override fun floatingWindowBounds(): Rect? {
        val decor = window.decorView
        if (decor.width <= 0 || decor.height <= 0) return null
        val insets = ViewCompat.getRootWindowInsets(decor)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime(),
        )
        val top = maxOf(insets?.top?.toFloat() ?: 0f, appBars.values.maxOrNull() ?: 0f)
        val safeBottom = decor.height - (insets?.bottom ?: 0)
        val bottom = minOf(safeBottom.toFloat(), navigationBars.values.minOrNull() ?: safeBottom.toFloat())
        return Rect((insets?.left ?: 0).toFloat(), top,
            (decor.width - (insets?.right ?: 0)).toFloat(), bottom).takeIf { it.width > 0f && it.height > 0f }
    }

    private var miniWindowReady = false
    private var miniEntryBounds by mutableStateOf<Rect?>(null)
    private var miniEntryVersion by mutableIntStateOf(0)
    private var miniPreDraw: ViewTreeObserver.OnPreDrawListener? = null
    private var miniComposition: ComposeView? = null
    private var miniHostFocused by mutableStateOf(false)
    private var resumedDuringMiniRestore = false

    override fun onStart() {
        val installMini = !ContentRepositories.fixtures(intent) || playbackTest()
        // Publish the handoff before retained lifecycle collectors can create the mini.
        if (installMini) {
            miniWindowReady = false
            miniEntryBounds = WatchTransition.takeMiniEntryBounds()
            if (miniEntryBounds != null) miniEntryVersion++
        }
        super.onStart()
        if (refreshKeywordPolicy()) return
        if (!installMini) return
        awaitMiniWindow()
    }

    private fun awaitMiniWindow() {
        val decor = window.decorView
        miniPreDraw?.let { decor.viewTreeObserver.removeOnPreDrawListener(it) }
        val deadline = SystemClock.uptimeMillis() + 500
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val state = PlaybackSession.player.value?.uiState?.value
                val ready = state?.visible != true || !state.mini || miniWindowReady ||
                    SystemClock.uptimeMillis() >= deadline
                if (ready) {
                    decor.viewTreeObserver.removeOnPreDrawListener(this)
                    if (miniPreDraw === this) miniPreDraw = null
                } else {
                    // A retained Compose host can defer layout until dispatchDraw, which this gate is withholding.
                    miniComposition?.getChildAt(0)?.requestLayout()
                    decor.postInvalidateOnAnimation()
                }
                return ready
            }
        }
        miniPreDraw = listener
        decor.viewTreeObserver.addOnPreDrawListener(listener)
    }

    override fun onStop() {
        miniPreDraw?.let { window.decorView.viewTreeObserver.removeOnPreDrawListener(it) }
        miniPreDraw = null
        super.onStop()
        WatchTransition.clearMiniRestore(this)
        resumedDuringMiniRestore = false
    }

    override fun onDestroy() {
        WatchTransition.clearMiniRestore(this)
        super.onDestroy()
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        if (ContentRepositories.fixtures(intent) && !playbackTest()) return
        val overlay = object : FrameLayout(this) {
            private val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG)
            private val blackPaint = Paint().apply { color = Color.BLACK }
            private val clip = Path()
            private val position = IntArray(2)

            override fun dispatchApplyWindowInsets(insets: PlatformWindowInsets): PlatformWindowInsets {
                // Both compositions share a window: measure the floating host from the window's insets
                // before layout, independently of Compose consumption.
                val rootInsets = ViewCompat.getRootWindowInsets(window.decorView)
                    ?: WindowInsetsCompat.toWindowInsetsCompat(insets, this)
                val safe = rootInsets.getInsets(WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
                setPadding(safe.left, safe.top, safe.right, safe.bottom)
                return super.dispatchApplyWindowInsets(insets)
            }

            override fun dispatchDraw(canvas: Canvas) {
                // Omit the mini from browse snapshots without changing view visibility:
                // hiding a SurfaceView destroys its video output.
                if (WatchTransition.capturingBackdrop) {
                    // Snapshot drawing omits this host; rebuild its display list for the next screen frame.
                    invalidate()
                    return
                }
                super.dispatchDraw(canvas)
                val cover = WatchTransition.miniRestoreFrame(this@ContentActivity) ?: return
                val state = PlaybackSession.player.value?.uiState?.value
                if (state?.visible != true || state.videoId != cover.frame.videoId || PlaybackSession.inPip.value) return
                // openVideo leaves mini mode before the new window is drawn; paint its last picture
                // without retaining a decoder.
                getLocationInWindow(position)
                val saved = canvas.save()
                canvas.translate(-position[0].toFloat(), -position[1].toFloat())
                val bounds = cover.bounds.run { RectF(left, top, right, bottom) }
                val radius = MiniPlayerLayout.CORNER_DP * resources.displayMetrics.density
                clip.reset()
                clip.addRoundRect(bounds, radius, radius, Path.Direction.CW)
                canvas.clipPath(clip)
                canvas.drawRect(bounds, blackPaint)
                val video = cover.videoBounds.run { RectF(left, top, right, bottom) }
                canvas.drawBitmap(cover.frame.image, null, video, picturePaint)
                canvas.restoreToCount(saved)
            }
        }
        overlay.setViewTreeLifecycleOwner(this)
        overlay.setViewTreeViewModelStoreOwner(this)
        overlay.setViewTreeSavedStateRegistryOwner(this)
        overlay.addView(ComposeView(this).apply {
            miniComposition = this
            consumeWindowInsets = false
            setContent {
                var started by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
                DisposableEffect(lifecycle) {
                    val observer = LifecycleEventObserver { _, _ -> started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
                    lifecycle.addObserver(observer)
                    onDispose { lifecycle.removeObserver(observer) }
                }
                val player by PlaybackSession.player.collectAsStateWithLifecycle()
                val pip by PlaybackSession.inPip.collectAsStateWithLifecycle()
                if (started) player?.let { vm ->
                    val state by vm.uiState.collectAsStateWithLifecycle()
                    val cover = WatchTransition.miniRestoreFrame(this@ContentActivity)
                    val previousCover = remember {
                        arrayOf<WatchTransition.MiniRestoreFrame?>(null)
                    }
                    SideEffect {
                        if (cover != null && (!state.visible || state.videoId != cover.frame.videoId || pip))
                            WatchTransition.clearMiniRestore(this@ContentActivity)
                        // This picture is on the native overlay's display list; Compose invalidation alone cannot redraw it.
                        if (cover != null || previousCover[0] != null)
                            (miniComposition?.parent as? View)?.invalidate()
                        previousCover[0] = cover
                    }
                    // Keep the outgoing mini's display list until this window stops; the target
                    // leaves mini mode before its first frame is submitted.
                    val restoringThisMini = cover != null && cover.frame.videoId == state.videoId
                    if (state.visible && (state.mini || restoringThisMini) && !pip) {
                        val store: MiniPlayerStore = koinInject()
                        AppTheme {
                            val density = LocalDensity.current.density
                            var safeBounds by remember { mutableStateOf(Rect.Zero) }
                            Box(Modifier.fillMaxSize()) {
                                BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { safeBounds = it.boundsInWindow() }) {
                                    val navigationTop = navigationBars.values.minOrNull() ?: safeBounds.bottom
                                    val bottomInset = ((safeBounds.bottom - navigationTop).coerceAtLeast(0f) / density).roundToInt()
                                    val appBarBottom = appBars.values.maxOrNull() ?: safeBounds.top
                                    val topInset = ((appBarBottom - safeBounds.top).coerceAtLeast(0f) / density).roundToInt()
                                    val width = maxWidth.value.toInt()
                                    val isAudioMusic = state.isMusicPlayer && !state.musicVideoView
                                    // Song artwork is cropped square on the Music page; neither a thumbnail
                                    // bitmap nor a previous video dock owns its shape.
                                    val ratio = if (isAudioMusic) 1f else MiniPlayerLayout.DEFAULT_ASPECT_RATIO
                                    MiniPlayerWindow(width, bottomInset, store, state.controlsVisible,
                                        vm::onToggleControls, onDismiss = vm::onMiniClose,
                                        topInsetDp = topInset,
                                        aspectRatio = ratio,
                                        availableHeightDp = maxHeight.value.toInt() - topInset - bottomInset -
                                            2 * MiniPlayerLayout.outerMarginDp(width),
                                        initialBounds = WatchTransition.miniBounds,
                                        animateFromBounds = miniEntryBounds,
                                        entryAnimationReady = miniHostFocused,
                                        entryKey = miniEntryVersion,
                                         onEntryProgress = { progress ->
                                             if (progress >= 1f) miniEntryBounds = null
                                         },
                                        onReadyForDisplay = {
                                            miniWindowReady = true
                                            WatchTransition.onMiniReady(this@ContentActivity)
                                            if (resumedDuringMiniRestore) {
                                                WatchTransition.clearMiniRestore(this@ContentActivity)
                                                resumedDuringMiniRestore = false
                                            }
                                        }) {
                                        if (isAudioMusic) {
                                            MusicAudioMiniPlayer(
                                                player = vm,
                                                onRestore = vm::onMiniRestore,
                                                modifier = Modifier.fillMaxSize().testTag("music-mini"),
                                            )
                                        } else {
                                            WatchPlayer(
                                                modifier = if (state.isMusicPlayer) Modifier.fillMaxSize().testTag("music-mini") else Modifier.fillMaxSize(),
                                                onBack = vm::onMiniRestore,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        findViewById<ViewGroup>(AndroidR.id.content).addView(overlay,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        ViewCompat.requestApplyInsets(overlay)
    }

    private fun playbackTest() = BuildConfig.DEBUG && intent.getBooleanExtra("playback_test", false)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        miniHostFocused = hasFocus
    }

    override fun onResume() {
        if (refreshKeywordPolicy()) {
            super.onResume()
            return
        }
        // A quick Back can resume browse before it ever stops, so there is no onStart for this handoff.
        if (!ContentRepositories.fixtures(intent) || playbackTest()) {
            // A cancelled entrance can return before this source stops; keep the static
            // picture until the returning mini is laid out.
            WatchTransition.miniRestoreFrame(this)?.let { cover ->
                val player = PlaybackSession.player.value
                val originalSurface = cover.frame.source.get()
                if (player?.uiState?.value?.mini == true && originalSurface != null && player.hasRenderedFrame(originalSurface)) {
                    // Target cancelled before taking playback; the original mini already has its
                    // live picture underneath.
                    WatchTransition.clearMiniRestore(this)
                } else {
                    resumedDuringMiniRestore = true
                    miniWindowReady = false
                    awaitMiniWindow()
                }
            }
            val pendingEntryBounds = WatchTransition.takeMiniEntryBounds()
            if (pendingEntryBounds != null) {
                miniWindowReady = false
                miniEntryBounds = pendingEntryBounds
                miniEntryVersion++
                awaitMiniWindow()
            }
        }
        super.onResume()
        WatchTransition.browseResumed(this)
        if (!ContentRepositories.fixtures(intent) || playbackTest()) {
            // Entering PiP can itself resume browse; the pinned activity still owns playback until it exits PiP.
            if (!PlaybackSession.inPip.value) PlaybackSession.player.value?.onBrowseOpened()
        }
    }
}
