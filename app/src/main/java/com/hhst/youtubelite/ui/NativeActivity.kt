package com.hhst.youtubelite.ui

import android.Manifest
import android.R as AndroidR
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.TypedValue
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.graphics.toArgb
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.AppLocale
import com.hhst.youtubelite.core.PipAutoEnter
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.downloader.ui.DownloadSheetActivity
import com.hhst.youtubelite.extractor.Promise
import com.hhst.youtubelite.music.MusicPlayerActivity
import com.hhst.youtubelite.downloader.ui.DownloadUi
import com.hhst.youtubelite.navigation.WatchTransition
import com.hhst.youtubelite.player.PlaybackActivity
import com.hhst.youtubelite.search.SearchResultsActivity
import com.hhst.youtubelite.player.engine.PlaybackApi
import com.hhst.youtubelite.ui.theme.AppAppearance
import com.hhst.youtubelite.ui.theme.appDialogContext
import com.hhst.youtubelite.ui.theme.resolveAppColorScheme
import com.hhst.youtubelite.watch.WatchActivity
import kotlinx.coroutines.launch

import org.koin.core.context.GlobalContext
abstract class NativeActivity : ComponentActivity() {
    companion object {
        internal const val EXTRA_TAB_NAVIGATION = "navigation_tab"
        internal const val EXTRA_TAB_BACKWARD = "navigation_tab_backward"

        internal fun tabAnimations(backwards: Boolean, rtl: Boolean): Pair<Int, Int> = if (backwards != rtl)
            R.anim.navigation_tab_backward_enter to R.anim.navigation_tab_backward_exit
        else R.anim.navigation_tab_forward_enter to R.anim.navigation_tab_forward_exit
    }

    private enum class NavigationAnimation { Detail, Tab, Instant }
    private var navigationAnimation = NavigationAnimation.Detail
    private var navigationBackwards = false
    private var suppressCloseTransition = false
    private var navigationPip: PipAutoEnter.Handle? = null
    private var appearanceListener: (() -> Unit)? = null
    private var appliedLanguage: String? = null

