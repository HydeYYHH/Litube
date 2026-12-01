package com.hhst.youtubelite.comments.presentation

import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hhst.youtubelite.ui.renderNotice
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

fun ComponentActivity.bindCommentNotices(model: CommentsViewModel): Job =
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            model.actionNotices.collect { notice ->
                renderNotice(notice)
            }
        }
    }
