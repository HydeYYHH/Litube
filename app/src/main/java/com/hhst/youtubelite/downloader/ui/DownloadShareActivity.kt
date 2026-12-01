package com.hhst.youtubelite.downloader.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import com.hhst.youtubelite.ui.NavigationTransitions
import com.hhst.youtubelite.ui.showMessage
import com.hhst.youtubelite.App
import com.hhst.youtubelite.R
import com.hhst.youtubelite.core.PipAutoEnter
import com.hhst.youtubelite.downloader.core.DownloadShareOnce
import com.hhst.youtubelite.downloader.core.DownloadShareParser
import com.hhst.youtubelite.downloader.core.DownloadShareTarget
import com.hhst.youtubelite.playlist.PlaylistActivity

/** Independent share-sheet "Download" entry. Cold start is supported because [App] starts Koin before any activity. */
class DownloadShareActivity : Activity() {

    private var pipHandle: PipAutoEnter.Handle? = null
    private var finishWhenPaused = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        (application as App).startMediaRuntime()
        pipHandle = PipAutoEnter.suppress()
        if (savedInstanceState == null) {
            handle(intent)
        } else {
            finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    override fun onPause() {
        super.onPause()
        if (finishWhenPaused) finish()
    }

    override fun onDestroy() {
        pipHandle?.restore()
        pipHandle = null
        super.onDestroy()
    }

    private fun handle(intent: Intent?) {
        if (intent == null) {
            finish()
            return
        }
        if (intent.getBooleanExtra(DownloadShareParser.EXTRA_CONSUMED, false)) {
            finish()
            return
        }
        val target = DownloadShareParser.parse(
            intent.action,
            intent.getStringExtra(Intent.EXTRA_TEXT),
            intent.dataString,
        )
        if (target == null) {
            showMessage(getString(R.string.share_no_link_found))
            window.decorView.postDelayed({ if (!isFinishing && !isDestroyed) finish() }, 1_800L)
            return
        }
        if (!DownloadShareOnce.consume(target.dedupeKey, SystemClock.elapsedRealtime())) {
            finish()
            return
        }
        intent.putExtra(DownloadShareParser.EXTRA_CONSUMED, true)
        when (target) {
            is DownloadShareTarget.Video -> {
                DownloadUi.showSingleConfirm(this, target.videoId,
                    preferAudio = Uri.parse(target.url).host.equals("music.youtube.com", ignoreCase = true))
                finishWhenPaused = true
            }
            is DownloadShareTarget.Playlist -> {
                val listId = target.listId ?: run { finish(); return }
                PipAutoEnter.noteLegacyLaunch()
                val playlistIntent = PlaylistActivity.intent(this, listId)
                    .putExtra(PlaylistActivity.EXTRA_DOWNLOAD, true)
                startActivity(
                    playlistIntent,
                    NavigationTransitions.openOptions(this, playlistIntent),
                )
                finishWhenPaused = true
            }
        }
    }

    override fun finish() {
        NavigationTransitions.finishInstant(this) { super.finish() }
    }
}
