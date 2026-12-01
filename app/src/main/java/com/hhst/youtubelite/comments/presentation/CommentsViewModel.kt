package com.hhst.youtubelite.comments.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hhst.youtubelite.comments.domain.CommentAction
import com.hhst.youtubelite.comments.domain.CommentActions
import com.hhst.youtubelite.comments.domain.CommentMenuAction
import com.hhst.youtubelite.comments.domain.CommentMutation
import com.hhst.youtubelite.comments.domain.CommentNavigationRequest
import com.hhst.youtubelite.comments.domain.CommentReply
import com.hhst.youtubelite.comments.domain.CommentSort
import com.hhst.youtubelite.comments.domain.CommentTarget
import com.hhst.youtubelite.comments.domain.CommentThread
import com.hhst.youtubelite.comments.domain.CommentTranslation
import com.hhst.youtubelite.comments.domain.CommentsContent
import com.hhst.youtubelite.comments.domain.CommentsOverlay
import com.hhst.youtubelite.comments.domain.CommentsPage
import com.hhst.youtubelite.comments.domain.CommentsRepository
import com.hhst.youtubelite.comments.domain.CommentsUiState
import com.hhst.youtubelite.comments.domain.adjustedCommentCount
import com.hhst.youtubelite.core.AppNotice
import com.hhst.youtubelite.content.KeywordContent
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.diagnostics.writeFailureNotice
import com.hhst.youtubelite.post.domain.PostAuthorizationRequiredException
import com.hhst.youtubelite.post.domain.PostIdentity
import com.hhst.youtubelite.watch.domain.SignInRequiredException
import com.hhst.youtubelite.watch.domain.UnconfirmedActionException
import com.hhst.youtubelite.watch.domain.VideoRating
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class CommentsViewModel(
    private val repository: CommentsRepository,
    private val savedState: SavedStateHandle,
    initialTarget: CommentTarget,
    loadOnStart: Boolean = true,
) : ViewModel() {
    constructor(repository: CommentsRepository, savedState: SavedStateHandle, videoId: String, loadOnStart: Boolean = true) :
        this(repository, savedState, CommentTarget.Video(videoId), loadOnStart)
    private var loadsEnabled = loadOnStart

    fun startLoading() {
        if (loadsEnabled) return
        loadsEnabled = true
        load()
    }
    private var target: CommentTarget = when (savedState.get<String>("commentsTargetKind")) {
        "post" -> CommentTarget.Post(PostIdentity(
            savedState.get<String>("commentsTargetChannel").orEmpty(), savedState.get<String>("commentsTargetId").orEmpty()))
        "video" -> CommentTarget.Video(savedState.get<String>("commentsTargetId").orEmpty())
        else -> savedState.get<String>(KEY_VIDEO)?.let { CommentTarget.Video(it) } ?: initialTarget
    }
    private val sort = runCatching {
        CommentSort.valueOf(savedState.get<String>(KEY_SORT) ?: CommentSort.Top.name)
    }.getOrDefault(CommentSort.Top)
    private val expanded = savedState.get<ArrayList<String>>(KEY_EXPANDED)?.toSet() ?: emptySet()
    private var videoId = (target as? CommentTarget.Video)?.id.orEmpty()
    private val restoredOverlay: CommentsOverlay = when (savedState.get<String>(KEY_OVERLAY)) {
        "sort" -> CommentsOverlay.SortMenu
        "thread" -> savedState.get<String>(KEY_THREAD)?.let { CommentsOverlay.ThreadMenu(it) }
        "reply" -> {
            val thread = savedState.get<String>(KEY_THREAD)
            val reply = savedState.get<String>(KEY_REPLY)
            if (thread != null && reply != null) CommentsOverlay.ReplyMenu(thread, reply) else null
        }
        "composer" -> CommentsOverlay.Composer(
            threadId = savedState.get<String>(KEY_THREAD),
            replyId = savedState.get<String>(KEY_REPLY),
            editing = savedState.get<Boolean>(KEY_EDITING) == true,
        )
        "delete" -> savedState.get<String>(KEY_THREAD)?.let {
            CommentsOverlay.DeleteConfirm(it, savedState.get<String>(KEY_REPLY))
        }
        else -> null
    } ?: CommentsOverlay.None
    private val draft = savedState.get<String>(KEY_DRAFT).orEmpty()

    private val _state = MutableStateFlow(
        CommentsUiState(
            videoId = this.videoId, target = target, sort = sort, expanded = expanded,
            overlay = restoredOverlay,
            draft = draft.takeIf { restoredOverlay is CommentsOverlay.Composer }.orEmpty(),
            supportedMenuActions = (repository as? CommentActions)?.supportedMenuActions ?: CommentMenuAction.entries.toSet(),
            translationAvailable = repository.supportsTranslation,
        ),
    )
    val uiState = _state.asStateFlow()

    private val navigation = Channel<CommentNavigationRequest>(Channel.BUFFERED)
    val navigationRequests = navigation.receiveAsFlow()

    private val notices = Channel<AppNotice>(Channel.BUFFERED)
    val actionNotices = notices.receiveAsFlow()
    private val authorizations = Channel<Unit>(Channel.BUFFERED)
    val authorizationRequests = authorizations.receiveAsFlow()
    private var actionJob: Job? = null
    private val actions = repository as? CommentActions

    private var loadJob: Job? = null
    private var pageJob: Job? = null
    private var generation = 0
    /** Identity epoch: bumped on every session change, captured by in-flight writes. */
    private var sessionGeneration = 0L
    private var authorizationRefreshFailed = false
    private val replyJobs = mutableMapOf<String, Job>()
    private val translationJobs = mutableMapOf<String, Job>()
    private val consumedCursors = mutableSetOf<String>()
    /** Pause automatic pagination when distinct cursors keep returning no new comments. */
    private var emptyAppends = 0
    private val repliesStarted = mutableSetOf<String>()
    private val replyCursors = mutableMapOf<String, MutableSet<String>>()
    /** The first read was cancelled while the panel was closed; the next open restarts it. */
    private var firstLoadCancelled = false
    private var keywordRevision = KeywordFilters.state.value.revision

    init {
        when (val content = this.target) {
            is CommentTarget.Video -> {
                savedState["commentsTargetKind"] = "video"
                savedState["commentsTargetId"] = content.id
            }
            is CommentTarget.Post -> {
                savedState["commentsTargetKind"] = "post"
                savedState["commentsTargetId"] = content.identity.postId
                savedState["commentsTargetChannel"] = content.identity.channelId
            }
        }
        savedState[KEY_VIDEO] = this.videoId
        savedState[KEY_SORT] = sort.name
        savedState[KEY_EXPANDED] = ArrayList(expanded)
        persistOverlay(restoredOverlay)
        load()
        viewModelScope.launch {
            KeywordFilters.state.collect { state ->
                if (state.revision != keywordRevision) {
                    keywordRevision = state.revision
                    val visible = (_state.value.content as? CommentsContent.Ready)?.threads.orEmpty().mapNotNull(KeywordContent::thread)
                    overlay(visibleOverlay(_state.value.overlay, visible))
                    savedState[KEY_LOADED] = 0
                    load()
                }
            }
        }
    }

    fun selectVideo(id: String) {
        if (target == CommentTarget.Video(id)) return
        actionJob?.cancel()
        target = CommentTarget.Video(id)
        videoId = id
        savedState["commentsTargetKind"] = "video"
        savedState["commentsTargetId"] = id
        savedState[KEY_VIDEO] = id
        savedState[KEY_EXPANDED] = arrayListOf<String>()
        savedState[KEY_SORT] = CommentSort.Top.name
        savedState[KEY_DRAFT] = ""
        savedState[KEY_LOADED] = 0
        _state.value = CommentsUiState(videoId = id, target = target,
            supportedMenuActions = actions?.supportedMenuActions ?: CommentMenuAction.entries.toSet(),
            translationAvailable = repository.supportsTranslation)
        persistOverlay(CommentsOverlay.None)
        load()
    }

    fun refreshSession() {
        sessionGeneration++
        actionJob?.cancel()
        savedState[KEY_DRAFT] = ""
        savedState[KEY_LOADED] = 0
        overlay(CommentsOverlay.None)
        _state.update { it.copy(actionPending = false, pendingAction = null, draft = "") }
        load()
    }

    /** Web authorization does not change the account or discard the pending comment draft. */
    fun refreshAuthorization() {
        sessionGeneration++
        cancelTranslations()
        actionJob?.cancel()
        _state.update { it.copy(actionPending = false, pendingAction = null) }
        val retained = _state.value.content as? CommentsContent.Ready
        if (retained == null) { load(); return }
        // Restore all loaded pages before publishing; a first-page replacement would clamp a deep viewport to the top.
        loadJob?.cancel()
        pageJob?.cancel()
        replyJobs.values.forEach(Job::cancel)
        replyJobs.clear()
        repliesStarted.clear()
        replyCursors.clear()
        consumedCursors.clear()
        emptyAppends = 0
        authorizationRefreshFailed = false
        val requestGeneration = ++generation
        val requestedSort = _state.value.sort
        _state.update { it.copy(refreshing = true, content = retained.copy(loadingMore = false, nextCursor = null,
            threads = retained.threads.map { thread -> thread.copy(repliesNextCursor = null,
                repliesLoading = false, repliesFailed = false) })) }
        loadJob = viewModelScope.launch {
            try {
                val threads = linkedMapOf<String, CommentThread>()
                val visited = mutableSetOf<String>()
                var cursor: String? = null
                var first: CommentsPage? = null
                var emptyPages = 0
                do {
                    val page = repository.comments(target, requestedSort, cursor)
                    currentCoroutineContext().ensureActive()
                    if (requestGeneration != generation) return@launch
                    if (first == null) first = page
                    val previousSize = threads.size
                    page.threads.mapNotNull(KeywordContent::thread).forEach { threads[it.id] = it }
                    emptyPages = if (threads.size > previousSize) 0 else emptyPages + 1
                    cursor?.let(consumedCursors::add)
                    cursor = page.nextCursor?.takeIf { visited.add(it) }
                } while (cursor != null && threads.size < retained.threads.size && emptyPages < MAX_EMPTY_APPENDS)
                val opening = requireNotNull(first)
                val content = when {
                    opening.turnedOff -> CommentsContent.Disabled
                    threads.isEmpty() && cursor == null -> CommentsContent.Empty
                    else -> CommentsContent.Ready(threads.values.toList(), cursor)
                }
                savedState[KEY_LOADED] = threads.size
                if (opening.sortFallback && requestedSort == CommentSort.Newest) {
                    savedState[KEY_SORT] = CommentSort.Top.name
                    _state.update { it.copy(sort = CommentSort.Top) }
                    notices.send(AppNotice.Message("Newest comments aren't offered here. Showing top comments."))
                }
                _state.update { it.copy(content = content, refreshing = false,
                    total = if (content == CommentsContent.Empty) "0" else opening.total) }
                _state.value.expanded.forEach { requestReplies(it) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (requestGeneration == generation) {
                    authorizationRefreshFailed = true
                    recordCommentsReadFailure(CommentsReadStage.AUTHORIZATION_REFRESH, requestedSort, error)
                    notices.send(writeFailureNotice("comments_refresh", error))
                }
            } finally {
                if (requestGeneration == generation) _state.update { it.copy(refreshing = false) }
            }
        }
    }

    fun onAction(action: CommentAction) {
        startLoading()
        if (_state.value.actionPending && action !is CommentAction.ToggleReplies && action !is CommentAction.LoadMoreReplies &&
            action != CommentAction.LoadMore && action !is CommentAction.OpenAuthor && action !is CommentAction.OpenLink) return
        when (action) {
            CommentAction.Retry -> {
                val content = _state.value.content
                if (content is CommentsContent.Ready && content.loadMoreFailed) loadMore() else load()
            }
            CommentAction.LoadMore -> loadMore()
            is CommentAction.SelectSort -> {
                overlay(CommentsOverlay.None)
                selectSort(action.sort)
            }
            CommentAction.OpenSortMenu -> overlay(CommentsOverlay.SortMenu)
            CommentAction.CloseMenu -> when (_state.value.overlay) {
                is CommentsOverlay.Composer -> closeComposer()
                is CommentsOverlay.DeleteConfirm -> overlay(CommentsOverlay.None)
                else -> overlay(CommentsOverlay.None)
            }
            is CommentAction.MenuAction -> selectMenuAction(action.action)
            is CommentAction.ToggleReplies -> toggleReplies(action.commentId)
            is CommentAction.LoadMoreReplies -> loadMoreReplies(action.commentId)
            CommentAction.Compose -> openComposer(null, null, editing = false)
            is CommentAction.DraftChanged -> {
                if (_state.value.overlay !is CommentsOverlay.Composer || _state.value.actionPending) return
                savedState[KEY_DRAFT] = action.text
                _state.update { it.copy(draft = action.text) }
            }
            CommentAction.SubmitDraft -> submitDraft()
            CommentAction.DismissComposer -> closeComposer()
            is CommentAction.RequestDelete -> {
                if (!owned(action.threadId, action.commentId)) return
                overlay(CommentsOverlay.DeleteConfirm(
                    action.threadId, action.commentId.takeUnless { it == action.threadId },
                ))
            }
            CommentAction.ConfirmDelete -> confirmDelete()
            CommentAction.CancelDelete -> overlay(CommentsOverlay.None)
            is CommentAction.LikeThread -> rate(action.commentId, VideoRating.Like)
            is CommentAction.DislikeThread -> rate(action.commentId, VideoRating.Dislike)
            is CommentAction.ReportThread -> dispatch(
                CommentNavigationRequest.ReportComment(target, action.commentId, action.commentId),
            )
            is CommentAction.OpenThreadMenu -> {
                overlay(CommentsOverlay.ThreadMenu(action.commentId))
                navigation.trySend(CommentNavigationRequest.OpenCommentMenu(target, action.commentId))
            }
            is CommentAction.OpenAuthor -> navigation.trySend(CommentNavigationRequest.OpenAuthor(action.channelId))
            is CommentAction.OpenLink -> navigation.trySend(CommentNavigationRequest.OpenLink(action.link))
            is CommentAction.Translate -> translate(action)
            is CommentAction.Reply -> openComposer(
                action.threadId,
                action.commentId.takeUnless { it == action.threadId },
                editing = false,
            )
            is CommentAction.LikeReply -> rate(action.replyId, VideoRating.Like)
            is CommentAction.DislikeReply -> rate(action.replyId, VideoRating.Dislike)
            is CommentAction.ReportReply -> dispatch(
                CommentNavigationRequest.ReportComment(target, action.commentId, action.replyId),
            )
            is CommentAction.OpenReplyMenu -> {
                overlay(CommentsOverlay.ReplyMenu(action.commentId, action.replyId))
                navigation.trySend(CommentNavigationRequest.OpenReplyMenu(target, action.commentId, action.replyId))
            }
        }
    }

    /** Owner-only rows open a local composer or confirmation and never mutate the fixture. */
    private fun selectMenuAction(action: CommentMenuAction) {
        val current = uiState.value.overlay
        val threadId: String
        val replyId: String?
        val owned: Boolean
        val body: String
        when (current) {
            is CommentsOverlay.ThreadMenu -> {
                val thread = findThread(current.threadId) ?: return
                threadId = thread.id
                replyId = null
                owned = thread.ownedByViewer
                body = thread.body
            }
            is CommentsOverlay.ReplyMenu -> {
                val thread = findThread(current.threadId) ?: return
                val reply = thread.replies.firstOrNull { it.id == current.replyId } ?: return
                threadId = thread.id
                replyId = reply.id
                owned = reply.ownedByViewer
                body = reply.body
            }
            else -> return
        }
        if (action.ownerOnly && !owned) return
        when (action) {
            CommentMenuAction.Reply -> openComposer(threadId, replyId, editing = false)
            CommentMenuAction.Report -> {
                overlay(CommentsOverlay.None)
                dispatch(
                    CommentNavigationRequest.ReportComment(target, threadId, replyId ?: threadId),
                )
            }
            CommentMenuAction.Edit -> openComposer(threadId, replyId, editing = true, initial = body)
            CommentMenuAction.Delete -> {
                overlay(CommentsOverlay.None)
                overlay(CommentsOverlay.DeleteConfirm(threadId, replyId))
            }
        }
    }

    private fun findThread(threadId: String): CommentThread? =
        (_state.value.content as? CommentsContent.Ready)?.threads?.firstOrNull { it.id == threadId }

    private fun translate(action: CommentAction.Translate) {
        if (!repository.supportsTranslation || translationJobs[action.commentId]?.isActive == true ||
            !Regex("[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8}){0,3}").matches(action.language)) return
        val thread = findThread(action.threadId) ?: return
        val reply = if (action.commentId == thread.id) null
            else thread.replies.firstOrNull { it.id == action.commentId } ?: return
        val body = reply?.body ?: thread.body
        if (body.isBlank()) return
        val previous = (if (reply == null) thread.translation else reply.translation)
            ?.takeIf { it.language == action.language }
        if (previous?.text != null) {
            updateTranslation(action, body, previous.copy(showing = !previous.showing))
            return
        }
        val currentTarget = target
        val currentSession = sessionGeneration
        val currentLoad = generation
        updateTranslation(action, body, CommentTranslation(action.language, loading = true))
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val text = repository.translate(currentTarget, action.commentId, body, action.language)
                currentCoroutineContext().ensureActive()
                if (currentTarget != target || currentSession != sessionGeneration || currentLoad != generation) return@launch
                check(text.isNotBlank()) { "empty_comment_translation" }
                updateTranslation(action, body, CommentTranslation(action.language, text = text, showing = true))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (currentTarget == target && currentSession == sessionGeneration && currentLoad == generation)
                    updateTranslation(action, body, CommentTranslation(action.language, failed = true))
            } finally {
                if (translationJobs[action.commentId] === currentCoroutineContext()[Job])
                    translationJobs.remove(action.commentId)
            }
        }
        translationJobs[action.commentId] = job
        job.start()
    }

    private fun updateTranslation(action: CommentAction.Translate, body: String, value: CommentTranslation) {
        updateThread(action.threadId) { thread ->
            if (thread.id == action.commentId) {
                if (thread.body == body) thread.copy(translation = value) else thread
            } else thread.copy(replies = thread.replies.map { reply ->
                if (reply.id == action.commentId && reply.body == body) reply.copy(translation = value) else reply
            })
        }
    }

    private fun cancelTranslations(clear: Boolean = true) {
        translationJobs.values.forEach(Job::cancel)
        translationJobs.clear()
        fun settled(value: CommentTranslation?) = if (clear) null else value?.copy(loading = false)
        _state.update { state ->
            val content = state.content as? CommentsContent.Ready ?: return@update state
            state.copy(content = content.copy(threads = content.threads.map { thread ->
                thread.copy(translation = settled(thread.translation),
                    replies = thread.replies.map { it.copy(translation = settled(it.translation)) })
            }))
        }
    }

    private fun owned(threadId: String, commentId: String): Boolean {
        val thread = findThread(threadId) ?: return false
        if (commentId == threadId) return thread.ownedByViewer
        return thread.replies.firstOrNull { it.id == commentId }?.ownedByViewer == true
    }

    private fun openComposer(
        threadId: String?,
        replyId: String?,
        editing: Boolean,
        initial: String = "",
    ) {
        savedState[KEY_DRAFT] = initial
        _state.update { it.copy(draft = initial) }
        overlay(CommentsOverlay.Composer(threadId, replyId, editing))
    }

    private fun closeComposer() {
        if (_state.value.actionPending) return
        savedState[KEY_DRAFT] = ""
        _state.update { it.copy(draft = "") }
        overlay(CommentsOverlay.None)
    }

    private fun submitDraft() {
        val composer = _state.value.overlay as? CommentsOverlay.Composer ?: return
        val body = _state.value.draft.trim()
        if (body.isEmpty()) return
        val threadId = composer.threadId
        val commentId = composer.replyId ?: threadId
        if (threadId == null || commentId == null) {
            dispatch(CommentNavigationRequest.SubmitComment(target, body))
        } else if (composer.editing) {
            dispatch(CommentNavigationRequest.EditComment(target, threadId, commentId, body))
        } else {
            dispatch(CommentNavigationRequest.SubmitReply(target, threadId, commentId, body))
        }
        if (actions == null) closeComposer()
    }

    private fun confirmDelete() {
        val confirm = _state.value.overlay as? CommentsOverlay.DeleteConfirm ?: return
        dispatch(
            CommentNavigationRequest.DeleteComment(
                target, confirm.threadId, confirm.replyId ?: confirm.threadId,
            ),
        )
        if (actions == null) overlay(CommentsOverlay.None)
    }

    private fun rate(id: String, selected: VideoRating) {
        val threads = (_state.value.content as? CommentsContent.Ready)?.threads ?: return
        val previous = threads.firstNotNullOfOrNull { thread ->
            if (thread.id == id) thread.rating else thread.replies.firstOrNull { it.id == id }?.rating
        } ?: return
        val desired = if (previous == selected) VideoRating.None else selected
        dispatch(if (selected == VideoRating.Like) CommentNavigationRequest.LikeComment(target, id, desired, previous)
            else CommentNavigationRequest.DislikeComment(target, id, desired, previous))
    }

    private fun dispatch(request: CommentNavigationRequest) {
        val service = actions ?: run { navigation.trySend(request); return }
        if (_state.value.actionPending) return
        if (authorizationRefreshFailed) refreshAuthorization()
        val requestedTarget = target
        val closesEditor = request is CommentNavigationRequest.SubmitComment ||
            request is CommentNavigationRequest.SubmitReply || request is CommentNavigationRequest.EditComment ||
            request is CommentNavigationRequest.DeleteComment
        val optimisticRating = captureAndApplyOptimisticRating(request)
        _state.update { it.copy(actionPending = true, pendingAction = request) }
        // The write is bound to the identity it started under: a result from a switched session must not publish into it.
        val requestSession = sessionGeneration
        val opening = loadJob
        fun stale() = sessionGeneration != requestSession || target != requestedTarget
        fun rollbackOptimistic() {
            if (optimisticRating != null && !stale()) {
                _state.update { state ->
                    if (state.content === optimisticRating.optimisticContent) {
                        state.copy(content = optimisticRating.previousContent)
                    } else {
                        val ready = state.content as? CommentsContent.Ready ?: return@update state
                        val restored = ready.threads.map { thread ->
                            if (thread.id == optimisticRating.id) thread.copy(rating = optimisticRating.previousRating, likes = optimisticRating.previousLikes)
                            else if (thread.replies.any { it.id == optimisticRating.id }) thread.copy(replies = thread.replies.map { reply ->
                                if (reply.id == optimisticRating.id) reply.copy(rating = optimisticRating.previousRating, likes = optimisticRating.previousLikes) else reply
                            }) else thread
                        }
                        state.copy(content = ready.copy(threads = restored))
                    }
                }
            }
        }
        actionJob = viewModelScope.launch {
            try {
                opening?.join()
                currentCoroutineContext().ensureActive()
                if (stale()) return@launch
                if (authorizationRefreshFailed) throw UnconfirmedActionException()
                val mutation = service.perform(request)
                currentCoroutineContext().ensureActive()
                if (stale()) return@launch
                applyMutation(request, mutation, optimisticAlreadyApplied = optimisticRating != null)
                _state.update { it.copy(actionPending = false, pendingAction = null) }
                if (closesEditor) closeComposer()
            } catch (cancelled: CancellationException) {
                rollbackOptimistic()
                throw cancelled
            }
            catch (_: PostAuthorizationRequiredException) {
                rollbackOptimistic()
                if (!stale()) authorizations.send(Unit)
            }
            catch (_: SignInRequiredException) { rollbackOptimistic(); if (!stale()) notices.send(AppNotice.SignIn) }
            catch (_: UnsupportedOperationException) { rollbackOptimistic(); if (!stale()) notices.send(AppNotice.Message("This action is not available.")) }
            catch (error: Exception) {
                rollbackOptimistic()
                if (!stale()) notices.send(writeFailureNotice(
                    "comment_${request::class.simpleName.orEmpty()}", error))
            }
            finally { if (!stale()) _state.update { it.copy(actionPending = false, pendingAction = null) } }
        }
    }

    private data class OptimisticRatingRollback(
        val id: String,
        val previousRating: VideoRating,
        val previousLikes: String,
        val previousContent: CommentsContent.Ready,
        val optimisticContent: CommentsContent.Ready,
    )

    private fun captureAndApplyOptimisticRating(request: CommentNavigationRequest): OptimisticRatingRollback? {
        val (id, desired) = when (request) {
            is CommentNavigationRequest.LikeComment -> request.commentId to request.rating
            is CommentNavigationRequest.DislikeComment -> request.commentId to request.rating
            else -> return null
        }
        val ready = _state.value.content as? CommentsContent.Ready ?: return null
        val baseline = ready.threads.firstNotNullOfOrNull { thread ->
            if (thread.id == id) thread.rating to thread.likes
            else thread.replies.firstOrNull { it.id == id }?.let { it.rating to it.likes }
        } ?: return null
        val (previousRating, previousLikes) = baseline
        val optimisticLikes = adjustedCommentCount(
            previousLikes,
            (if (desired == VideoRating.Like) 1 else 0) - (if (previousRating == VideoRating.Like) 1 else 0),
        )
        val updatedThreads = ready.threads.map { thread ->
            if (thread.id == id) thread.copy(rating = desired, likes = optimisticLikes)
            else if (thread.replies.any { it.id == id }) thread.copy(replies = thread.replies.map { reply ->
                if (reply.id == id) reply.copy(rating = desired, likes = optimisticLikes) else reply
            }) else thread
        }
        val optimisticContent = ready.copy(threads = updatedThreads)
        _state.update { state ->
            if (state.content === ready) state.copy(content = optimisticContent) else state
        }
        return OptimisticRatingRollback(id, previousRating, previousLikes, ready, optimisticContent)
    }

    /** Apply the confirmed change to the current list, preserving pagination and replies loaded during the write. */
    private fun applyMutation(
        request: CommentNavigationRequest,
        mutation: CommentMutation,
        optimisticAlreadyApplied: Boolean = false,
    ) {
        val changed = mutation.comment
        _state.update { state ->
            val ready = state.content as? CommentsContent.Ready
            var threads = ready?.threads.orEmpty()
            var expanded = state.expanded
            var total = state.total
            fun updateComment(id: String, transform: (VideoRating, String) -> Pair<VideoRating, String>) {
                threads = threads.map { thread ->
                    if (thread.id == id) {
                        val (rating, likes) = transform(thread.rating, thread.likes)
                        thread.copy(rating = rating, likes = likes)
                    } else if (thread.replies.any { it.id == id }) thread.copy(replies = thread.replies.map { reply ->
                        if (reply.id != id) reply else {
                            val (rating, likes) = transform(reply.rating, reply.likes)
                            reply.copy(rating = rating, likes = likes)
                        }
                    }) else thread
                }
            }
            when (request) {
                is CommentNavigationRequest.LikeComment, is CommentNavigationRequest.DislikeComment -> {
                    val id = when (request) {
                        is CommentNavigationRequest.LikeComment -> request.commentId
                        is CommentNavigationRequest.DislikeComment -> request.commentId
                        else -> error("Not a rating")
                    }
                    val desired = when (request) {
                        is CommentNavigationRequest.LikeComment -> request.rating
                        is CommentNavigationRequest.DislikeComment -> request.rating
                        else -> error("Not a rating")
                    }
                    updateComment(id) { previous, likes ->
                        val authoritative = changed?.takeIf { it.id == id }
                        if (optimisticAlreadyApplied && authoritative == null) {
                            desired to likes
                        } else {
                            val rating = authoritative?.rating ?: desired
                            val count = authoritative?.likes ?: adjustedCommentCount(likes,
                                (if (rating == VideoRating.Like) 1 else 0) - (if (previous == VideoRating.Like) 1 else 0))
                            rating to count
                        }
                    }
                }
                is CommentNavigationRequest.DeleteComment -> {
                    if (request.threadId == request.commentId) {
                        threads = threads.filterNot { it.id == request.commentId }
                        expanded -= request.threadId
                        total = adjustedCommentCount(total, -1)
                    } else threads = threads.map { thread ->
                        if (thread.id != request.threadId) thread else thread.copy(
                            replies = thread.replies.filterNot { it.id == request.commentId }, replyCount = (thread.replyCount - 1).coerceAtLeast(0))
                    }
                }
                is CommentNavigationRequest.EditComment -> {
                    threads = threads.map { thread ->
                        if (thread.id != request.threadId) thread
                        else if (request.commentId == thread.id) thread.copy(body = changed?.body ?: request.body, runs = changed?.runs.orEmpty())
                        else thread.copy(replies = thread.replies.map {
                            if (it.id == request.commentId) it.copy(body = changed?.body ?: request.body, runs = changed?.runs.orEmpty()) else it
                        })
                    }
                }
                is CommentNavigationRequest.SubmitComment -> if (changed != null) {
                    threads = listOf(changed) + threads.filterNot { it.id == changed.id }
                    total = adjustedCommentCount(total, 1)
                }
                is CommentNavigationRequest.SubmitReply -> {
                    threads = threads.map { thread ->
                        if (thread.id != request.threadId) thread else thread.copy(replyCount = thread.replyCount + 1,
                            replies = if (changed == null) thread.replies else (thread.replies + CommentReply(changed.id,
                                changed.author, changed.age, changed.body, changed.likes, changed.authorChannelId,
                                changed.ownedByViewer, changed.runs, changed.rating)).distinctBy { it.id })
                    }
                    if (changed != null) expanded += request.threadId
                }
                else -> Unit // Reporting does not change the visible conversation.
            }
            threads = threads.mapNotNull(KeywordContent::thread)
            val content = when {
                threads.isNotEmpty() -> (ready ?: CommentsContent.Ready(emptyList())).copy(threads = threads)
                ready != null && ready.nextCursor != null -> ready.copy(threads = threads)
                ready != null -> CommentsContent.Empty
                else -> state.content
            }
            state.copy(content = content, expanded = expanded.intersect(threads.map { it.id }.toSet()), total = total,
                overlay = visibleOverlay(state.overlay, threads))
        }
        val state = _state.value
        savedState[KEY_EXPANDED] = ArrayList(state.expanded)
        savedState[KEY_LOADED] = (state.content as? CommentsContent.Ready)?.threads?.size ?: 0
        if (changed == null && (request is CommentNavigationRequest.SubmitComment || request is CommentNavigationRequest.SubmitReply))
            notices.trySend(AppNotice.Message("Comment posted."))
        if (request is CommentNavigationRequest.ReportComment) notices.trySend(AppNotice.Message("Comment reported."))
    }

    private fun overlay(next: CommentsOverlay) {
        _state.update { it.copy(overlay = next) }
        persistOverlay(next)
    }

    private fun persistOverlay(overlay: CommentsOverlay) {
        when (overlay) {
            CommentsOverlay.SortMenu -> {
                savedState[KEY_OVERLAY] = "sort"
                clearOverlayIds()
            }
            is CommentsOverlay.ThreadMenu -> {
                savedState[KEY_OVERLAY] = "thread"
                savedState[KEY_THREAD] = overlay.threadId
                savedState.remove<String>(KEY_REPLY)
            }
            is CommentsOverlay.ReplyMenu -> {
                savedState[KEY_OVERLAY] = "reply"
                savedState[KEY_THREAD] = overlay.threadId
                savedState[KEY_REPLY] = overlay.replyId
            }
            is CommentsOverlay.Composer -> {
                savedState[KEY_OVERLAY] = "composer"
                if (overlay.threadId == null) savedState.remove<String>(KEY_THREAD)
                else savedState[KEY_THREAD] = overlay.threadId
                if (overlay.replyId == null) savedState.remove<String>(KEY_REPLY)
                else savedState[KEY_REPLY] = overlay.replyId
                savedState[KEY_EDITING] = overlay.editing
            }
            is CommentsOverlay.DeleteConfirm -> {
                savedState[KEY_OVERLAY] = "delete"
                savedState[KEY_THREAD] = overlay.threadId
                if (overlay.replyId == null) savedState.remove<String>(KEY_REPLY)
                else savedState[KEY_REPLY] = overlay.replyId
            }
            CommentsOverlay.None -> {
                savedState[KEY_OVERLAY] = "none"
                clearOverlayIds()
            }
        }
    }

    private fun clearOverlayIds() {
        savedState.remove<String>(KEY_THREAD)
        savedState.remove<String>(KEY_REPLY)
        savedState.remove<Boolean>(KEY_EDITING)
    }

    private fun selectSort(next: CommentSort) {
        if (next == _state.value.sort) return
        savedState[KEY_SORT] = next.name
        savedState[KEY_LOADED] = 0
        _state.update { it.copy(sort = next) }
        load()
    }

    private fun toggleReplies(commentId: String) {
        val current = _state.value.expanded
        val next = if (commentId in current && findThread(commentId)?.repliesFailed != true) current - commentId else current + commentId
        savedState[KEY_EXPANDED] = ArrayList(next)
        _state.update { it.copy(expanded = next) }
        requestReplies(commentId, next)
    }

    /** Expansion auto-fetches only the first replies page; further pages are explicit. */
    private fun requestReplies(commentId: String, next: Set<String> = _state.value.expanded) {
        if (authorizationRefreshFailed) { refreshAuthorization(); return }
        if (_state.value.refreshing) return
        val thread = findThread(commentId) ?: return
        if (commentId !in next || replyJobs[commentId]?.isActive == true) return
        if (!thread.canLoadReplies) return
        if (thread.repliesFailed) {
            // Retry exactly the page that failed, not the whole thread.
            fetchReplies(commentId, thread.repliesNextCursor)
            return
        }
        if (thread.replies.isNotEmpty() || commentId in repliesStarted) return
        repliesStarted += commentId
        fetchReplies(commentId, null)
    }

    private fun loadMoreReplies(commentId: String) {
        if (authorizationRefreshFailed) { refreshAuthorization(); return }
        if (_state.value.refreshing) return
        val thread = findThread(commentId) ?: return
        if (commentId !in _state.value.expanded) return
        val cursor = thread.repliesNextCursor ?: return
        if (replyJobs[commentId]?.isActive == true) return
        fetchReplies(commentId, cursor)
    }

    private fun fetchReplies(commentId: String, cursor: String?) {
        val thread = findThread(commentId) ?: return
        val requestGeneration = generation
        updateThread(commentId) { it.copy(repliesLoading = true, repliesFailed = false) }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = currentCoroutineContext()[Job]
            try {
                val page = repository.repliesPage(target, thread, cursor)
                currentCoroutineContext().ensureActive()
                if (requestGeneration != generation) return@launch
                // A repeated or self-pointing cursor ends the thread instead of looping.
                val visited = replyCursors.getOrPut(commentId) { mutableSetOf() }
                (cursor ?: thread.replyKey)?.let(visited::add)
                val nextCursor = page.nextCursor?.takeUnless { it == cursor || !visited.add(it) }
                // Publishing an idle row permits the next user action immediately.
                if (replyJobs[commentId] !== currentJob) return@launch
                replyJobs.remove(commentId)
                updateThread(commentId) { current ->
                    current.copy(
                        replies = (current.replies + page.replies).distinctBy { it.id },
                        repliesNextCursor = nextCursor,
                        repliesLoading = false,
                        repliesFailed = false,
                    )
                }
            } catch (cancelled: CancellationException) {
                if (requestGeneration == generation && replyJobs[commentId] === currentJob) repliesStarted -= commentId
                throw cancelled
            } catch (error: Exception) {
                if (requestGeneration == generation && replyJobs[commentId] === currentJob) {
                    recordCommentsReadFailure(if (cursor == null) CommentsReadStage.INITIAL_REPLIES
                        else CommentsReadStage.CONTINUATION_REPLIES, _state.value.sort, error)
                    replyJobs.remove(commentId)
                    updateThread(commentId) { it.copy(repliesLoading = false, repliesFailed = true) }
                }
            } finally {
                if (requestGeneration == generation && replyJobs[commentId] === currentJob) {
                    replyJobs.remove(commentId)
                    updateThread(commentId) { it.copy(repliesLoading = false) }
                }
            }
        }
        replyJobs[commentId] = job
        job.start()
    }

    private fun updateThread(id: String, transform: (CommentThread) -> CommentThread) {
        _state.update { state ->
            val content = state.content as? CommentsContent.Ready ?: return@update state
            val threads = content.threads.map { if (it.id == id) transform(it) else it }.mapNotNull(KeywordContent::thread)
            state.copy(content = content.copy(threads = threads), overlay = visibleOverlay(state.overlay, threads),
                expanded = state.expanded.intersect(threads.map { it.id }.toSet()))
        }
    }

    private fun load() {
        if (!loadsEnabled) return
        cancelTranslations()
        authorizationRefreshFailed = false
        replyJobs.values.forEach(Job::cancel)
        replyJobs.clear()
        repliesStarted.clear()
        replyCursors.clear()
        consumedCursors.clear()
        emptyAppends = 0
        loadJob?.cancel()
        pageJob?.cancel()
        val requestGeneration = ++generation
        val requestedSort = _state.value.sort
        firstLoadCancelled = false
        // Read the restore target before the first page overwrites it with its own size.
        val restoreTarget = savedState.get<Int>(KEY_LOADED) ?: 0
        _state.update { it.copy(content = CommentsContent.Loading, refreshing = false) }
        loadJob = viewModelScope.launch {
            // The first page publishes immediately; restore then walks forward, never blocking the first paint.
            if (!fetchPage(null, requestedSort, requestGeneration, firstPage = true)) return@launch
            while (requestGeneration == generation) {
                val ready = _state.value.content as? CommentsContent.Ready ?: break
                if (ready.threads.size >= restoreTarget) break
                val cursor = ready.nextCursor ?: break
                if (!fetchPage(cursor, requestedSort, requestGeneration, firstPage = false)) break
            }
        }
    }

    /** Returns false when the caller's walk must stop: a failure (state already carries it) or a stale generation. */
    private suspend fun fetchPage(cursor: String?, sort: CommentSort, requestGeneration: Int, firstPage: Boolean): Boolean {
        if (requestGeneration != generation) return false
        if (cursor != null && cursor in consumedCursors) {
            // A→B→A cursor loop: close the list instead of refetching forever.
            _state.update { state ->
                (state.content as? CommentsContent.Ready)?.let { state.copy(content = it.copy(nextCursor = null)) } ?: state
            }
            return false
        }
        val page = try {
            repository.comments(target, sort, cursor).let { it.copy(threads = it.threads.mapNotNull(KeywordContent::thread)) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (requestGeneration != generation) return false
            recordCommentsReadFailure(if (firstPage) CommentsReadStage.INITIAL else CommentsReadStage.CONTINUATION, sort, error)
            _state.update { state ->
                val ready = state.content as? CommentsContent.Ready
                if (ready != null) state.copy(content = ready.copy(loadingMore = false, loadMoreFailed = true))
                else state.copy(content = CommentsContent.Failed)
            }
            return false
        }
        currentCoroutineContext().ensureActive()
        if (requestGeneration != generation) return false
        cursor?.let(consumedCursors::add)
        if (firstPage && page.sortFallback && sort == CommentSort.Newest) {
            savedState[KEY_SORT] = CommentSort.Top.name
            _state.update { it.copy(sort = CommentSort.Top) }
            notices.send(AppNotice.Message("Newest comments aren't offered here. Showing top comments."))
        }
        if (firstPage) {
            val content = when {
                page.turnedOff -> CommentsContent.Disabled
                page.threads.isEmpty() && page.nextCursor == null -> CommentsContent.Empty
                else -> CommentsContent.Ready(page.threads.distinctBy { it.id }, page.nextCursor)
            }
            savedState[KEY_LOADED] = page.threads.size
            _state.update { it.copy(content = content, total = if (content == CommentsContent.Empty) "0" else page.total) }
            _state.value.expanded.forEach { requestReplies(it) }
        } else {
            val ready = _state.value.content as? CommentsContent.Ready ?: return false
            val threads = (ready.threads + page.threads).distinctBy { it.id }
            val nextCursor = page.nextCursor?.takeUnless { it in consumedCursors }
            emptyAppends = if (threads.size > ready.threads.size) 0 else emptyAppends + 1
            val paused = nextCursor != null && emptyAppends >= MAX_EMPTY_APPENDS
            savedState[KEY_LOADED] = threads.size
            _state.update { state ->
                val current = state.content as? CommentsContent.Ready ?: return@update state
                state.copy(
                    total = if (threads.isEmpty() && nextCursor == null) "0" else page.total.ifBlank { state.total },
                    content = if (threads.isEmpty() && nextCursor == null) CommentsContent.Empty else current.copy(
                        threads = threads,
                        nextCursor = nextCursor,
                        loadingMore = false,
                        loadMoreFailed = paused,
                    ),
                )
            }
            _state.value.expanded.forEach { requestReplies(it) }
            if (paused) return false
        }
        return true
    }

    private fun visibleOverlay(value: CommentsOverlay, threads: List<CommentThread>): CommentsOverlay {
        fun visible(threadId: String, replyId: String? = null): Boolean = threads.firstOrNull { it.id == threadId }
            ?.let { replyId == null || replyId == it.id || it.replies.any { reply -> reply.id == replyId } } == true
        val keep = when (value) {
            CommentsOverlay.None, CommentsOverlay.SortMenu -> true
            is CommentsOverlay.ThreadMenu -> visible(value.threadId)
            is CommentsOverlay.ReplyMenu -> visible(value.threadId, value.replyId)
            is CommentsOverlay.DeleteConfirm -> visible(value.threadId, value.replyId)
            is CommentsOverlay.Composer -> value.threadId?.let { visible(it, value.replyId) } ?: true
        }
        return if (keep) value else CommentsOverlay.None
    }

    private fun loadMore() {
        if (authorizationRefreshFailed) { refreshAuthorization(); return }
        if (_state.value.refreshing) return
        val ready = _state.value.content as? CommentsContent.Ready ?: return
        if (ready.loadingMore || ready.nextCursor == null || loadJob?.isActive == true || pageJob?.isActive == true) return
        val requestGeneration = generation
        val requestedSort = _state.value.sort
        _state.update { it.copy(content = ready.copy(loadingMore = true, loadMoreFailed = false)) }
        pageJob = viewModelScope.launch {
            fetchPage(ready.nextCursor, requestedSort, requestGeneration, firstPage = false)
        }
    }

    /** Panel closed or the target switched: in-flight reads stop; loaded content stays. */
    fun cancelTransient() {
        cancelTranslations(clear = false)
        if (_state.value.refreshing) authorizationRefreshFailed = true
        val inFlightReplies = replyJobs.filterValues { it.isActive }.keys.toSet()
        loadJob?.cancel()
        pageJob?.cancel()
        replyJobs.values.forEach(Job::cancel)
        replyJobs.clear()
        repliesStarted -= inFlightReplies
        _state.update { state ->
            val ready = state.content as? CommentsContent.Ready ?: return@update state
            state.copy(
                refreshing = false, content = ready.copy(loadingMore = false, threads = ready.threads.map {
                    if (it.repliesLoading) it.copy(repliesLoading = false) else it
                }),
            )
        }
        if (_state.value.content == CommentsContent.Loading) firstLoadCancelled = true
    }

    fun ensureLoaded() {
        if (authorizationRefreshFailed && loadJob?.isActive != true) {
            refreshAuthorization()
        } else if (firstLoadCancelled && loadJob?.isActive != true && _state.value.content == CommentsContent.Loading) {
            load()
        } else {
            // Closing cancels a first reply read without collapsing its thread; resume it on reopening, settled/failed pages untouched.
            _state.value.expanded.filter { findThread(it)?.repliesFailed != true }.forEach { requestReplies(it) }
        }
    }

    fun dispose() {
        cancelTranslations()
        cancelTransient()
        viewModelScope.cancel()
        navigation.close()
        notices.close()
    }

    override fun onCleared() = dispose()

    private companion object {
        const val MAX_EMPTY_APPENDS = 3
        const val KEY_VIDEO = "commentsVideoId"
        const val KEY_SORT = "commentsSort"
        const val KEY_EXPANDED = "commentsExpanded"
        const val KEY_LOADED = "commentsLoadedCount"
        const val KEY_OVERLAY = "commentsOverlay"
        const val KEY_THREAD = "commentsMenuThread"
        const val KEY_REPLY = "commentsMenuReply"
        const val KEY_EDITING = "commentsEditing"
        const val KEY_DRAFT = "commentsDraft"
    }
}
