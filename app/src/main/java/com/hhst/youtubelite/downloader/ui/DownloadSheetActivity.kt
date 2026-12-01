package com.hhst.youtubelite.downloader.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.hhst.youtubelite.App
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.PipAutoEnter
import com.hhst.youtubelite.downloader.core.EnqueueResult
import com.hhst.youtubelite.ui.NavigationTransitions
import com.hhst.youtubelite.ui.components.LocalSheetPlayerBottomFraction
import com.hhst.youtubelite.ui.components.watchSheetHost
import com.hhst.youtubelite.ui.theme.AppTheme
import org.koin.androidx.compose.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
class DownloadSheetActivity : ComponentActivity() {

    private var pipHandle: PipAutoEnter.Handle? = null
    private var feedbackOnly = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NavigationTransitions.clearCloseOverride(this)
        (application as App).startMediaRuntime()
        enableEdgeToEdge()
        val videoId = intent.getStringExtra(DownloadUi.EXTRA_VIDEO_ID)
        val snapshotId = intent.getStringExtra(DownloadUi.EXTRA_SNAPSHOT_ID)
        val snapshot = snapshotId?.let { DownloadUiSessions.get(this, it) }
        setContent {
            CompositionLocalProvider(
                LocalSheetPlayerBottomFraction provides intent.getFloatExtra(EXTRA_PLAYER_BOTTOM, 0f),
            ) { AppTheme {
                val vm = koinViewModel<DownloadViewModel>()
                val snackbar = remember { SnackbarHostState() }
                var result by remember { mutableStateOf<EnqueueResult?>(null) }
                var reject by remember { mutableStateOf<String?>(null) }
                val viewLabel = stringResource(R.string.download_view)
                val addedMessage = stringResource(R.string.download_added)
                val none = stringResource(R.string.download_no_new_tasks)
                val tooMany = stringResource(R.string.download_snapshot_too_many)
                val tooLarge = stringResource(R.string.download_snapshot_too_large)
                LaunchedEffect(result) {
                    val r = result ?: return@LaunchedEffect
                    val snack = DownloadPresentation.snackbarFor(r)
                    val message = if (snack.kind == SnackbarKind.NO_NEW_TASKS) none else addedMessage
                    if (returnFeedback(message, r.batchId)) return@LaunchedEffect
                    showFeedbackWindow()
                    // M3 default Indefinite with an action label holds until tapped; Short auto-dismisses.
                    val outcome = snackbar.showSnackbar(
                        message,
                        actionLabel = viewLabel,
                        duration = SnackbarDuration.Short,
                    )
                    if (outcome == SnackbarResult.ActionPerformed) {
                        DownloadUi.openManager(this@DownloadSheetActivity, r.batchId)
                    }
                    finish()
                }
                LaunchedEffect(reject) {
                    val msg = reject ?: return@LaunchedEffect
                    val message = when {
                        msg.contains("items") -> tooMany
                        msg.contains("bytes") -> tooLarge
                        else -> msg
                    }
                    if (returnFeedback(message)) return@LaunchedEffect
                    showFeedbackWindow()
                    snackbar.showSnackbar(message)
                    finish()
                }
                val showingFeedback = result != null || reject != null
                Box(if (showingFeedback) Modifier.fillMaxWidth().wrapContentHeight() else Modifier.fillMaxSize()) {
                    when {
                        result != null || reject != null -> Unit
                        !videoId.isNullOrBlank() -> SingleVideoConfirmSheet(
                            videoId = videoId,
                            title = intent.getStringExtra(DownloadUi.EXTRA_TITLE).orEmpty(),
                            author = intent.getStringExtra(DownloadUi.EXTRA_AUTHOR),
                            thumbnailUrl = intent.getStringExtra(DownloadUi.EXTRA_THUMBNAIL),
                            viewModel = vm,
                            onDismiss = { finish() },
                            onSubmitted = { result = it },
                            preferAudio = intent.getBooleanExtra(DownloadUi.EXTRA_PREFER_AUDIO, false),
                        )
                        snapshot != null -> BatchConfirmSheet(
                            snapshot = snapshot,
                            viewModel = vm,
                            onDismiss = { finish() },
                            onSubmitted = { result = it },
                            onRejected = { reject = it },
                        )
                        else -> finish()
                    }
                    SnackbarHost(
                        snackbar,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = if (showingFeedback) 0.dp else 16.dp),
                    )
                }
            } }
        }
    }

    private fun returnFeedback(message: String, batchId: String? = null): Boolean {
        if (!intent.getBooleanExtra(EXTRA_RETURN_FEEDBACK, false)) return false
        setResult(RESULT_OK, Intent().putExtra(EXTRA_FEEDBACK_MESSAGE, message).apply {
            batchId?.let { putExtra(DownloadUi.EXTRA_BATCH_ID, it) }
        })
        finish()
        return true
    }

    /** Once confirmation is done, only the notice occupies a window or intercepts touches. */
    private fun showFeedbackWindow() {
        feedbackOnly = true
        pipHandle?.restore()
        pipHandle = null
        val bottom = ViewCompat.getRootWindowInsets(window.decorView)
            ?.getInsets(WindowInsetsCompat.Type.systemBars())?.bottom ?: 0
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        window.attributes = window.attributes.apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            width = WindowManager.LayoutParams.MATCH_PARENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            y = bottom + (76 * resources.displayMetrics.density).toInt()
        }
    }

    override fun startActivity(intent: Intent, options: Bundle?) {
        val resolved = NavigationTransitions.openOptions(this, intent, options)
        super.startActivity(intent, resolved)
    }

    override fun finish() {
        NavigationTransitions.finishInstant(this) { super.finish() }
    }

    override fun onStart() {
        super.onStart()
        if (!feedbackOnly && pipHandle == null) pipHandle = PipAutoEnter.suppress()
    }

    override fun onStop() {
        pipHandle?.restore()
        pipHandle = null
        super.onStop()
    }

    companion object {
        internal const val EXTRA_RETURN_FEEDBACK = "downloadReturnFeedback"
        internal const val EXTRA_FEEDBACK_MESSAGE = "downloadFeedbackMessage"
        private const val EXTRA_PLAYER_BOTTOM = "sheetPlayerBottomFraction"
        private fun Intent.withWatchGeometry(context: Context): Intent = apply {
            context.watchSheetHost()?.let { host ->
                putExtra(EXTRA_PLAYER_BOTTOM, host.sheetPlayerBottomPx.toFloat() / host.sheetWindowHeightPx.coerceAtLeast(1))
            }
        }
        fun singleIntent(
            context: Context,
            videoId: String,
            title: String,
            author: String?,
            thumbnailUrl: String?,
            preferAudio: Boolean = false,
        ): Intent = Intent(context, DownloadSheetActivity::class.java)
            .putExtra(DownloadUi.EXTRA_VIDEO_ID, videoId)
            .putExtra(DownloadUi.EXTRA_TITLE, title)
            .putExtra(DownloadUi.EXTRA_AUTHOR, author)
            .putExtra(DownloadUi.EXTRA_THUMBNAIL, thumbnailUrl)
            .putExtra(DownloadUi.EXTRA_PREFER_AUDIO, preferAudio)
            .withWatchGeometry(context)

        fun batchIntent(context: Context, snapshotId: String): Intent =
            Intent(context, DownloadSheetActivity::class.java)
                .putExtra(DownloadUi.EXTRA_SNAPSHOT_ID, snapshotId)
                .withWatchGeometry(context)
    }
}
