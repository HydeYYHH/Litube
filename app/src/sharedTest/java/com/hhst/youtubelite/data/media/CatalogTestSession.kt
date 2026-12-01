package com.hhst.youtubelite.data.media

import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestContext
import com.liskovsoft.youtubeapi.videoinfo.V2.WebSession
import kotlinx.serialization.json.*

/** Each fixture context has one MSC owner, including across continuation reads. */
internal class CatalogTestSession(private val context: () -> RequestContext = { RequestContext() }) : () -> AccountSession {
    private var current: AccountSession? = null
    @Synchronized override fun invoke(): AccountSession {
        val expected = context()
        return current?.takeIf {
            val previous = it.snapshot()
            previous.copy(webSession = null) == expected.copy(webSession = null) &&
                previous.webSession?.cookies == expected.webSession?.cookies &&
                previous.webSession?.accountIndex == expected.webSession?.accountIndex
        }
            ?: AccountSession(expected).also { current = it }
    }
}

internal fun catalogAccountContext(generation: Long = 0, accountId: String = "account") = RequestContext(
    accountId = accountId, generation = generation, webSession = WebSession("SAPISID=fixture"),
)

/** Places extracted card/filter fixtures in their observed WEB network ownership scopes. */
internal fun catalogSearchFixture(body: String): String {
    val root = Json.parseToJsonElement(body) as? JsonObject ?: return body
    val contents = root["contents"]
    val cards = contents as? JsonArray
        ?: ((contents as? JsonObject)?.get("richGridRenderer") as? JsonObject)?.get("contents") as? JsonArray
        ?: return body
    val filters = cards.filter { (it as? JsonObject)?.containsKey("searchFilterGroupRenderer") == true }
    val organic = JsonArray(cards - filters.toSet())
    val fields = root.toMutableMap()
    fields["contents"] = buildJsonObject {
        putJsonObject("twoColumnSearchResultsRenderer") {
            putJsonObject("primaryContents") { putJsonObject("sectionListRenderer") { put("contents", organic) } }
        }
    }
    if (filters.isNotEmpty()) fields["header"] = buildJsonObject {
        putJsonObject("searchHeaderRenderer") { putJsonObject("searchFilterButton") { putJsonObject("buttonRenderer") {
            putJsonObject("command") { putJsonObject("openPopupAction") { putJsonObject("popup") {
                putJsonObject("menuRenderer") { put("items", JsonArray(filters)) }
            } } }
        } } }
    }
    return JsonObject(fields).toString()
}

internal fun catalogContinuationFixture(body: String): String {
    val root = Json.parseToJsonElement(body) as? JsonObject ?: return body
    val contents = root["contents"] as? JsonObject ?: return body
    val collection = (contents["richGridRenderer"] as? JsonObject) ?: contents
    val cards = (collection["contents"] ?: collection["items"]) as? JsonArray ?: return body
    val declared = (collection["continuations"] as? JsonArray).orEmpty().mapNotNull { wrapper ->
        val token = (wrapper as? JsonObject)?.values?.singleOrNull()?.jsonObject?.get("continuation") ?: return@mapNotNull null
        buildJsonObject { putJsonObject("continuationItemRenderer") {
            putJsonObject("continuationEndpoint") { putJsonObject("continuationCommand") { put("token", token) } }
        } }
    }
    return buildJsonObject { putJsonArray("onResponseReceivedActions") { addJsonObject {
        putJsonObject("appendContinuationItemsAction") { put("continuationItems", JsonArray(cards + declared)) }
    } } }.toString()
}
