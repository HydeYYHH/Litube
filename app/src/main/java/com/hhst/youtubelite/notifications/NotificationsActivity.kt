package com.hhst.youtubelite.notifications

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hhst.youtubelite.account.SignInFlow
import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.ui.ContentActivity
import com.hhst.youtubelite.ui.design.setAppContent
import com.hhst.youtubelite.ui.observeAccountChanges
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent

class NotificationsActivity : ContentActivity() {
    lateinit var notificationsViewModel: NotificationsViewModel
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableThemedEdgeToEdge()
        val current = MediaSession.snapshot()
        notificationsViewModel = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass == NotificationsViewModel::class.java)
                return NotificationsViewModel(MediaNotificationsRepository(KoinJavaComponent.getKoin().get<MediaClient>()),
                    current.signedIn, current.generation) as T
            }
        })[NotificationsViewModel::class.java]
        observeAccountChanges(::syncSession)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                notificationsViewModel.destinations.collect { request ->
                    if (MediaSession.snapshot().generation == request.generation)
                        request.target.intent(this@NotificationsActivity)?.let(::launchNavigation)
                }
            }
        }
        setAppContent {
            val state by notificationsViewModel.uiState.collectAsStateWithLifecycle()
            NotificationsScreen(state, { onBackPressedDispatcher.onBackPressed() }, { SignInFlow.open(this) },
                notificationsViewModel::refresh, notificationsViewModel::next, notificationsViewModel::open,
                notificationsViewModel::markRead, notificationsViewModel::hide, notificationsViewModel::retryAction,
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing).imePadding())
        }
    }

    override fun onStart() {
        super.onStart()
        notificationsViewModel.refreshIfStale()
    }

    override fun onResume() {
        super.onResume()
        syncSession()
    }

    private fun syncSession() {
        val current = MediaSession.snapshot()
        notificationsViewModel.updateSession(current.signedIn, current.generation)
    }

    companion object {
        fun intent(context: Context) = Intent(context, NotificationsActivity::class.java)
    }
}
