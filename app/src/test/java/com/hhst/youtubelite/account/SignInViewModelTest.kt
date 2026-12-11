package com.hhst.youtubelite.account.presentation

import com.hhst.youtubelite.account.data.SignInService
import com.hhst.youtubelite.account.domain.SignInAction
import com.hhst.youtubelite.account.domain.SignInUiState
import com.hhst.youtubelite.data.media.MediaException
import com.liskovsoft.youtubeapi.videoinfo.V2.Account
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestError
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignInViewModelTest {
    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun cleanup() { Dispatchers.resetMain() }
    private class Service : SignInService {
        var failure: Exception? = null
        var calls = 0
        var completed: WebSession? = null
        var block = false
        override suspend fun complete(session: WebSession): List<Account> {
            calls++
            if (block) awaitCancellation()
            failure?.let { throw it }
            completed = session
            return emptyList()
        }
    }
    private val web = WebSession("SAPISID=fixture", 1)

    @Test fun waitsForAnExplicitBrowserConfirmationBeforeInstallingCredentials() = runTest {
        val service = Service()
        val model = SignInViewModel(service)
        advanceUntilIdle()
        assertEquals(SignInUiState.Ready, model.uiState.value)
        assertEquals(0, service.calls)
        model.onAction(SignInAction.Complete(web))
        advanceUntilIdle()
        assertEquals(SignInUiState.Success, model.uiState.value)
        assertSame(web, service.completed)
    }

    @Test fun duplicateConfirmationCannotLaunchConcurrentInstallations() = runTest {
        val service = Service().apply { block = true }
        val model = SignInViewModel(service)
        model.onAction(SignInAction.Complete(web))
        model.onAction(SignInAction.Complete(web))
        runCurrent()
        assertEquals(SignInUiState.Completing, model.uiState.value)
        assertEquals(1, service.calls)
        model.onAction(SignInAction.Retry)
        advanceUntilIdle()
        assertEquals(SignInUiState.Ready, model.uiState.value)
    }

    @Test fun failedVerificationCanBeRetriedWithTheBrowserAccount() = runTest {
        val service = Service().apply { failure = MediaException(RequestError(RequestFailure.AUTH, "account_identity_mismatch")) }
        val model = SignInViewModel(service)
        model.onAction(SignInAction.Complete(web))
        advanceUntilIdle()
        assertTrue(model.uiState.value is SignInUiState.Error)
        service.failure = null
        model.onAction(SignInAction.Complete(web))
        advanceUntilIdle()
        assertEquals(SignInUiState.Success, model.uiState.value)
        assertEquals(2, service.calls)
    }

    @Test fun transportErrorsGiveAnActionableConnectionMessage() = runTest {
        val service = Service().apply { failure = MediaException(RequestError(RequestFailure.TRANSPORT, "transport_failed")) }
        val model = SignInViewModel(service)
        model.onAction(SignInAction.Complete(web))
        advanceUntilIdle()
        assertTrue((model.uiState.value as SignInUiState.Error).message.contains("connection"))
    }

    @Test fun sessionChangeCancellationDoesNotLeaveTheUiCompleting() = runTest {
        val service = Service().apply { failure = CancellationException("Session changed") }
        val model = SignInViewModel(service)
        model.onAction(SignInAction.Complete(web))
        advanceUntilIdle()
        assertTrue(model.uiState.value is SignInUiState.Error)
        assertTrue((model.uiState.value as SignInUiState.Error).message.contains("interrupted"))
    }

    @Test fun verificationTimeoutDoesNotLeaveTheUiCompleting() = runTest {
        val service = Service().apply { block = true }
        val model = SignInViewModel(service, verifyTimeoutMs = 1_000)
        model.onAction(SignInAction.Complete(web))
        runCurrent()
        assertEquals(SignInUiState.Completing, model.uiState.value)
        advanceTimeBy(1_001)
        runCurrent()
        assertTrue(model.uiState.value is SignInUiState.Error)
        assertTrue((model.uiState.value as SignInUiState.Error).message.contains("timed out"))
    }
}
