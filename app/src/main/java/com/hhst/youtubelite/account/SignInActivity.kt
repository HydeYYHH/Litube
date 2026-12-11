package com.hhst.youtubelite.account

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hhst.youtubelite.R
import com.hhst.youtubelite.account.data.MediaSignInService
import com.hhst.youtubelite.account.data.SignInService
import com.hhst.youtubelite.account.domain.SignInAction
import com.hhst.youtubelite.account.domain.SignInUiState
import com.hhst.youtubelite.account.presentation.SignInViewModel
import com.hhst.youtubelite.core.Constants
import com.hhst.youtubelite.core.WebViewTimerHandle
import com.hhst.youtubelite.core.WebViewTimerOccupancy
import com.hhst.youtubelite.core.WebViewTimerOwner
import com.hhst.youtubelite.data.media.ContentRepositories
import com.hhst.youtubelite.ui.NativeActivity
import com.hhst.youtubelite.ui.components.AppTopAppBar
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
import com.hhst.youtubelite.ui.design.rememberHapticAction
import com.hhst.youtubelite.ui.design.setAppContent
import com.liskovsoft.youtubeapi.videoinfo.V2.Account
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import okhttp3.OkHttpClient
import org.koin.java.KoinJavaComponent

/** The host owns browser login and cookie persistence; MSC verifies the chosen identity. */
@OptIn(ExperimentalMaterial3Api::class)
class SignInActivity : NativeActivity() {
    var currentUrl: String? = null
        private set
    private var browser: WebView? = null
    private val popups = mutableSetOf<WebView>()
    private var browserCanGoBack by mutableStateOf(false)
    private var timers: WebViewTimerHandle? = null
    private lateinit var model: SignInViewModel
    private var fixture = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fixture = ContentRepositories.fixtures(intent)
        model = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass == SignInViewModel::class.java)
                val service = if (fixture) object : SignInService {
                    override suspend fun complete(session: WebSession) = emptyList<Account>()
                } else MediaSignInService(KoinJavaComponent.getKoin().get<OkHttpClient>())
                return SignInViewModel(service) as T
            }
        })[SignInViewModel::class.java]
        currentUrl = SignInFlow.SIGN_IN_URL
        setAppContent {
            val state by model.uiState.collectAsStateWithLifecycle()
            LaunchedEffect(state) { if (state == SignInUiState.Success) finish() }
            BackHandler(enabled = browserCanGoBack) {
                val view = browser
                if (view?.canGoBack() == true) {
                    view.goBack()
                    browserCanGoBack = view.canGoBack()
                } else {
                    browserCanGoBack = false
                }
            }
            Column(Modifier.fillMaxSize().background(DesignTokens.Background)
                .windowInsetsPadding(WindowInsets.safeDrawing).testTag("signin-screen")) {
                AppTopAppBar(title = { AppText(stringResource(R.string.ui_sign_in), size = 18,
                    line = 24, weight = FontWeight.Medium) })
                if (state is SignInUiState.Error) {
                    AppText((state as SignInUiState.Error).message, size = 14, line = 20,
                        modifier = Modifier.padding(16.dp).testTag("signin-error"))
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    AppText(stringResource(R.string.web_sign_in_hint), size = 14, line = 20,
                        color = DesignTokens.Secondary, modifier = Modifier.testTag("signin-hint"))
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val haptic = rememberHapticAction()
                        Button(onClick = { haptic(); verifyBrowser() },
                            enabled = state != SignInUiState.Completing,
                            modifier = Modifier.testTag("signin-continue").heightIn(min = 42.dp),
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = DesignTokens.Ghost,
                                contentColor = DesignTokens.Ink,
                                disabledContainerColor = DesignTokens.Surface,
                                disabledContentColor = DesignTokens.Secondary,
                            ),
                            border = BorderStroke(1.5.dp, DesignTokens.Secondary.copy(
                                alpha = if (state == SignInUiState.Completing) 0.4f else 1f)),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                            elevation = ButtonDefaults.buttonElevation(defaultElevation = 2.dp,
                                pressedElevation = 0.dp),
                        ) {
                            AppText(stringResource(R.string.web_sign_in_continue), size = 14, line = 20,
                                weight = FontWeight.Medium, color = LocalContentColor.current)
                        }
                        if (state == SignInUiState.Completing) {
                            CircularProgressIndicator(Modifier.size(20.dp).testTag("signin-completing"),
                                strokeWidth = 2.dp)
                        }
                    }
                }
                if (fixture) {
                    AppText(stringResource(R.string.ui_sign_in_with_your_google_account), size = 16,
                        line = 22, modifier = Modifier.padding(16.dp).testTag("signin-ready"))
                } else AndroidView(factory = { createBrowser(savedInstanceState) },
                    modifier = Modifier.fillMaxWidth().weight(1f).testTag("signin-web"))
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createBrowser(savedInstanceState: Bundle?): WebView = WebView(this).also { view ->
        browser = view
        view.settings.configureSignIn(loginUserAgent())
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webViewClient = signInClient()
        view.webChromeClient = popupChromeClient()
        KoinJavaComponent.getKoin().get<WebViewTimerOccupancy>().let { occupancy ->
            occupancy.attach(view)
            timers = occupancy.acquire(WebViewTimerOwner.BROWSER)
        }
        val state = savedInstanceState?.getBundle(WEB_STATE)
        if (state == null || view.restoreState(state) == null) view.loadUrl(SignInFlow.SIGN_IN_URL)
    }

    /**
     * Use the live WebView UA when the startup cache has not been populated yet. Keeping
     * the Chrome-like form avoids YouTube's mobile Play Store redirect without sending a
     * stale, hardcoded browser version to Google.
     */
    private fun loginUserAgent(): String =
        Constants.genuineUserAgent.ifBlank { WebSettings.getDefaultUserAgent(this) }
            .replace("; wv", "").replace("Version/4.0 ", "")

    private fun WebSettings.configureSignIn(userAgent: String) {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        setSupportMultipleWindows(true)
        javaScriptCanOpenWindowsAutomatically = true
        userAgentString = userAgent
    }

    private fun signInClient() = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return false
            return blockNavigation(request.url)
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
            blockNavigation(Uri.parse(url))

        override fun onPageFinished(view: WebView, url: String) {
            currentUrl = url
            browserCanGoBack = view.canGoBack()
            flushSessionCookies(url)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            currentUrl = url
            browserCanGoBack = view.canGoBack()
            flushSessionCookies(url)
        }
    }

    private fun popupChromeClient() = object : WebChromeClient() {
        override fun onCreateWindow(
            view: WebView,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message,
        ): Boolean {
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            val popup = WebView(this@SignInActivity).apply {
                settings.configureSignIn(loginUserAgent())
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                        if (!url.isNullOrBlank() && url != "about:blank") forwardPopup(view, url)
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (!request.isForMainFrame) return false
                        forwardPopup(view, request.url.toString())
                        return true
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onCloseWindow(window: WebView) = disposePopup(window)
                }
            }
            popups += popup
            transport.webView = popup
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) = disposePopup(window)
    }

    private fun forwardPopup(popup: WebView, url: String) {
        if (!SignInNavigationPolicy.isAllowedMainFrame(url)) {
            Log.w(TAG, "Blocked popup sign-in navigation to ${hostOf(url) ?: "unknown"}")
            disposePopup(popup)
            return
        }
        browser?.loadUrl(url)
        disposePopup(popup)
    }

    private fun disposePopup(popup: WebView) {
        if (!popups.remove(popup)) return
        popup.stopLoading()
        popup.destroy()
    }

    private fun blockNavigation(uri: Uri): Boolean {
        if (SignInNavigationPolicy.isAllowedMainFrame(uri.toString())) return false
        Log.w(TAG, "Blocked sign-in navigation to ${uri.host ?: uri.scheme ?: "unknown"}")
        return true
    }

    private fun flushSessionCookies(url: String?) {
        if (!SignInNavigationPolicy.isYouTubePage(url)) return
        runCatching { CookieManager.getInstance().flush() }
            .onFailure { Log.w(TAG, "Unable to flush sign-in cookies", it) }
    }

    private fun verifyBrowser() {
        if (fixture) return
        val view = browser ?: return
        val uri = runCatching { Uri.parse(view.url) }.getOrNull() ?: return
        if (!SignInNavigationPolicy.isYouTubePage(uri.toString())) {
            model.showMissingLogin()
            return
        }
        val fallbackIndex = uri.getQueryParameter("authuser")?.toIntOrNull() ?: 0
        var completed = false
        fun complete(index: Int) {
            if (completed) return
            completed = true
            if (isFinishing || isDestroyed || browser !== view) return
            val cookies = CookieManager.getInstance().getCookie(COOKIE_ORIGIN).orEmpty()
            val session = runCatching { WebSession(cookies, index) }.getOrNull()
            Log.i(TAG, "Verifying sign-in page host=${uri.host} signedIn=${session?.signedIn == true} index=$index")
            if (session == null || !session.signedIn) {
                model.showMissingLogin()
                return
            }
            runCatching { CookieManager.getInstance().flush() }
            model.onAction(SignInAction.Complete(session))
        }
        // SESSION_INDEX only selects between multiple signed-in accounts. If the page is
        // still settling, fall back to authuser/0 instead of leaving the user on a spinner.
        val timeout = Runnable { complete(fallbackIndex) }
        view.postDelayed(timeout, SESSION_INDEX_TIMEOUT_MS)
        runCatching {
            view.evaluateJavascript(
                "(function(){try{return String(ytcfg.get(\"SESSION_INDEX\"));}catch(e){return null;}})()",
            ) { result ->
                view.removeCallbacks(timeout)
                complete(result.trim('"').toIntOrNull() ?: fallbackIndex)
            }
        }.onFailure {
            view.removeCallbacks(timeout)
            complete(fallbackIndex)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        browser?.let { view -> Bundle().also { view.saveState(it); outState.putBundle(WEB_STATE, it) } }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        popups.toList().forEach(::disposePopup)
        timers?.release()
        timers = null
        browser?.apply { stopLoading(); destroy() }
        browser = null
        super.onDestroy()
    }

    private fun hostOf(url: String): String? =
        runCatching { Uri.parse(url).host }.getOrNull()

    private companion object {
        const val WEB_STATE = "web_sign_in_state"
        const val COOKIE_ORIGIN = "https://www.youtube.com"
        const val SESSION_INDEX_TIMEOUT_MS = 2_000L
        const val TAG = "SignInActivity"
    }
}
