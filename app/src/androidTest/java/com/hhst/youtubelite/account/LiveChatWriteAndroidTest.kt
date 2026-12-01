package com.hhst.youtubelite.account

import androidx.test.platform.app.InstrumentationRegistry
import com.hhst.youtubelite.data.media.*
import com.hhst.youtubelite.watch.chat.MediaLiveChatGateway
import com.liskovsoft.youtubeapi.videoinfo.V2.chatMessageParameters
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext
import java.util.concurrent.atomic.AtomicInteger

/** Real writes require an explicit test stream and message and are submitted at most once. */
class LiveChatWriteAndroidTest {
    @Test fun sendOneAuthorizedMessage(): Unit = runBlocking(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("chatWriteProbe") == "1")
        val videoId = requireNotNull(args.getString("videoId")) { "Specify the authorized test stream" }
        val message = requireNotNull(args.getString("chatMessage")) { "Specify the authorized test message" }
        assertTrue(MediaSession.signedIn())
        val sends = AtomicInteger()
        val http = GlobalContext.get().get<OkHttpClient>().newBuilder().addNetworkInterceptor { chain ->
            if (chain.request().url.encodedPath.endsWith("send_message"))
                check(sends.incrementAndGet() == 1) { "No automatic write retry" }
            chain.proceed(chain.request())
        }.build()
        val client = MediaClient(http, MediaSession::freshContext)
        val video = MediaWatchRepository(client).watch(videoId).video
        assertTrue(video.live)
        val params = requireNotNull(chatMessageParameters(video.id, video.channelId))
        val key = requireNotNull(video.chatKey)
        val gateway = MediaLiveChatGateway(client, MediaSession::coreSession)
        val ready = CompletableDeferred<Unit>()
        val listening = launch { gateway.listen(key) { ready.complete(Unit) } }
        try {
            withTimeout(30_000) { ready.await() }
            gateway.send(key, params, message)
            assertEquals(1, sends.get())
        } finally { listening.cancelAndJoin() }
    }
}
