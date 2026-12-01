package com.hhst.youtubelite.comments

import com.hhst.youtubelite.comments.domain.CommentSort
import com.hhst.youtubelite.comments.presentation.CommentsReadStage
import com.hhst.youtubelite.comments.presentation.commentsReadFailureFields
import com.hhst.youtubelite.data.media.MediaException
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestError
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class CommentsReadFailureTest {
    @Test fun readDiagnosticsKeepTheTypedFailureAndExactReadStage() {
        val fields = commentsReadFailureFields(CommentsReadStage.CONTINUATION_REPLIES, CommentSort.Newest,
            MediaException(RequestError(RequestFailure.PARSE, "unknown_comment_page")))
        assertEquals("CONTINUATION_REPLIES", fields["stage"])
        assertEquals("Newest", fields["sort"])
        assertEquals("PARSE", fields["failure_kind"])
        assertEquals("unknown_comment_page", fields["failure_code"])
    }

    @Test fun arbitraryCodesAndExceptionMessagesNeverEnterReadDiagnostics() {
        val secret = "private-continuation-cookie-body"
        val coded = commentsReadFailureFields(CommentsReadStage.INITIAL, CommentSort.Top,
            MediaException(RequestError(RequestFailure.PARSE, secret)))
        assertEquals("other", coded["failure_code"])
        val io = commentsReadFailureFields(CommentsReadStage.INITIAL, CommentSort.Top, IOException(secret))
        assertFalse(coded.toString().contains(secret))
        assertFalse(io.toString().contains(secret))
        assertEquals(setOf("stage", "sort", "failure_kind", "failure_code", "http_status", "exception_type"), io.keys)
    }
}
