package com.hhst.youtubelite.ui.about

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class ReleaseUpdates(
    private val http: OkHttpClient,
    private val endpoint: String = "https://api.github.com/repos/HydeYYHH/Litube/releases/latest",
) {
    suspend fun latestStableTag(): String = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(endpoint)
            .header("Accept", "application/vnd.github+json").build()
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val tag = response.use {
                        if (!continuation.isActive) return
                        check(it.isSuccessful) { "HTTP ${it.code}" }
                        val source = it.body?.source() ?: error("Empty release response")
                        val limit = 8L * 1024 * 1024
                        check(!source.request(limit + 1) || source.buffer.size <= limit) {
                            "Release response too large"
                        }
                        val json = Json.parseToJsonElement(source.readUtf8()) as JsonObject
                        fun flag(key: String) = (json[key] as? JsonPrimitive)
                            ?.takeUnless { value -> value is JsonNull }?.content?.toBoolean() == true
                        check(!flag("prerelease") && !flag("draft"))
                        (json["tag_name"] as? JsonPrimitive)
                            ?.takeUnless { value -> value is JsonNull }?.content
                            ?.takeIf(String::isNotBlank) ?: error("update_check_payload")
                    }
                    if (continuation.isActive) continuation.resume(tag)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }
}
