package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.watch.domain.VoteCounts
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaVoteRepositoryTest {
    private suspend fun counts(body: String): VoteCounts {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals("returnyoutubedislikeapi.com", chain.request().url.host)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        return MediaVoteRepository(MediaClient(http) { RequestContext() }).counts("abcdefghijk")
    }

    @Test fun deletedVoteDataCannotTurnAnUnknownCountIntoZero() = runBlocking {
        assertEquals(VoteCounts(null, null), counts("""{"id":"abcdefghijk","likes":0,"dislikes":0,"deleted":true}"""))
    }

    @Test fun negativeAndMissingCountsStayUnknown() = runBlocking {
        assertEquals(VoteCounts(null, null), counts("""{"id":"abcdefghijk","likes":-1,"dislikes":-1}"""))
        assertEquals(VoteCounts(null, null), counts("""{"id":"abcdefghijk"}"""))
    }

    @Test fun anAvailableZeroIsKeptAsZero() = runBlocking {
        assertEquals(VoteCounts(0, 12), counts("""{"id":"abcdefghijk","likes":0,"dislikes":12,"deleted":false}"""))
    }
}
