package com.hhst.youtubelite.music.presentation

/**
 * Translates lyric lines in numbered chunks so stanza breaks and per-line alignment survive translation backends that normalize or collapse whitespace.
 */
object LyricsTranslator {
    private val markerToken = Regex("""[\[\【]\s*(\d+)\s*[\]\】]""")
    private val anyMarker = Regex("""[\[\【]\s*\d+\s*[\]\】]""")
    private val leadingMarker = Regex("""^\s*[\[\【]\s*\d+\s*[\]\】]\s*""")

    suspend fun translateLines(
        lines: List<String>,
        maxChunkLines: Int = 18,
        maxChunkChars: Int = 1100,
        translateChunk: suspend (String) -> String?,
    ): List<String>? {
        if (lines.isEmpty()) return emptyList()
        val result = MutableList(lines.size) { "" }
        val nonBlankIndices = lines.indices.filter { lines[it].isNotBlank() }
        if (nonBlankIndices.isEmpty()) return lines.map { "" }

        var offset = 0
        var translatedAny = false
        while (offset < nonBlankIndices.size) {
            val chunkIndices = mutableListOf<Int>()
            var chars = 0
            while (offset < nonBlankIndices.size && chunkIndices.size < maxChunkLines) {
                val idx = nonBlankIndices[offset]
                val formattedLen = lines[idx].length + 9
                if (chunkIndices.isNotEmpty() && chars + formattedLen > maxChunkChars) break
                chunkIndices += idx
                chars += formattedLen
                offset++
            }
            val prompt = chunkIndices.mapIndexed { pos, idx -> "[${pos + 1}] ${lines[idx].trim()}" }.joinToString("\n\n")
            val raw = translateChunk(prompt)?.takeIf { it.isNotBlank() } ?: continue
            val parsed = parseChunk(raw, chunkIndices.size)
            for (pos in chunkIndices.indices) {
                val targetIndex = chunkIndices[pos]
                val candidate = parsed[pos]?.takeIf { it.isNotBlank() }
                    ?: if (chunkIndices.size == 1) stripMarker(raw).takeIf { it.isNotBlank() } else null
                val resolved = candidate ?: translateChunk(lines[targetIndex].trim())?.let(::stripMarker)?.takeIf { it.isNotBlank() }
                if (resolved != null) {
                    result[targetIndex] = resolved
                    translatedAny = true
                }
            }
        }
        return if (translatedAny) result else null
    }

    private fun parseChunk(raw: String, expectedCount: Int): Map<Int, String> {
        val validMatches = markerToken.findAll(raw).mapNotNull { match ->
            val number = match.groupValues[1].toIntOrNull()
            if (number != null && number in 1..expectedCount) number to match else null
        }.toList()
        if (validMatches.isNotEmpty()) {
            val mapped = LinkedHashMap<Int, String>()
            for (i in validMatches.indices) {
                val (number, match) = validMatches[i]
                val contentStart = match.range.last + 1
                val contentEnd = if (i + 1 < validMatches.size) validMatches[i + 1].second.range.first else raw.length
                if (contentStart <= contentEnd) {
                    val segment = cleanSegment(raw.substring(contentStart, contentEnd))
                    if (segment.isNotEmpty()) {
                        val key = number - 1
                        val existing = mapped[key]
                        mapped[key] = if (existing == null) segment else "$existing $segment"
                    }
                }
            }
            if (mapped.isNotEmpty()) return mapped
        }
        val plain = raw.lines().map { stripMarker(it).trim() }.filter { it.isNotEmpty() }
        if (plain.size == expectedCount) {
            return plain.mapIndexed { index, text -> index to text }.toMap()
        }
        return emptyMap()
    }

    private fun cleanSegment(segment: String): String = segment
        .replace(anyMarker, " ")
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString(" ")
        .trim()

    private fun stripMarker(text: String): String =
        text.trim().replaceFirst(leadingMarker, "").replace(anyMarker, " ").trim()
}
