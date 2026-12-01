package com.hhst.youtubelite.core

import com.hhst.youtubelite.extractor.ChapterList
import com.hhst.youtubelite.extractor.Metadata as ExtractorMetadata
import com.hhst.youtubelite.extractor.Stream
import com.hhst.youtubelite.player.engine.ResumePoint
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

internal data class LegacyCacheRecord(
    val kind: Int,
    val payload: String,
    val expiresAt: Long,
)

internal object JsonCacheCodec {
    const val KIND_STRING = 0
    const val KIND_OBJECT = 1

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    fun encodeObject(value: Any): String {
        @Suppress("UNCHECKED_CAST")
        val serializer = serializerFor(value::class.java) as KSerializer<Any>
        return json.encodeToString(serializer, value)
    }

    fun <T : Any> decodeObject(raw: String, type: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        val serializer = serializerFor(type) as KSerializer<T>
        return json.decodeFromString(serializer, raw)
    }

    /** Parses a legacy [PreferenceJsonCache] envelope (`{"until":..., "str":... | "obj":{...}}`). */
    fun parseLegacyEntry(raw: String): LegacyCacheRecord? = runCatching {
        val root = json.parseToJsonElement(raw).jsonObject
        val until = (root["until"] as? JsonPrimitive)?.longOrNull ?: return null
        val str = root["str"] as? JsonPrimitive
        if (str != null && str.isString) {
            return LegacyCacheRecord(KIND_STRING, str.content, until)
        }
        val obj = root["obj"] as? JsonObject ?: return null
        LegacyCacheRecord(KIND_OBJECT, obj.toString(), until)
    }.getOrNull()

    private fun serializerFor(type: Class<*>): KSerializer<*> = when (type) {
        ExtractorMetadata::class.java -> ExtractorMetadata.serializer()
        Stream::class.java -> Stream.serializer()
        ChapterList::class.java -> ChapterList.serializer()
        ResumePoint::class.java -> ResumePoint.serializer()
        else -> error("Unsupported cache record: ${type.name}")
    }
}
