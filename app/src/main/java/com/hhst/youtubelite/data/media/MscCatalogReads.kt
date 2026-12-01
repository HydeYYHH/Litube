package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.CatalogSession
import com.liskovsoft.youtubeapi.videoinfo.V2.ChannelSession
import com.liskovsoft.youtubeapi.videoinfo.V2.HttpClient
import com.liskovsoft.youtubeapi.videoinfo.V2.MusicSession
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import java.util.UUID
import kotlinx.coroutines.CancellationException

/** Keeps MSC navigation handles while each operation uses its own cancellable transport. */
internal class MscCatalogReads(private val client: MediaClient,
    private val session: () -> AccountSession = MediaSession::coreSession) {
    private var active: MscCatalogScope? = null

    suspend fun <T> read(block: (RequestContext, HttpClient, MscCatalogScope) -> T): T =
        client.readIdempotent { context, http ->
            block(context, http, scope(context))
        }

    suspend fun <T> write(
        invalidateKeys: ((String) -> Boolean)? = { true },
        block: (RequestContext, HttpClient, MscCatalogScope) -> T,
    ): T = client.write(invalidateKeys) { context, http -> block(context, http, scope(context)) }

    /** Binds a cached raw MSC response to this repository's own cursor scope without occupying a worker. */
    fun <T> bind(block: (MscCatalogScope) -> T): T = block(scope(client.currentContext()))

    private fun scope(context: RequestContext): MscCatalogScope {
        val account = session()
        if (account.snapshot().generation != context.generation)
            throw CancellationException("Session changed")
        return synchronized(this) {
            active?.takeIf { it.matches(account, context) }
                ?: MscCatalogScope(account, context).also { active = it }
        }
    }
}

internal class MscCatalogScope(val session: AccountSession, private val context: RequestContext) {
    val catalog = CatalogSession(session, preferLightReads = true)
    val channels = ChannelSession(session, preferLightReads = true)
    val music = MusicSession(session, preferLightReads = true)
    private data class Entry(val route: Any, val cursor: Any)
    private val cursors = LinkedHashMap<String, Entry>(32, .75f, true)

    fun matches(account: AccountSession, current: RequestContext): Boolean =
        session === account && context.generation == current.generation &&
            context.language == current.language && context.region == current.region

    fun issue(route: Any, cursor: Any?): String? = cursor?.let {
        synchronized(cursors) {
            UUID.randomUUID().toString().also { token ->
                cursors[token] = Entry(route, it)
                while (cursors.size > 8192) cursors.remove(cursors.keys.first())
            }
        }
    }

    fun <T : Any> cursor(route: Any, token: String, type: Class<T>): T = synchronized(cursors) {
        val entry = cursors[token]?.takeIf { it.route == route && type.isInstance(it.cursor) }
            ?: throw CancellationException("Catalog cursor expired")
        requireNotNull(type.cast(entry.cursor))
    }

    fun retireCursors(route: Any) = retireCursors { it == route }

    fun retireCursors(matches: (Any) -> Boolean) = synchronized(cursors) {
        cursors.entries.removeAll { matches(it.value.route) }
    }
}
