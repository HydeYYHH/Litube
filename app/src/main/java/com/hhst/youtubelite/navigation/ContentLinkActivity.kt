package com.hhst.youtubelite.navigation

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.hhst.youtubelite.downloader.core.DownloadShareParser
import com.hhst.youtubelite.home.HomeActivity
import com.hhst.youtubelite.ui.NavigationTransitions

/** External playback does not need to initialize the home feed first. */
class ContentLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = if (intent.action == Intent.ACTION_VIEW || intent.action == Intent.ACTION_SEND) {
            DownloadShareParser.extractUrl(intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT))
        } else null
        val link = url?.let(ContentLink::parse)
        if (link is ContentLink.Video || link is ContentLink.Short || link is ContentLink.Music) {
            val destination = link.intent(this)
            if (isTaskRoot) {
                startActivities(
                    arrayOf(Intent(this, HomeActivity::class.java)
                        .putExtra(HomeActivity.EXTRA_DEFER_HOME, true), destination),
                    NavigationTransitions.openOptions(this, destination),
                )
            } else {
                startActivity(destination, NavigationTransitions.openOptions(this, destination))
            }
        } else {
            val home = Intent(intent).setClass(this, HomeActivity::class.java)
            startActivity(home, NavigationTransitions.openOptions(this, home))
        }
        NavigationTransitions.finishInstant(this) { super.finish() }
    }
}
