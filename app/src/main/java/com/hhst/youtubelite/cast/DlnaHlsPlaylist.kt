package com.hhst.youtubelite.cast

import java.net.URI
import kotlin.math.roundToInt

/** RFC8216 selection and bounded resource rewriting for a receiver-advertised HLS presentation. */
internal class DlnaHlsPlaylist private constructor(
    private val base: URI,
    private val common: List<String>,
    val variants: List<Variant>,
) {
    data class Variant(
        val url: String,
        val width: Int,
        val height: Int,
        val fps: Double?,
        val bandwidth: Long,
        internal val attributes: Map<String, String>,
        internal val declaration: String,
    )

    fun select(height: Int? = null, fps: Double? = null, automaticCap: Int = 1080): Variant? {
        val ordered = variants.sortedWith(
            compareByDescending<Variant> { it.height }
                .thenByDescending { it.fps ?: 0.0 }
                .thenByDescending { it.bandwidth },
        )
        if (height != null) {
            return ordered.filter { it.height == height }
                .firstOrNull { fps == null || it.fps?.roundToInt() == fps.roundToInt() }
        }
        return ordered.firstOrNull { it.height <= automaticCap } ?: ordered.lastOrNull()
    }

    /** One selected video rendition plus its original audio/subtitle groups; no silent video-only URI. */
    fun selectedMaster(variant: Variant, relay: (String, Boolean) -> String): String {
        require(variant in variants)
        val output = common.filter { line ->
            if (!line.startsWith("#EXT-X-MEDIA:")) {
                true
            } else {
                val a = attributes(line.substringAfter(':'))
                val reference = when (a["TYPE"]) {
                    "AUDIO" -> "AUDIO"
                    "SUBTITLES" -> "SUBTITLES"
                    "CLOSED-CAPTIONS" -> "CLOSED-CAPTIONS"
                    else -> null
                }
                reference != null && a["GROUP-ID"] == variant.attributes[reference]
            }
        }.map { rewriteAttributes(base, it, relay) }.toMutableList()
        output += variant.declaration
        output += relay(variant.url, true)
        return output.joinToString("\n", postfix = "\n")
    }

    fun defaultAudioUrl(variant: Variant): String? {
        val group = variant.attributes["AUDIO"] ?: return null
        val renditions = common.filter { it.startsWith("#EXT-X-MEDIA:") }
            .map { attributes(it.substringAfter(':')) }
            .filter { it["TYPE"] == "AUDIO" && it["GROUP-ID"] == group }
        val preferred = renditions.firstOrNull { it["DEFAULT"] == "YES" } ?: renditions.firstOrNull()
        return preferred?.get("URI")?.let { resolve(base, it) }
    }

    companion object {
        private const val LIMIT = 1024 * 1024
        private val attribute = Regex("(?:^|,)([A-Z0-9-]+)=(?:\"([^\"]*)\"|([^,]*))")
        private val uriAttribute = Regex("([:,])URI=\"([^\"]*)\"")
        private fun attributes(value: String): Map<String, String> {
            val matches = attribute.findAll(value).toList()
            require(matches.joinToString("") { it.value } == value) { "Malformed attribute list" }
            val pairs = matches.map { it.groupValues[1] to (it.groups[2]?.value ?: it.groupValues[3]) }
            require(pairs.map { it.first }.distinct().size == pairs.size) { "Duplicate attribute" }
            return pairs.toMap()
        }
        private fun document(body: String): List<String> {
            require(body.toByteArray(Charsets.UTF_8).size <= LIMIT) { "Playlist too large" }
            val lines = body.removePrefix("\uFEFF").lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
            require(lines.firstOrNull() == "#EXTM3U") { "Missing HLS header" }
            require(lines.none { "{$" in it }) { "Unsupported HLS variables" }
            return lines
        }
        private fun resolve(base: URI, relative: String): String {
            require(relative.isNotBlank() && relative.length <= 8192)
            val uri = (if (relative.startsWith('?')) URI(base.toString().substringBefore('?') + relative)
                else base.resolve(relative)).normalize()
            require(uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank() &&
                uri.userInfo == null && uri.fragment == null) { "Invalid HLS resource URL" }
            return uri.toASCIIString()
        }
        fun parse(url: String, body: String): DlnaHlsPlaylist {
            val base = URI(url)
            resolve(base, url)
            val common = mutableListOf<String>()
            val variants = mutableListOf<Variant>()
            var pending: String? = null
            for (line in document(body)) {
                when {
                    line.startsWith("#EXT-X-STREAM-INF:") -> {
                        require(pending == null) { "Missing variant URI" }
                        pending = line
                    }
                    line.startsWith("#EXT-X-I-FRAME-STREAM-INF:") -> Unit
                    line.startsWith('#') -> common += line
                    else -> {
                        val declaration = requireNotNull(pending) { "Not a master playlist" }
                        pending = null
                        val a = attributes(declaration.substringAfter(':'))
                        val dimensions = a["RESOLUTION"]?.split('x') ?: continue
                        if (dimensions.size != 2) continue
                        val width = dimensions[0].toIntOrNull() ?: continue
                        val height = dimensions[1].toIntOrNull() ?: continue
                        val bandwidth = a["BANDWIDTH"]?.toLongOrNull() ?: continue
                        val codecs = a["CODECS"]?.split(',')?.map(String::trim).orEmpty()
                        // DLNA's broadly supported path: AVC video with AAC audio.
                        if (width <= 0 || height <= 0 || bandwidth <= 0 || a.containsKey("VIDEO") ||
                            codecs.none { it.startsWith("avc1.") || it.startsWith("avc3.") } ||
                            codecs.none { it.startsWith("mp4a.") }) continue
                        variants += Variant(resolve(base, line), width, height, a["FRAME-RATE"]?.toDoubleOrNull(), bandwidth, a, declaration)
                    }
                }
            }
            require(pending == null) { "Missing variant URI" }
            val audioGroups = common.filter { it.startsWith("#EXT-X-MEDIA:") }
                .map { attributes(it.substringAfter(':')) }.filter { it["TYPE"] == "AUDIO" }.mapNotNull { it["GROUP-ID"] }.toSet()
            return DlnaHlsPlaylist(base, common, variants.filter { it.attributes["AUDIO"]?.let(audioGroups::contains) ?: true })
        }

        /** Resolve segment, initialization, key and rendition URIs through the phone. */
        fun relayMedia(url: String, body: String, relay: (String, Boolean) -> String): String {
            val base = URI(url)
            resolve(base, url)
            return document(body).map { line ->
                if (line.startsWith('#')) rewriteAttributes(base, line, relay)
                else relay(resolve(base, line), false)
            }.joinToString("\n", postfix = "\n")
        }

        private fun rewriteAttributes(base: URI, line: String, relay: (String, Boolean) -> String): String {
            val playlist = line.startsWith("#EXT-X-MEDIA:") || line.startsWith("#EXT-X-I-FRAME-STREAM-INF:")
            return uriAttribute.replace(line) { match ->
                match.groupValues[1] + "URI=\"" + relay(resolve(base, match.groupValues[2]), playlist) + "\""
            }
        }
    }
}
