package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.*
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import com.hhst.youtubelite.watch.domain.UnconfirmedActionException

class CanonicalSaveMembershipTest {
    private val owner=RequestContext(accountId="primary",webSession=WebSession("SAPISID=fixture"),generation=7)
    private fun menu(state:String)="""{"contents":[{"addToPlaylistRenderer":{"playlists":[{"playlistAddToOptionRenderer":{"playlistId":"PLone","containsSelectedVideos":"$state"}}]}}]}"""
    private fun page(present:Boolean)="""{"contents":{"playlistVideoListRenderer":{"contents":[${if(present) """{"playlistVideoRenderer":{"videoId":"abcdefghijk","setVideoId":"one"}}""" else ""}]}}}"""
    private fun client(menu:String, actual:()->String, writes:AtomicInteger)=MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request=chain.request()
        val text=when {
            request.url.encodedPath.endsWith("/playlist/get_add_to_playlist") -> menu
            request.url.encodedPath.endsWith("/browse") -> actual()
            else -> { writes.incrementAndGet(); """{"responseContext":{},"frameworkUpdates":{}}""" }
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture").body(text.toResponseBody()).build()
    }.build()) { owner }

    @Test fun laggingUncheckedMenuDoesNotRejectOneSuccessfulAppend()=runBlocking {
        val writes=AtomicInteger();val c=client(menu("NONE"),{page(writes.get()>0)},writes)
        MediaSaveRepository(c).setContaining("PLone","abcdefghijk",true)
        assertEquals(1,writes.get())
    }
    @Test fun laggingCheckedMenuCannotSuppressAnExplicitSaveToAnEmptyPlaylist()=runBlocking {
        val writes=AtomicInteger();val c=client(menu("ALL"),{page(writes.get()>0)},writes)
        MediaSaveRepository(c).setContaining("PLone","abcdefghijk",true)
        assertEquals(1,writes.get())
    }
    @Test fun laggingUncheckedMenuCannotDuplicateAnExistingEntry()=runBlocking {
        val writes=AtomicInteger();val c=client(menu("NONE"),{page(true)},writes)
        MediaSaveRepository(c).setContaining("PLone","abcdefghijk",true)
        assertEquals(0,writes.get())
    }
    @Test fun laggingCheckedMenuDoesNotRejectOneSuccessfulRemoval()=runBlocking {
        val writes=AtomicInteger();val c=client(menu("ALL"),{page(false)},writes)
        MediaSaveRepository(c).setContaining("PLone","abcdefghijk",false)
        assertEquals(1,writes.get())
    }
    @Test fun anUnrecognizedCanonicalBodyCannotConfirmRemoval()=runBlocking {
        val writes=AtomicInteger();val c=client(menu("NONE"),{"""{"responseContext":{}}"""},writes)
        assertTrue(runCatching { MediaSaveRepository(c).setContaining("PLone","abcdefghijk",false) }.exceptionOrNull() is UnconfirmedActionException)
        assertEquals(1,writes.get())
    }
}