    // An explicit registry key preserves the generated keys of existing v4 voice launchers.
    private val downloadConfirmation = activityResultRegistry.register(
        "download-confirmation-feedback", this, ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val feedback = result.data?.getStringExtra(DownloadSheetActivity.EXTRA_FEEDBACK_MESSAGE)
            if (!feedback.isNullOrBlank()) {
                val batch = result.data?.getStringExtra(DownloadUi.EXTRA_BATCH_ID)
                if (batch != null) showActionMessage(feedback, getString(R.string.download_view)) {
                    DownloadUi.openManager(this, batch)
                } else showMessage(feedback)
            }
        }
    }

    internal fun launchDownloadConfirmation(intent: Intent) {
        intent.putExtra(DownloadSheetActivity.EXTRA_RETURN_FEEDBACK, true)
        downloadConfirmation.launch(intent)
    }

    /** The persisted app language wraps every activity context below API 33. */
    override fun attachBaseContext(newBase: Context) {
        appliedLanguage = AppLocale.tag(newBase)
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLocale.synchronizeMediaSession(this)
        applyWindowBackground(resolveAppColorScheme(this, darkAppearance()).background.toArgb())
        navigationAnimation = NavigationAnimation.entries.firstOrNull {
            it.name == savedInstanceState?.getString("navigation_animation")
        } ?: animationFor(intent)
        navigationBackwards = savedInstanceState?.getBoolean(EXTRA_TAB_BACKWARD) ?: intent.getBooleanExtra(EXTRA_TAB_BACKWARD, false)
        applyCloseTransition()
        NavigationTransitions.applyPageOpenOverride(this, intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("navigation_animation", navigationAnimation.name)
        outState.putBoolean(EXTRA_TAB_BACKWARD, navigationBackwards)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        navigationAnimation = animationFor(intent)
        navigationBackwards = intent.getBooleanExtra(EXTRA_TAB_BACKWARD, false)
        applyCloseTransition()
        NavigationTransitions.applyPageOpenOverride(this, intent)
    }

    private fun animationFor(intent: Intent): NavigationAnimation = when {
        intent.getBooleanExtra(WatchTransition.INSTANT, false) -> NavigationAnimation.Instant
        intent.getBooleanExtra(EXTRA_TAB_NAVIGATION, false) -> NavigationAnimation.Tab
        else -> NavigationAnimation.Detail
    }

    private fun applyCloseTransition() {
        if (this is PlaybackActivity) return
        NavigationTransitions.applyPageCloseOverride(
            this,
            instant = navigationAnimation == NavigationAnimation.Instant,
            suppressed = suppressCloseTransition,
        )
    }

    override fun finish() {
        // Playback hosts already complete their own picture and window transition; clearing that CLOSE override here would start a second system animation.
        if (this is PlaybackActivity) {
            super.finish()
            return
        }
        NavigationTransitions.finishPage(
            this,
            isTab = navigationAnimation == NavigationAnimation.Tab,
            tabBackwards = navigationBackwards,
            instant = navigationAnimation == NavigationAnimation.Instant,
            suppressed = suppressCloseTransition,
        ) {
            super.finish()
        }
    }

    protected fun finishForNavigation() {
        suppressCloseTransition = true
        finish()
    }

    protected fun launchNavigation(intent: Intent) {
        if (ContentRepositories.fixtures(this.intent)) intent.putExtra(ContentRepositories.EXTRA_FIXTURE_SCENE, true)
        startActivity(intent)
    }

    override fun startActivity(intent: Intent) {
        startActivity(intent, null)
    }

    override fun startActivity(intent: Intent, options: Bundle?) {
        val preparedOptions = prepareInternalLaunch(intent, options)
        super.startActivity(intent, preparedOptions)
    }

    @Suppress("DEPRECATION", "OverridingDeprecatedMember")
    @Deprecated("Deprecated in Java", ReplaceWith("super.startActivityForResult(intent, requestCode, options)"))
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        val preparedOptions = prepareInternalLaunch(intent, options)
        super.startActivityForResult(intent, requestCode, preparedOptions)
    }

    private fun prepareInternalLaunch(intent: Intent, options: Bundle?): Bundle? {
        suppressNavigationPip(intent)
        val internal = intent.component?.packageName == packageName
        val watch = intent.component?.className == WatchActivity::class.java.name
        val musicPlayer = intent.component?.className == MusicPlayerActivity::class.java.name
        if (watch && !ContentRepositories.fixtures(intent)) {
            intent.getStringExtra(WatchActivity.EXTRA_VIDEO_ID)?.takeIf(String::isNotBlank)?.let { videoId ->
                GlobalContext.getOrNull()?.let { koin ->
                    koin.getOrNull<PlaybackApi>()?.preparePlayback(videoId)
                    Promise.DEFAULT_SCOPE.launch {
                        runCatching { koin.getOrNull<ContentRepositories>()?.watch?.watch(videoId) }
                    }
                }
                Unit
            }
        }
        if (watch && this is WatchActivity) {
            // Selecting another recommendation keeps the same watch host and its browse destination; the watch page is never its own backdrop.
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        } else if (watch && !intent.hasExtra(WatchTransition.ORIGIN) && !WatchTransition.hasPreparedBackdrop(intent)) {
            val id = intent.getStringExtra(WatchActivity.EXTRA_VIDEO_ID)
            if (id != null) WatchTransition.prepare(window.decorView, id, intent)
            else WatchTransition.prepareBackdrop(window.decorView, intent)
        } else if (musicPlayer && this !is MusicPlayerActivity && this !is WatchActivity &&
            !WatchTransition.hasPreparedBackdrop(intent)
        ) {
            WatchTransition.prepareBackdrop(window.decorView, intent)
        }
        return if (!internal) options else NavigationTransitions.openOptions(this, intent, options)
    }

    private fun suppressNavigationPip(intent: Intent) {
        if (intent.component?.packageName == packageName && navigationPip == null) {
            navigationPip = PipAutoEnter.suppressForNavigation(this)
        }
    }

    override fun onResume() {
        super.onResume()
        applyCloseTransition()
        if (Build.VERSION.SDK_INT < 33 &&
            appliedLanguage != AppLocale.tag(this)) {
            recreate()
            return
        }
        navigationPip?.restore()
        navigationPip = null
        // Live system-bar response to in-app appearance changes (Compose handles content).
        appearanceListener = AppAppearance.onChange { applySystemBarStyle() }
        applySystemBarStyle()
    }

    override fun onPause() {
        appearanceListener?.invoke()
        appearanceListener = null
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun onPostResume() {
        super.onPostResume()
        applySystemBarStyle()
    }

    protected fun enableThemedEdgeToEdge() {
        val barStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { resources ->
            AppAppearance.dark ?: (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES)
        }
        enableEdgeToEdge(barStyle, barStyle)
        applySystemBarStyle()
    }

    @Suppress("DEPRECATION")
    protected open fun applySystemBarStyle() {
        val dark = darkAppearance()
        val background = resolveAppColorScheme(this, dark).background.toArgb()
        applyWindowBackground(background)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = background
    }

    private fun darkAppearance(): Boolean = AppAppearance.dark ?:
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES)

    private fun applyWindowBackground(background: Int) {
        // Playback owns its artwork/backdrop handoff; translucent and floating hosts must keep exposing the window beneath their panels.
        if (this is PlaybackActivity) return
        val attribute = TypedValue()
        val translucent = theme.resolveAttribute(AndroidR.attr.windowIsTranslucent, attribute, true) && attribute.data != 0
        val floating = theme.resolveAttribute(AndroidR.attr.windowIsFloating, attribute, true) && attribute.data != 0
        if (!translucent && !floating) window.setBackgroundDrawable(ColorDrawable(background))
    }

    override fun onDestroy() {
        navigationPip?.restore()
        navigationPip = null
        clearVoiceSession()
        super.onDestroy()
    }

    private val voiceSearch = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                ?.trim()?.takeIf(String::isNotEmpty)?.let { launchNavigation(SearchResultsActivity.intent(this, it)) }
        }
    }

    private var inProcessRecognizer: SpeechRecognizer? = null
    private var voiceDialog: AlertDialog? = null
    private var pendingVoiceIntent: Intent? = null
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val pending = pendingVoiceIntent
        pendingVoiceIntent = null
        if (pending == null || isFinishing || isDestroyed) return@registerForActivityResult
        if (granted) startInProcessVoiceSearch(pending)
        else launchVoiceActivity(pending)
    }

    fun openVoiceSearch() {
        if (pendingVoiceIntent != null || inProcessRecognizer != null) return
        clearVoiceSession()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        if (SpeechRecognizer.isRecognitionAvailable(this) || onDeviceVoiceAvailable()) {
            startInProcessVoiceSearch(intent)
        } else {
            launchVoiceActivity(intent)
        }
    }

    private fun launchVoiceActivity(intent: Intent) {
        try {
            voiceSearch.launch(intent)
        } catch (_: ActivityNotFoundException) {
            showVoiceUnavailable()
        } catch (_: SecurityException) {
            showVoiceUnavailable()
        }
    }

    private fun showVoiceUnavailable() {
        showMessage(listOf(getString(R.string.a11y_voice_search), getString(R.string.info_unavailable)).joinToString(" · "))
    }

    private fun onDeviceVoiceAvailable(): Boolean = Build.VERSION.SDK_INT >= 31 &&
        SpeechRecognizer.isOnDeviceRecognitionAvailable(this)

    private fun startInProcessVoiceSearch(
        intent: Intent,
        onDevice: Boolean = !SpeechRecognizer.isRecognitionAvailable(this),
    ) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            pendingVoiceIntent = intent
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        clearVoiceSession()
        try {
            val recognizer = if (onDevice && Build.VERSION.SDK_INT >= 31) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            } else SpeechRecognizer.createSpeechRecognizer(this)
            inProcessRecognizer = recognizer
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle) {
                    if (inProcessRecognizer !== recognizer) return
                    clearVoiceSession()
                    results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim()?.takeIf(String::isNotEmpty)
                        ?.let { launchNavigation(SearchResultsActivity.intent(this@NativeActivity, it)) }
                        ?: showMessage(R.string.ui_please_try_again)
                }
                override fun onError(error: Int) {
                    if (inProcessRecognizer !== recognizer) return
                    clearVoiceSession()
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                            showMessage(R.string.ui_please_try_again)
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                            launchVoiceActivity(intent)
                        else -> {
                            AppLog.event(AppLog.Category.APP, "voice_search_provider_error", mapOf("code" to error))
                            if (!onDevice && onDeviceVoiceAvailable()) startInProcessVoiceSearch(intent, onDevice = true)
                            else launchVoiceActivity(intent)
                        }
                    }
                }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            voiceDialog = AlertDialog.Builder(appDialogContext())
                .setTitle(R.string.a11y_voice_search)
                .setNegativeButton(AndroidR.string.cancel) { _, _ -> clearVoiceSession() }
                .setOnCancelListener { clearVoiceSession() }
                .show()
            recognizer.startListening(intent)
        } catch (failure: RuntimeException) {
            clearVoiceSession()
            AppLog.event(
                AppLog.Category.APP, "voice_search_unavailable", failure = failure)
            if (!onDevice && onDeviceVoiceAvailable()) startInProcessVoiceSearch(intent, onDevice = true)
            else launchVoiceActivity(intent)
        }
    }

    override fun onStop() {
        dismissMessage()
        clearVoiceSession()
        super.onStop()
    }

    private fun clearVoiceSession() {
        val recognizer = inProcessRecognizer
        inProcessRecognizer = null
        voiceDialog?.dismiss()
        voiceDialog = null
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
    }
}
