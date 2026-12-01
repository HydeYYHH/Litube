package com.hhst.youtubelite.account

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import com.hhst.youtubelite.ui.components.AppTextButton
import com.hhst.youtubelite.ui.components.AppTopAppBar
import com.hhst.youtubelite.ui.design.AppText
import com.hhst.youtubelite.ui.design.DesignTokens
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
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    AppTextButton(onClick = ::verifyBrowser, enabled = state != SignInUiState.Completing,
                        modifier = Modifier.testTag("signin-continue")) {
                        AppText(stringResource(R.string.web_sign_in_continue), size = 14, line = 20,
                            weight = FontWeight.Medium)
                    }
                    if (state == SignInUiState.Completing) {
                        CircularProgressIndicator(Modifier.testTag("signin-completing"))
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
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = Constants.userAgent().replace("; wv", "").replace("Version/4.0 ", "")
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !allowed(request.url)
            @Suppress("OVERRIDE_DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = !allowed(Uri.parse(url))
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                browserCanGoBack = view.canGoBack()
            }
            override fun onPageFinished(view: WebView, url: String) {
                currentUrl = url
                browserCanGoBack = view.canGoBack()
            }
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                browserCanGoBack = view.canGoBack()
            }
        }
        KoinJavaComponent.getKoin().get<WebViewTimerOccupancy>().let { occupancy ->
            occupancy.attach(view)
            timers = occupancy.acquire(WebViewTimerOwner.BROWSER)
        }
        val state = savedInstanceState?.getBundle(WEB_STATE)
        if (state == null || view.restoreState(state) == null) view.loadUrl(SignInFlow.SIGN_IN_URL)
    }

    private fun verifyBrowser() {
        if (fixture) return
        val view = browser ?: return
        val uri = runCatching { Uri.parse(view.url) }.getOrNull() ?: return
        if (!youtube(uri)) {
            model.onAction(SignInAction.Retry)
            return
        }
        view.evaluateJavascript("(function(){try{return String(ytcfg.get(\"SESSION_INDEX\"));}catch(e){return null;}})()") { result ->
            if (isFinishing || isDestroyed || browser !== view) return@evaluateJavascript
            val cookies = CookieManager.getInstance().getCookie("https://www.youtube.com").orEmpty()
            val index = result.trim('"').toIntOrNull()
                ?: uri.getQueryParameter("authuser")?.toIntOrNull() ?: 0
            val session = runCatching { WebSession(cookies, index) }.getOrNull()
            if (session == null || !session.signedIn) {
                model.showMissingLogin()
                return@evaluateJavascript
            }
            CookieManager.getInstance().flush()
            model.onAction(SignInAction.Complete(session))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        browser?.let { view -> Bundle().also { view.saveState(it); outState.putBundle(WEB_STATE, it) } }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        timers?.release()
        timers = null
        browser?.apply { stopLoading(); destroy() }
        browser = null
        super.onDestroy()
    }

    private fun youtube(uri: Uri) = uri.scheme == "https" &&
        (uri.host == "youtube.com" || uri.host?.endsWith(".youtube.com") == true)
    private fun allowed(uri: Uri) = youtube(uri) || uri.scheme == "https" &&
        (uri.host == "accounts.google.com" || uri.host == "consent.google.com" || uri.host == "myaccount.google.com")
    private companion object { const val WEB_STATE = "web_sign_in_state" }
}
