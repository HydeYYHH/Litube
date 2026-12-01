package com.hhst.youtubelite.music

import com.hhst.youtubelite.music.presentation.LyricsTranslator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsTranslatorTest {
    @Test fun preservesStructureAcrossChunksAndFullWidthMarkers() = runTest {
        val input = listOf("Line one", "Line two", "Line three", "Line four")
        val calls = mutableListOf<String>()
        val result = LyricsTranslator.translateLines(input, maxChunkLines = 2) { chunk ->
            calls += chunk
            when {
                "[1] Line one" in chunk -> "[1] 第一行\n【2】 第二行"
                else -> "[1] 第三行\n[2] 第四行"
            }
        }
        assertEquals(2, calls.size)
        assertEquals(listOf("第一行", "第二行", "第三行", "第四行"), result)
    }

    @Test fun fallsBackPerLineWhenChunkDropsMarkerOrCollapsesNewlines() = runTest {
        val input = listOf("Hello world", "Second line", "Third line")
        val result = LyricsTranslator.translateLines(input, maxChunkLines = 3) { chunk ->
            when {
                "[1] Hello world" in chunk && "[3] Third line" in chunk -> "你好世界 第二行 第三行"
                chunk == "Hello world" -> "你好世界"
                chunk == "Second line" -> "第二行"
                chunk == "Third line" -> "第三行"
                else -> null
            }
        }
        assertEquals(listOf("你好世界", "第二行", "第三行"), result)
    }

    @Test fun alignsWhenBlankLinesOrExtraBlankSeparatorsArePresent() = runTest {
        val input = listOf("Verse one", "", "Verse two")
        val result = LyricsTranslator.translateLines(input) { "[1] 第一段\n\n[2] 第二段" }
        assertEquals(listOf("第一段", "", "第二段"), result)
    }

    @Test fun splitsCollapsedSingleLineMarkersWithoutLeakingNumbers() = runTest {
        val input = listOf(
            "And then we hug each other (And then we hug each other)",
            "You got me feeling like a psycho, psycho",
            "You look at us and keep saying, keep saying",
        )
        val result = LyricsTranslator.translateLines(input) {
            "[1] 然后我们彼此拥抱[2] 你让我感觉像个疯子 [3] 你看着我们不停地说"
        }
        assertEquals(
            listOf("然后我们彼此拥抱", "你让我感觉像个疯子", "你看着我们不停地说"),
            result,
        )
    }

    @Test fun handlesFullWidthSpacedMarkersAndPartialDrops() = runTest {
        val input = listOf("Line one", "Line two", "Line three")
        val result = LyricsTranslator.translateLines(input) { chunk ->
            when {
                "[1] Line one" in chunk -> "【 1 】 一 [ 3 ] 三"
                chunk == "Line two" -> "[2] 二"
                else -> null
            }
        }
        assertEquals(listOf("一", "二", "三"), result)
    }
}
