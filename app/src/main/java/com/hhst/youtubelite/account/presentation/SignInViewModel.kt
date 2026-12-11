package com.hhst.youtubelite.account.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hhst.youtubelite.account.data.SignInService
import com.hhst.youtubelite.account.domain.SignInAction
import com.hhst.youtubelite.account.domain.SignInUiState
import com.hhst.youtubelite.data.media.MediaException
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

class SignInViewModel(
    private val service: SignInService,
    private val verifyTimeoutMs: Long = DEFAULT_VERIFY_TIMEOUT_MS,
) : ViewModel() {
    private val _uiState = MutableStateFlow<SignInUiState>(SignInUiState.Ready)
    val uiState: StateFlow<SignInUiState> = _uiState.asStateFlow()
    private var job: Job? = null

    fun showMissingLogin() {
        _uiState.value = SignInUiState.Error("Finish signing in to YouTube, then continue with this account.")
    }

    fun onAction(action: SignInAction) {
        when (action) {
            SignInAction.Retry -> {
                job?.cancel()
                job = null
                _uiState.value = SignInUiState.Ready
            }
            is SignInAction.Complete -> complete(action.session)
        }
    }

    private fun complete(session: WebSession) {
        if (_uiState.value == SignInUiState.Completing) return
        _uiState.value = SignInUiState.Completing
        job = viewModelScope.launch {
            try {
                withTimeout(verifyTimeoutMs) { service.complete(session) }
                _uiState.value = SignInUiState.Success
            } catch (timeout: TimeoutCancellationException) {
                failIfCompleting("Verification timed out. Try again.")
            } catch (cancelled: CancellationException) {
                // A concurrent session change (for example the startup account restore)
                // surfaces as cancellation, not as a verification error. Keep the screen
                // retryable instead of leaving Completing on screen forever.
                if (!viewModelScope.isActive) throw cancelled
                failIfCompleting("Verification was interrupted. Try again.")
            } catch (error: Exception) {
                val failure = (error as? MediaException)?.failure
                failIfCompleting(when (failure?.kind) {
                    RequestFailure.TRANSPORT -> "No connection. Check the network and try again."
                    RequestFailure.AUTH -> "Finish signing in to YouTube, then continue with this account."
                    else -> "Unable to verify this account. Try again."
                })
            }
        }
    }

    private fun failIfCompleting(message: String) {
        if (_uiState.value == SignInUiState.Completing) _uiState.value = SignInUiState.Error(message)
    }

    private companion object {
        const val DEFAULT_VERIFY_TIMEOUT_MS = 60_000L
    }
}
