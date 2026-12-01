package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import com.liskovsoft.youtubeapi.videoinfo.V2.SubscriptionsBrowse
import kotlinx.coroutines.CompletableDeferred

/** One-response handoff between the independent feed and directory initial reads. */
internal class SharedSubscriptionsBrowse(private val now: () -> Long) {
    enum class Consumer { Feed, Directory }
    private class Credentials(private val web: WebSession) {
        override fun equals(other: Any?) = other is Credentials &&
            web.cookies == other.web.cookies && web.accountIndex == other.web.accountIndex
        override fun hashCode() = 31 * web.cookies.hashCode() + web.accountIndex
        override fun toString() = "Credentials"
    }
    private data class Key(val account: String?, val web: Credentials?, val behalf: String?, val generation: Long,
        val visitor: String?, val language: String, val region: String)
    private class Pending(val key: Key, val consumer: Consumer) {
        val result = CompletableDeferred<SubscriptionsBrowse?>()
        var completedAt: Long? = null
    }
    class Ticket internal constructor(val owner: Boolean, val context: RequestContext,
        val result: CompletableDeferred<SubscriptionsBrowse?>)
    private val lock = Any()
    private var pending: Pending? = null

    fun acquire(consumer: Consumer, context: RequestContext): Ticket {
        val key = Key(context.accountId, context.webSession?.let(::Credentials), context.onBehalfOfUser, context.generation,
            context.visitor, context.language, context.region)
        val owner: Boolean
        val request: Pending
        synchronized(lock) {
            val existing = pending?.takeIf {
                it.key == key && it.consumer != consumer && (it.completedAt?.let { end -> now() - end in 0L..1_000L } != false)
            }
            owner = existing == null
            request = existing ?: Pending(key, consumer)
            // Each response serves each consumer once; a refresh reads again after the pair is served.
            pending = if (owner) request else null
        }
        return Ticket(owner, context, request.result)
    }

    fun complete(ticket: Ticket, value: SubscriptionsBrowse) {
        synchronized(lock) { pending?.takeIf { it.result === ticket.result }?.completedAt = now() }
        ticket.result.complete(value)
    }

    fun failed(ticket: Ticket) {
        synchronized(lock) { if (pending?.result === ticket.result) pending = null }
        ticket.result.complete(null)
    }
}
