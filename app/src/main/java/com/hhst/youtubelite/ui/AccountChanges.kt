package com.hhst.youtubelite.ui

import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hhst.youtubelite.data.media.AccountRestoration
import com.hhst.youtubelite.data.media.LibraryChanges
import com.hhst.youtubelite.data.media.MediaSession
import com.hhst.youtubelite.data.media.MediaSessionIdentity
import kotlinx.coroutines.launch

fun ComponentActivity.observeAccountChanges(refresh: () -> Unit) {
    var previous = MediaSession.snapshot().let { MediaSessionIdentity(it.generation, it.signedIn) }
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            MediaSession.changes.collect { current ->
                if (current != previous) {
                    previous = current
                    refresh()
                }
            }
        }
    }
}

fun ComponentActivity.observeAccountRestoration(refresh: () -> Unit) {
    var previous = MediaSession.restoration.value
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            MediaSession.restoration.collect { current ->
                if (current != previous &&
                    (current == AccountRestoration.Idle || current is AccountRestoration.Failed)
                ) {
                    previous = current
                    refresh()
                } else {
                    previous = current
                }
            }
        }
    }
}

fun ComponentActivity.observeLibraryChanges(refresh: () -> Unit) {
    var previous = LibraryChanges.revision.value
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            LibraryChanges.revision.collect { revision ->
                if (previous != revision) { previous = revision; refresh() }
            }
        }
    }
}
