package com.hhst.youtubelite.notifications

import com.hhst.youtubelite.data.media.MediaClient
import com.hhst.youtubelite.data.media.requireConfirmation
import com.hhst.youtubelite.data.media.requireValue
import com.liskovsoft.youtubeapi.videoinfo.V2.Notice
import com.liskovsoft.youtubeapi.videoinfo.V2.NoticePage
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.hideNotice
import com.liskovsoft.youtubeapi.videoinfo.V2.loadNoticeCount
import com.liskovsoft.youtubeapi.videoinfo.V2.loadNotices
import com.liskovsoft.youtubeapi.videoinfo.V2.markNoticeRead
import kotlinx.coroutines.CancellationException

interface NotificationsRepository {
    suspend fun count(generation: Long): Long
    suspend fun page(generation: Long, continuation: String? = null): NoticePage
    suspend fun markRead(notice: Notice, generation: Long)
    suspend fun hide(notice: Notice, generation: Long)
}

/** Display text and relative time cannot identify independent notification events. */
internal fun notificationIdentity(notice: Notice): Any =
    notice.id?.takeIf(String::isNotBlank)?.let(::NotificationId)
        ?: NotificationReference(notice.readCommand ?: notice)

private data class NotificationId(private val value: String) {
    override fun toString() = "NotificationId"
}

private class NotificationReference(private val value: Any) {
    override fun equals(other: Any?) = other is NotificationReference && value === other.value
    override fun hashCode() = System.identityHashCode(value)
    override fun toString() = "NotificationReference"
}

class MediaNotificationsRepository(private val client: MediaClient) : NotificationsRepository {
    override suspend fun count(generation: Long): Long = client.readIdempotent { context, http ->
        context.check(generation)
        loadNoticeCount(context, http).requireValue().unseenCount
    }

    override suspend fun page(generation: Long, continuation: String?): NoticePage = client.readIdempotent { context, http ->
        context.check(generation)
        loadNotices(context, continuation, http).requireValue()
    }

    override suspend fun markRead(notice: Notice, generation: Long) = client.write(invalidateKeys = null) { context, http ->
        context.check(generation)
        markNoticeRead(notice, context, http).requireValue().requireConfirmation()
    }

    override suspend fun hide(notice: Notice, generation: Long) = client.write(invalidateKeys = null) { context, http ->
        context.check(generation)
        hideNotice(notice.hideKey.orEmpty(), context, http).requireValue().requireConfirmation()
    }

    private fun RequestContext.check(generation: Long) {
        if (this.generation != generation) throw CancellationException("Session changed")
    }
}
