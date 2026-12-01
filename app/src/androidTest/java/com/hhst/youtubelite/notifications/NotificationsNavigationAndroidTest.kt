package com.hhst.youtubelite.notifications

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.channel.ChannelActivity
import com.hhst.youtubelite.playlist.PlaylistActivity
import com.hhst.youtubelite.post.PostDetailActivity
import com.hhst.youtubelite.shorts.ShortsActivity
import com.hhst.youtubelite.watch.WatchActivity
import com.liskovsoft.youtubeapi.videoinfo.V2.NoticeDestination
import com.liskovsoft.youtubeapi.videoinfo.V2.notices
import org.junit.Assert.*
import org.junit.Test

class NotificationsNavigationAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val video = "aaaaaaaaaaa"
    private val channel = "UC_x5XG1OV2P6uZZ5FSM9Ttw"
    private val post = "UgkxFixture123"

    @Test fun declaredInboxTargetsReachTheExistingNativeDetailsWithTheirExactIdentity() {
        val targets = notices("""{"items":[
            {"notificationRenderer":{"navigationEndpoint":{"watchEndpoint":{"videoId":"$video","startTimeSeconds":37}}}},
            {"notificationRenderer":{"navigationEndpoint":{"reelWatchEndpoint":{"videoId":"$video"}}}},
            {"notificationRenderer":{"navigationEndpoint":{"browseEndpoint":{"browseId":"$channel"}}}},
            {"notificationRenderer":{"navigationEndpoint":{"watchPlaylistEndpoint":{"playlistId":"PLfixture123"}}}},
            {"notificationRenderer":{"navigationEndpoint":{"commandMetadata":{"webCommandMetadata":{"url":"/post/$post","webPageType":"WEB_PAGE_TYPE_POST_DETAIL"}},"browseEndpoint":{"browseId":"$channel"}}}},
            {"notificationRenderer":{"navigationEndpoint":{"commandMetadata":{"webCommandMetadata":{"url":"/post/$post","webPageType":"WEB_PAGE_TYPE_POST_DETAIL"}},"browseEndpoint":{"browseId":"FEposts"}}}}
        ]}""").map { it.destination!! }
        val intents = targets.map { it.intent(context)!! }
        assertNative(intents[0], WatchActivity::class.java.name)
        assertEquals(video, intents[0].getStringExtra(WatchActivity.EXTRA_VIDEO_ID))
        assertEquals(37L, intents[0].getLongExtra(WatchActivity.EXTRA_START_SECONDS, -1))
        assertNative(intents[1], ShortsActivity::class.java.name)
        assertEquals(video, intents[1].getStringExtra(ShortsActivity.EXTRA_START_ITEM))
        assertNative(intents[2], ChannelActivity::class.java.name)
        assertEquals(channel, intents[2].getStringExtra(ChannelActivity.EXTRA_CHANNEL_ID))
        assertNative(intents[3], PlaylistActivity::class.java.name)
        assertEquals("PLfixture123", intents[3].getStringExtra(PlaylistActivity.EXTRA_PLAYLIST_ID))
        intents.drop(4).forEach {
            assertNative(it, PostDetailActivity::class.java.name)
            assertEquals(post, it.getStringExtra(PostDetailActivity.EXTRA_POST_ID))
        }
        assertEquals(channel, intents[4].getStringExtra(PostDetailActivity.EXTRA_CHANNEL_ID))
        assertEquals("", intents[5].getStringExtra(PostDetailActivity.EXTRA_CHANNEL_ID))
    }

    @Test fun arbitraryUrlsAndInvalidProgrammaticTargetsCannotStartADetail() {
        assertNull(notices("""{"notificationRenderer":{"navigationEndpoint":{"urlEndpoint":{"url":"https://www.youtube.com/post/$post"}}}}""")
            .single().destination)
        assertNull(NoticeDestination.Video("invalid").intent(context))
        assertNull(NoticeDestination.Video(video, -1).intent(context))
        assertNull(NoticeDestination.Channel(post).intent(context))
        assertNull(NoticeDestination.Post(post, "invalid").intent(context))
    }

    private fun assertNative(intent: Intent, name: String) {
        assertEquals(name, intent.component!!.className)
        assertEquals(context.packageName, intent.component!!.packageName)
        assertEquals(name, context.packageManager.resolveActivity(intent, 0)!!.activityInfo.name)
        assertNull(intent.data)
    }
}
