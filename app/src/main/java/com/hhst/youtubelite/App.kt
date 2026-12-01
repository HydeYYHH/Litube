package com.hhst.youtubelite

import android.app.Activity
import android.app.Application
import android.os.Build
import android.webkit.WebSettings
import android.os.Bundle
import android.webkit.WebView
import androidx.core.content.pm.PackageInfoCompat
import androidx.work.Configuration
import androidx.work.WorkManager
import com.hhst.youtubelite.core.Constants
import com.hhst.youtubelite.core.AppLocale
import com.hhst.youtubelite.core.NetworkPreconnector
import com.hhst.youtubelite.core.PreferenceStore
import com.hhst.youtubelite.core.YoutubeThumbnail
import com.hhst.youtubelite.account.data.SavedAccountRestorer
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MediaException
import com.hhst.youtubelite.data.media.PreferencesAuthStore
import com.hhst.youtubelite.di.appModule
import com.hhst.youtubelite.diagnostics.AppLog
import com.hhst.youtubelite.downloader.engine.DownloadNetworkRestore
import com.hhst.youtubelite.downloader.engine.DownloadNotificationWatcher
import com.hhst.youtubelite.downloader.engine.DownloadStartupReconciler
import com.hhst.youtubelite.downloader.engine.KoinDownloadWorkerFactory
import com.hhst.youtubelite.extension.ExtensionManager
import com.hhst.youtubelite.extension.PreferenceKeys
import com.hhst.youtubelite.extractor.EjsRuntimeProcess
import com.hhst.youtubelite.extractor.Promise
import com.hhst.youtubelite.player.PlaybackLifecycle
import com.hhst.youtubelite.player.datasource.CodecCapabilities
import com.hhst.youtubelite.player.datasource.PlayerDataSource
import com.hhst.youtubelite.ui.theme.AppAppearance
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.ActionAttestationProvider
import org.koin.android.ext.android.get
import okhttp3.OkHttpClient
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.context.startKoin
import org.koin.core.logger.Level

/** Lightweight process entry. Playback/download startup is explicitly opt-in. */
class App : Application(), Configuration.Provider {

    @Volatile var mediaRuntimeStarted = false
        private set
    fun restoreSavedSession(retry: Boolean = false): Deferred<RequestContext> =
        get<SavedAccountRestorer>().restore(retry)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(KoinDownloadWorkerFactory()).build()

    override fun onCreate() {
        super.onCreate()
        AppLog.initialize(this)
        if (EjsRuntimeProcess.initialize(this)) return
        YoutubeThumbnail.initialize(this)
        startKoin {
            androidLogger(Level.ERROR)
            androidContext(this@App)
            modules(appModule)
        }
        // Restore the cached genuine User-Agent off the main thread so cold start skips synchronous PackageManager IPC and SharedPreferences reads before frame 1.
        Promise.DEFAULT_SCOPE.launch {
            userAgentStamp()?.let { stamp ->
                getSharedPreferences("webview-runtime", MODE_PRIVATE).let { saved ->
                    if (saved.getString("stamp", null) == stamp) {
                        Constants.genuineUserAgent = saved.getString("user-agent", "").orEmpty()
                    }
                }
            }
        }
        Promise.DEFAULT_SCOPE.launch {
            NetworkPreconnector.preconnect(
                get<OkHttpClient>(),
                dataSaver = { get<ExtensionManager>().isEnabled(PreferenceKeys.DATA_SAVER) },
            )
        }
        MediaSession.initialize(PreferencesAuthStore(this), get<ActionAttestationProvider>(), optimisticRestore = true) {
            get<ExtensionManager>()
                .isEnabled(PreferenceKeys.PRIVATE_BROWSING)
        }
        AppLocale.synchronizeMediaSession(AppLocale.wrap(this))
        Promise.DEFAULT_SCOPE.launch {
            try {
                restoreSavedSession().await()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = (error as? MediaException)?.failure
                AppLog.event(AppLog.Category.APP, "session.restore_failed",
                    mapOf("kind" to failure?.kind?.name, "code" to failure?.code))
            }
        }
        // Home card warm-up still prepares the web fallback while browsing; a direct VOD cold-open must not start an unused JS runtime alongside its first media requests.
        registerActivityLifecycleCallbacks(PlaybackLifecycle())
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var startedCount = 0
            private var hadBackground = false
            override fun onActivityStarted(activity: Activity) {
                if (startedCount == 0 && hadBackground) YoutubeThumbnail.onAppResumed()
                startedCount++
            }
            override fun onActivityStopped(activity: Activity) {
                startedCount = (startedCount - 1).coerceAtLeast(0)
                if (startedCount == 0) hadBackground = true
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        // Publish the persisted appearance before the first activity composes.
        get<ExtensionManager>().let { prefs ->
            AppAppearance.update(prefs.themeMode())
        }
    }

    @Synchronized fun startMediaRuntime() {
        if (mediaRuntimeStarted) return
        mediaRuntimeStarted = true
        Promise.DEFAULT_SCOPE.launch {
            CodecCapabilities.warm()
            if (Constants.genuineUserAgent.isBlank()) {
                Constants.genuineUserAgent = runCatching { WebSettings.getDefaultUserAgent(this@App) }.getOrDefault("")
                if (Constants.genuineUserAgent.isNotBlank()) {
                    userAgentStamp()?.let { stamp ->
                        getSharedPreferences("webview-runtime", MODE_PRIVATE).edit()
                            .putString("stamp", stamp).putString("user-agent", Constants.genuineUserAgent).apply()
                    }
                }
            }
            PreferenceStore.app(this@App).let { kv ->
                if (!kv.getBool("youtube-engine-v1-migrated", false)) {
                    kv.keys().filter { it.startsWith("extractor:stream:") || it == "extractor:client_order" }
                        .forEach(kv::remove)
                    kv.putBool("youtube-engine-v1-migrated", true)
                }
            }
            WorkManager.getInstance(this@App)
            PlayerDataSource.precache(this@App)
        }
        Promise.DEFAULT_SCOPE.launch {
            get<DownloadStartupReconciler>().reconcile()
        }
        get<DownloadNotificationWatcher>().start()
        DownloadNetworkRestore.start(this)
    }

    private fun userAgentStamp(): String? = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return@runCatching null
        val provider = WebView.getCurrentWebViewPackage() ?: return@runCatching null
        "${provider.packageName}:${PackageInfoCompat.getLongVersionCode(provider)}:${Build.FINGERPRINT}"
    }.getOrNull()
}
