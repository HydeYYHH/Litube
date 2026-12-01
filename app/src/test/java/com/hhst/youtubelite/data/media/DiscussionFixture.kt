package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.comments.domain.CommentTarget
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.util.concurrent.CopyOnWriteArrayList

internal class DiscussionFixture(signedIn: Boolean = true, val shared: SharedWatchReads? = null) {
    val account = AccountSession(RequestContext(accountId = "fixture-account", generation = 7,
        webSession = if (signedIn) WebSession("SAPISID=fixture") else null))
    var snapshot: () -> RequestContext = account::snapshot
    val target = CommentTarget.Video("abcdefghijk")
    val bodies = CopyOnWriteArrayList<String>()
    val paths = CopyOnWriteArrayList<String>()
    var opening = watch()
    val pages = mutableMapOf("root" to page(comment(), "next", true), "next" to page(comment("second")),
        "sorted" to page(comment("newest")), "replies" to page(comment("child"), "reply-next"),
        "reply-next" to page(comment("last-child")))
    var action = """{"status":"STATUS_SUCCEEDED"}"""
    var onRequest: ((Request, String) -> Unit)? = null
    val client = MediaClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
        bodies += body
        paths += request.url.encodedPath.substringAfterLast('/')
        onRequest?.invoke(request, body)
        val key = Regex("\"continuation\":\"([^\"]+)\"").find(body)?.groupValues?.get(1)
        val response = if (key != null) pages[key] ?: error("Unexpected fixture continuation")
            else if (body.contains("\"videoId\"")) opening else action
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
            .body(response.toResponseBody()).build()
    }.build(), { snapshot() })
    val repository = MediaCommentsRepository(client, shared) { account }

    companion object {
        fun command(key: String, path: String = "next") = """{"commandMetadata":{"webCommandMetadata":{"apiUrl":"/youtubei/v1/$path"}},"continuationCommand":{"token":"$key"}}"""
        fun watch() = """{"videoDetails":{"videoId":"abcdefghijk","title":"Video"},
            "commentsEntryPointRenderer":{"commentCount":{"simpleText":"45"}},
            "engagementPanelSectionListRenderer":{"panelIdentifier":"engagement-panel-comments-section",
            "content":{"continuationItemRenderer":{"continuationEndpoint":${command("root", "browse")}}}}}"""
        fun page(comment: String, next: String? = null, sorts: Boolean = false, canCreate: Boolean = true): String {
            val continuation = next?.let { ",{\"continuationItemRenderer\":{\"continuationEndpoint\":${command(it)}}}" }.orEmpty()
            val options = if (!sorts) "" else """, "sortFilterSubMenuRenderer":{"subMenuItems":[
                {"title":"Principal","selected":true,"serviceEndpoint":${command("root", "browse")}},
                {"title":"Más recientes","selected":false,"serviceEndpoint":${command("sorted")}}]}"""
            val create = if (canCreate) ",\"createCommentEndpoint\":{\"createCommentParams\":\"create-root\"}" else ""
            return """{"continuationContents":{"itemSectionContinuation":{"contents":[$comment$continuation]}}$create$options}"""
        }
        fun comment(id: String = "parent", writable: Boolean = true, prefix: String = "", liked: Boolean = false): String {
            val actions = if (!writable) "" else """, "createReplyParams":"reply-create",
                "replies":{"commentRepliesRenderer":{"continuationEndpoint":${command("replies", "browse")}}},
                "actionMenu":{"menuRenderer":{"items":[{"menuServiceItemRenderer":{"icon":{"iconType":"DELETE"},
                  "serviceEndpoint":{"performCommentActionEndpoint":{"action":"${prefix}DELETE"}}}}]}},
                "actionButtons":{"commentActionButtonsRenderer":{
                  "likeButton":{"toggleButtonRenderer":{"defaultServiceEndpoint":{"performCommentActionEndpoint":{"action":"${prefix}LIKE"}},
                    "toggledServiceEndpoint":{"performCommentActionEndpoint":{"action":"${prefix}UNLIKE"}}}},
                  "dislikeButton":{"toggleButtonRenderer":{"defaultServiceEndpoint":{"performCommentActionEndpoint":{"action":"${prefix}DISLIKE"}},
                    "toggledServiceEndpoint":{"performCommentActionEndpoint":{"action":"${prefix}UNDISLIKE"}}}}}}"""
            return """{"commentRenderer":{"commentId":"$id","authorText":{"simpleText":"Author"},
                "authorEndpoint":{"browseEndpoint":{"browseId":"UCauthor"}},
                "authorThumbnail":{"thumbnails":[{"url":"https://image.test/avatar"}]},
                "contentText":{"runs":[{"text":"Hello","bold":true}]},"publishedTimeText":{"simpleText":"Now"},
                "voteCount":{"simpleText":"10"},"replyCount":"2","isLiked":$liked$actions}}"""
        }
    }
}
