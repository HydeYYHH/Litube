package com.hhst.youtubelite.comments

import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.comments.data.FixtureCommentsRepository
import com.hhst.youtubelite.comments.domain.CommentAction
import com.hhst.youtubelite.comments.domain.CommentSort
import com.hhst.youtubelite.comments.domain.CommentTarget
import com.hhst.youtubelite.comments.domain.CommentThread
import com.hhst.youtubelite.comments.domain.CommentsContent
import com.hhst.youtubelite.comments.domain.CommentsPage
import com.hhst.youtubelite.comments.domain.CommentsRepository
import com.hhst.youtubelite.comments.presentation.CommentsViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommentsTranslationTest {
    private val models = mutableListOf<CommentsViewModel>()
    private val dispatcher = StandardTestDispatcher()
    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { models.forEach(CommentsViewModel::dispose); Dispatchers.resetMain() }

    private class Repository : CommentsRepository {
        val thread = FixtureCommentsRepository.sampleThreads(CommentSort.Top).first()
        val requests = mutableListOf<Triple<String, String, String>>()
        var translate: suspend () -> String = { "Translated comment" }
        override val supportsTranslation = true
        override suspend fun comments(target: CommentTarget, sort: CommentSort, cursor: String?) =
            CommentsPage("1", listOf(thread), null)
        override suspend fun translate(target: CommentTarget, commentId: String, body: String, language: String): String {
            requests += Triple(commentId, body, language)
            return translate()
        }
    }

    private fun CommentsViewModel.thread(): CommentThread = (uiState.value.content as CommentsContent.Ready).threads.single()
    private fun model(repository: Repository) = CommentsViewModel(repository, SavedStateHandle(), "abcdefghijk").also(models::add)

    @Test fun translationIsOnDemandDeduplicatedAndTogglesWithoutLosingTheOriginal() = runTest {
        val repository = Repository()
        val gate = CompletableDeferred<String>()
        repository.translate = { gate.await() }
        val vm = model(repository)
        advanceUntilIdle()
        assertTrue(repository.requests.isEmpty())
        val original = vm.thread()
        val action = CommentAction.Translate(original.id, language = "zh-CN")
        vm.onAction(action)
        vm.onAction(action)
        runCurrent()
        assertEquals(1, repository.requests.size)
        assertTrue(vm.thread().translation!!.loading)
        assertEquals(original.body, vm.thread().body)
        gate.complete("Translated comment")
        advanceUntilIdle()
        assertTrue(vm.thread().translation!!.showing)
        assertEquals("Translated comment", vm.thread().translation!!.text)
        assertEquals(original.body, vm.thread().body)
        assertEquals(original.runs, vm.thread().runs)
        vm.onAction(action)
        assertFalse(vm.thread().translation!!.showing)
        vm.onAction(action)
        assertTrue(vm.thread().translation!!.showing)
        assertEquals(listOf(Triple(original.id, original.body, "zh-CN")), repository.requests)
        vm.dispose()
    }

    @Test fun aReplyUsesItsOwnOriginalAndNeverItsParentsCachedTranslation() = runTest {
        val repository = Repository()
        val vm = model(repository)
        advanceUntilIdle()
        val parent = vm.thread()
        val reply = parent.replies.first()
        vm.onAction(CommentAction.Translate(parent.id, language = "de"))
        advanceUntilIdle()
        vm.onAction(CommentAction.Translate(parent.id, reply.id, "de"))
        advanceUntilIdle()
        assertEquals(listOf(parent.body, reply.body), repository.requests.map { it.second })
        assertTrue(vm.thread().translation!!.showing)
        assertTrue(vm.thread().replies.first().translation!!.showing)
        assertEquals(reply.body, vm.thread().replies.first().body)
        vm.dispose()
    }

    @Test fun failuresAndBlankResponsesKeepTheOriginalAndAllowAnExplicitRetry() = runTest {
        val repository = Repository()
        val vm = model(repository)
        advanceUntilIdle()
        val original = vm.thread().body
        val action = CommentAction.Translate(vm.thread().id, language = "fr")
        for (failure in listOf<suspend () -> String>({ error("Unavailable") }, { "" })) {
            repository.translate = failure
            vm.onAction(action)
            advanceUntilIdle()
            assertTrue(vm.thread().translation!!.failed)
            assertFalse(vm.thread().translation!!.showing)
            assertEquals(original, vm.thread().body)
        }
        repository.translate = { "Traduction" }
        vm.onAction(action)
        advanceUntilIdle()
        assertEquals("Traduction", vm.thread().translation!!.text)
        assertEquals(3, repository.requests.size)
        vm.dispose()
    }

    @Test fun identityOrVideoChangesRejectEvenANonCooperativeLateTranslation() = runTest {
        for (sessionChange in listOf(true, false)) {
            val repository = Repository()
            val gate = CompletableDeferred<String>()
            repository.translate = { withContext(NonCancellable) { gate.await() } }
            val vm = model(repository)
            advanceUntilIdle()
            vm.onAction(CommentAction.Translate(vm.thread().id, language = "ja"))
            runCurrent()
            if (sessionChange) vm.refreshSession() else vm.selectVideo("lmnopqrstuv")
            runCurrent()
            gate.complete("Late translation")
            advanceUntilIdle()
            assertNull(vm.thread().translation)
            vm.dispose()
        }
    }

    @Test fun changingTheTargetLanguageDoesNotReuseThePreviousLanguage() = runTest {
        val repository = Repository()
        val vm = model(repository)
        advanceUntilIdle()
        val id = vm.thread().id
        vm.onAction(CommentAction.Translate(id, language = "fr"))
        advanceUntilIdle()
        vm.onAction(CommentAction.Translate(id, language = "zh-TW"))
        advanceUntilIdle()
        assertEquals(listOf("fr", "zh-TW"), repository.requests.map { it.third })
        assertEquals("zh-TW", vm.thread().translation!!.language)
        vm.dispose()
    }
}
