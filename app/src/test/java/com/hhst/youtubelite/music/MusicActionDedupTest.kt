package com.hhst.youtubelite.music

import com.hhst.youtubelite.music.domain.MusicCommand
import com.hhst.youtubelite.music.presentation.deduplicateSubscribeCommands
import org.junit.Assert.assertEquals
import org.junit.Test

class MusicActionDedupTest {
    @Test
    fun neverEmitsBothSubscribeAndUnsubscribeCommands() {
        val input = listOf(
            MusicCommand("Share", "k-share"),
            MusicCommand("Subscribe", "k-sub", selected = false),
            MusicCommand("Unsubscribe", "k-unsub", selected = false),
            MusicCommand("Start radio", "k-radio"),
        )
        val filtered = deduplicateSubscribeCommands(input)
        assertEquals(listOf("Share", "Subscribe", "Start radio"), filtered.map { it.title })
    }

    @Test
    fun keepsSelectedSubscriptionToggleWhenMultiplePresent() {
        val input = listOf(
            MusicCommand("Subscribe", "k-sub", selected = false),
            MusicCommand("Unsubscribe", "k-unsub", selected = true),
        )
        val filtered = deduplicateSubscribeCommands(input)
        assertEquals(listOf("Unsubscribe"), filtered.map { it.title })
    }
}
