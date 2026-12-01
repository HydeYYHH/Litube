package com.hhst.youtubelite.player

import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.content.KeywordFilters
import com.hhst.youtubelite.core.JsonCache
import com.hhst.youtubelite.extractor.VideoId
import com.hhst.youtubelite.music.domain.MusicMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueRepositoryTest {
    @Test fun aQueueOfRepeatedSongsStaysBoundedAndKeepsThePlayingOccurrence() {
        val repo = QueueRepository(MemJsonCache())
        val song = item("song").copy(music = MusicMetadata(), entryId = "playing")
        repo.replace(listOf(song))
        repo.select(song.entryId)
        repo.append((1..1100).map { song.copy(entryId = "repeat-$it") })
        assertEquals(1000, repo.state.value.items.size)
        assertTrue(repo.state.value.items.any { it.entryId == song.entryId })
    }

    @Test fun repeatedSongsKeepOccurrenceIdentityAcrossNavigationReorderingAndRestart() {
        val cache = MemJsonCache()
        val repo = QueueRepository(cache)
        val metadata = MusicMetadata()
        val one = item("song").copy(entryId = "first", music = metadata)
        val two = one.copy(entryId = "second")
        val video = item("video")
        repo.replace(listOf(one, two, video))
        repo.select(one.entryId)
        assertEquals(two.entryId, repo.nextStrict(one.videoId)?.entryId)
        repo.select(two.entryId)
        assertEquals(video.videoId, repo.nextStrict(two.videoId)?.videoId)
        assertEquals(one.entryId, repo.previous(two.videoId)?.entryId)
        repo.move(1, 2)
        val restored = QueueRepository(cache)
        assertEquals(listOf("first", video.entryId, "second"), restored.state.value.items.map { it.entryId })
        assertEquals("second", restored.state.value.currentEntryId)
        restored.remove("first")
        assertEquals(2, restored.state.value.items.size)
        assertEquals(metadata, restored.state.value.items.last().music)
    }

    @Test fun filteringSkipsHiddenEntriesAndMovesVisibleRowsWithoutDeletingStoredItems() {
        val original = KeywordFilters.state.value.rules
        try {
            KeywordFilters.update(KeywordFilterRules())
            val cache = MemJsonCache()
            val repo = QueueRepository(cache)
            val first = item("a").copy(title = "Allowed first")
            val hidden = item("b").copy(title = "Ordinary title", author = "Blocked author")
            val last = item("c").copy(title = "Allowed last")
            listOf(first, hidden, last).forEach { repo.add(it) }
            KeywordFilters.update(KeywordFilterRules(true, listOf("BLOCKED")))
            repo.refreshKeywordFilters()
            assertEquals(listOf(first.videoId, last.videoId), repo.state.value.items.map { it.videoId })
            assertEquals(last.videoId, repo.nextStrict(first.videoId)?.videoId)
            repo.move(0, 1)
            assertEquals(listOf(last.videoId, first.videoId), repo.state.value.items.map { it.videoId })
            assertEquals(first.videoId, repo.nextStrict(last.videoId)?.videoId)
            KeywordFilters.update(KeywordFilterRules())
            repo.refreshKeywordFilters()
            assertEquals(3, repo.state.value.items.size)
            val restored = QueueRepository(cache).state.value.items
            assertEquals(repo.state.value.items, restored)
            assertTrue(restored.any { it.videoId == hidden.videoId && it.author == hidden.author })
        } finally { KeywordFilters.update(original) }
    }

    /** Real video ids are 11 chars; pad so [VideoId.parse] accepts fixtures. */
    private fun fixtureVideoId(raw: String) = raw.padEnd(11, 'x').take(11)

    private fun item(id: String): QueueItem {
        val videoId = fixtureVideoId(id)
        return QueueItem(
            videoId = videoId,
            url = "https://m.youtube.com/watch?v=$videoId",
            title = "T$id",
        )
    }

    @Test
    fun add_capsAtMaxItems() {
        val repo = QueueRepository(MemJsonCache())
        repeat(60) { repo.add(item("v$it")) }
        assertEquals(50, repo.state.value.items.size)
        assertEquals(fixtureVideoId("v10"), repo.state.value.items.first().videoId)
        assertEquals(fixtureVideoId("v59"), repo.state.value.items.last().videoId)
    }

    @Test
    fun add_canonicalizesUrlAndThumbnail() {
        val repo = QueueRepository(MemJsonCache())
        repo.add(
            QueueItem(
                videoId = "",
                url = "https://evil.example/watch?v=dQw4w9WgXcQ",
                title = "  Hello  ",
                thumbnailUrl = "https://evil.example/huge.bmp",
            ),
        )
        val queued = repo.state.value.items.single()
        assertEquals("dQw4w9WgXcQ", queued.videoId)
        assertEquals(VideoId.watchUrl("dQw4w9WgXcQ"), queued.url)
        assertEquals("Hello", queued.title)
        assertEquals(VideoId.thumbnailUrl("dQw4w9WgXcQ"), queued.thumbnailUrl)
    }

    @Test
    fun add_rejectsUnparseable() {
        val repo = QueueRepository(MemJsonCache())
        repo.add(QueueItem(videoId = "nope", url = "https://example.com", title = "x"))
        assertTrue(repo.state.value.items.isEmpty())
    }

    @Test
    fun add_remove_persisted() {
        val repo = QueueRepository(MemJsonCache())
        repo.add(item("a"))
        repo.add(item("b"))
        assertEquals(2, repo.state.value.items.size)
        repo.remove(fixtureVideoId("a"))
        assertEquals(listOf(fixtureVideoId("b")), repo.state.value.items.map { it.videoId })
    }

    @Test
    fun nextStrict_stopsAtTail_previous_nullAtHead() {
        val repo = QueueRepository(MemJsonCache())
        repo.add(item("a")); repo.add(item("b")); repo.add(item("c"))
        assertEquals(fixtureVideoId("b"), repo.nextStrict(fixtureVideoId("a"))?.videoId)
        assertNull(repo.nextStrict(fixtureVideoId("c")))
        assertNull(repo.previous(fixtureVideoId("a")))
        assertEquals(fixtureVideoId("a"), repo.previous(fixtureVideoId("b"))?.videoId)
    }

    @Test
    fun random_excludesCurrent() {
        val repo = QueueRepository(MemJsonCache())
        repo.add(item("a")); repo.add(item("b"))
        repeat(20) {
            assertTrue(repo.random(fixtureVideoId("a"))?.videoId == fixtureVideoId("b"))
        }
    }

    @Test
    fun move_reorders() {
        val repo = QueueRepository(MemJsonCache())
        repo.add(item("a")); repo.add(item("b")); repo.add(item("c"))
        repo.move(0, 2)
        assertEquals(listOf(fixtureVideoId("b"), fixtureVideoId("c"), fixtureVideoId("a")), repo.state.value.items.map { it.videoId })
        repo.move(5, 0)
        assertEquals(listOf(fixtureVideoId("b"), fixtureVideoId("c"), fixtureVideoId("a")), repo.state.value.items.map { it.videoId })
    }

    @Test
    fun nextStrict_nullWhenSingleItem_firstWhenCurrentMissing() {
        val repo = QueueRepository(MemJsonCache())
        repo.add(item("a"))
        assertNull(repo.nextStrict(fixtureVideoId("a")))
        assertEquals(fixtureVideoId("a"), repo.nextStrict("other")?.videoId)
        repo.add(item("b"))
        assertEquals(fixtureVideoId("b"), repo.nextStrict(fixtureVideoId("a"))?.videoId)
        assertNull(repo.nextStrict(fixtureVideoId("b")))
    }

    @Test
    fun upsertPlaying_mergesAndCaps() {
        val repo = QueueRepository(MemJsonCache())
        val id = fixtureVideoId("a")
        repo.upsertPlaying(QueueItem(videoId = id, url = "not-a-url", title = ""))
        repo.upsertPlaying(QueueItem(videoId = id, url = "not-a-url", title = "Alpha", author = "Ch"))
        repo.upsertPlaying(QueueItem(videoId = id, url = "not-a-url", title = ""))
        assertEquals(1, repo.state.value.items.size)
        assertEquals("Alpha", repo.state.value.items[0].title)
        assertEquals("Ch", repo.state.value.items[0].author)
        assertEquals(VideoId.watchUrl(id), repo.state.value.items[0].url)
    }

    @Test
    fun upsertPlaying_capsAtMaxItems() {
        val repo = QueueRepository(MemJsonCache())
        repeat(60) { repo.upsertPlaying(item("v$it")) }
        assertEquals(50, repo.state.value.items.size)
        assertEquals(fixtureVideoId("v10"), repo.state.value.items.first().videoId)
        assertEquals(fixtureVideoId("v59"), repo.state.value.items.last().videoId)
    }

    @Test
    fun addNext_insertsDirectlyAfterThePlayingItem() {
        val repo = QueueRepository(MemJsonCache())
        repo.add(item("a")); repo.add(item("b")); repo.add(item("c"))
        repo.upsertPlaying(item("b"))
        repo.addNext(item("n"))
        assertEquals(listOf(fixtureVideoId("a"), fixtureVideoId("b"), fixtureVideoId("n"), fixtureVideoId("c")),
            repo.state.value.items.map { it.videoId })
    }

    @Test
    fun addNext_movesAnAlreadyQueuedItemInsteadOfDuplicating() {
        val repo = QueueRepository(MemJsonCache())
        repo.add(item("a")); repo.add(item("b")); repo.add(item("c"))
        repo.upsertPlaying(item("a"))
        repo.addNext(item("c"))
        val ids = repo.state.value.items.map { it.videoId }
        assertEquals(listOf(fixtureVideoId("a"), fixtureVideoId("c"), fixtureVideoId("b")), ids)
        assertEquals(3, ids.distinct().size)
    }

    @Test
    fun addNext_keepsThePlayingItemAndNeverDuplicatesIt() {
        val repo = QueueRepository(MemJsonCache())
        repo.add(item("a")); repo.add(item("b"))
        repo.upsertPlaying(item("a"))
        repo.addNext(item("a"))
        assertEquals(listOf(fixtureVideoId("a"), fixtureVideoId("b")), repo.state.value.items.map { it.videoId })
    }

    @Test
    fun addNext_withoutAQueuedPlayingItem_landsAtTheHead() {
        val repo = QueueRepository(MemJsonCache())
        repo.add(item("a")); repo.add(item("b"))
        repo.addNext(item("n"))
        assertEquals(fixtureVideoId("n"), repo.state.value.items.first().videoId)
    }

    @Test
    fun addNext_isCapacityBoundedAndKeepsThePlayingItem() {
        val repo = QueueRepository(MemJsonCache())
        val playing = item("play")
        repo.upsertPlaying(playing)
        repeat(60) { repo.addNext(item("v$it")) }
        assertEquals(50, repo.state.value.items.size)
        assertTrue(repo.state.value.items.any { it.videoId == playing.videoId })
        assertEquals(playing.videoId, repo.state.value.items.first().videoId)
        assertEquals(fixtureVideoId("v59"), repo.state.value.items[1].videoId)
    }

    @Test
    fun add_stillAppendsAtTheTailAfterAddNext() {
        val repo = QueueRepository(MemJsonCache())
        repo.add(item("a")); repo.add(item("b"))
        repo.upsertPlaying(item("a"))
        repo.addNext(item("n"))
        repo.add(item("tail"))
        assertEquals(listOf(fixtureVideoId("a"), fixtureVideoId("n"), fixtureVideoId("b"), fixtureVideoId("tail")),
            repo.state.value.items.map { it.videoId })
    }

    @Test
    fun add_doesNotEvictPlayingItem() {
        val repo = QueueRepository(MemJsonCache())
        val playing = item("play")
        repo.upsertPlaying(playing)
        repeat(60) { repo.add(item("v$it")) }
        assertTrue(repo.state.value.items.any { it.videoId == playing.videoId })
        assertEquals(50, repo.state.value.items.size)
    }

    @Test
    fun stateRestored_fromCache() {
        val cache = MemJsonCache()
        QueueRepository(cache).apply { add(item("a")); setEnabled(true) }
        val restored = QueueRepository(cache)
        assertTrue(restored.state.value.enabled)
        assertEquals(listOf(fixtureVideoId("a")), restored.state.value.items.map { it.videoId })
    }

    @Test
    fun load_discardsNullEntriesAndNormalizesNullFields() {
        val cache = MemJsonCache()
        cache.put("queue:items", """[null,{"url":"https://youtu.be/dQw4w9WgXcQ","title":null},{"url":null,"videoId":null}]""", 0)

        val items = QueueRepository(cache).state.value.items
        assertEquals(1, items.size)
        assertEquals("dQw4w9WgXcQ", items.single().videoId)
        assertEquals("dQw4w9WgXcQ", items.single().title)
    }

    @Test
    fun load_deduplicatesPersistedVideoIds() {
        val cache = MemJsonCache()
        cache.put("queue:items", """[{"videoId":"dQw4w9WgXcQ","title":"First"},{"url":"https://youtu.be/dQw4w9WgXcQ","title":"Duplicate"}]""", 0)
        val items = QueueRepository(cache).state.value.items
        assertEquals(1, items.size)
        assertEquals("First", items.single().title)
    }

    @Test
    fun load_keepsEnabledWhenItemsKeyMissing() {
        val cache = MemJsonCache()
        cache.put("queue:enabled", "true", 0)
        val repo = QueueRepository(cache)
        assertTrue(repo.state.value.enabled)
        assertTrue(repo.state.value.items.isEmpty())
    }

    private val accountA = QueueOwner.account("acct-A")
    private val accountB = QueueOwner.account("acct-B")

    @Test fun switchingBetweenEmptyQueuesStillPublishesTheNewOwner() = runBlocking {
        var owner = QueueOwner.DEVICE
        val repo = QueueRepository(MemJsonCache()) { owner }
        val observed = mutableListOf<QueueState>()
        val collector = launch(Dispatchers.Unconfined) { repo.state.take(2).toList(observed) }
        try {
            owner = accountA
            repo.activate()
            withTimeout(1_000) { collector.join() }
            assertEquals(listOf(QueueOwner.DEVICE, accountA), observed.map { it.owner })
            repo.add(item("a1"), observed.last().owner)
            assertEquals(listOf(fixtureVideoId("a1")), repo.state.value.items.map { it.videoId })
            repo.clear(observed.first().owner)
            assertEquals(1, repo.state.value.items.size)
        } finally { collector.cancel() }
    }

    @Test
    fun activate_restoresEachOwnerOwnQueue() {
        var owner: QueueOwner = QueueOwner.DEVICE
        val repo = QueueRepository(MemJsonCache()) { owner }
        repo.activate()
        repo.add(item("d1")); repo.add(item("d2"))

        owner = accountA
        repo.activate()
        assertTrue(repo.state.value.items.isEmpty())
        repo.add(item("a1"))

        owner = accountB
        repo.activate()
        assertTrue(repo.state.value.items.isEmpty())
        repo.add(item("b1"))

        owner = QueueOwner.DEVICE
        repo.activate()
        assertEquals(listOf(fixtureVideoId("d1"), fixtureVideoId("d2")), repo.state.value.items.map { it.videoId })

        owner = accountA
        repo.activate()
        assertEquals(listOf(fixtureVideoId("a1")), repo.state.value.items.map { it.videoId })
        owner = accountB
        repo.activate()
        assertEquals(listOf(fixtureVideoId("b1")), repo.state.value.items.map { it.videoId })
    }

    @Test
    fun eachOwnerQueueSurvivesRestart() {
        var owner: QueueOwner = QueueOwner.DEVICE
        val cache = MemJsonCache()
        val repo = QueueRepository(cache) { owner }
        repo.activate()
        repo.add(item("d1")); repo.setEnabled(true)
        owner = accountA
        repo.activate()
        repo.add(item("a1"))

        val restored = QueueRepository(cache) { owner }
        restored.activate()
        assertEquals(listOf(fixtureVideoId("a1")), restored.state.value.items.map { it.videoId })
        val device = QueueRepository(cache) { QueueOwner.DEVICE }
        device.activate()
        assertEquals(listOf(fixtureVideoId("d1")), device.state.value.items.map { it.videoId })
        assertTrue(device.state.value.enabled)
    }

    @Test
    fun aLateWriteFromAPreviousOwnerIsDropped() {
        var owner: QueueOwner = QueueOwner.DEVICE
        val repo = QueueRepository(MemJsonCache()) { owner }
        repo.activate()
        repo.add(item("d1"))
        val stale = repo.currentOwner()

        owner = accountA
        repo.activate()
        repo.add(item("a1"))
        repo.setEnabled(true)
        repo.add(item("late"), stale)
        repo.remove(fixtureVideoId("a1"), stale)
        repo.clear(stale)
        repo.move(0, 0, stale)
        repo.setEnabled(false, stale)

        assertEquals(listOf(fixtureVideoId("a1")), repo.state.value.items.map { it.videoId })
        assertTrue(repo.state.value.enabled)
        // The stale write must not land in the new owner's storage either.
        owner = QueueOwner.DEVICE
        repo.activate()
        assertEquals(listOf(fixtureVideoId("d1")), repo.state.value.items.map { it.videoId })
    }

    @Test
    fun nullOwnerTokenAppliesToTheActiveOwner() {
        var owner: QueueOwner = QueueOwner.DEVICE
        val repo = QueueRepository(MemJsonCache()) { owner }
        repo.activate()
        repo.add(item("d1"))
        owner = accountA
        repo.activate()
        repo.add(item("a1"))
        assertEquals(listOf(fixtureVideoId("a1")), repo.state.value.items.map { it.videoId })
    }

    @Test
    fun enabledFlagIsPerOwner() {
        var owner: QueueOwner = QueueOwner.DEVICE
        val cache = MemJsonCache()
        val repo = QueueRepository(cache) { owner }
        repo.activate()
        repo.setEnabled(true)
        owner = accountA
        repo.activate()
        assertFalse(repo.state.value.enabled)
        repo.setEnabled(true)
        owner = QueueOwner.DEVICE
        repo.activate()
        assertTrue(repo.state.value.enabled)
    }

    @Test
    fun sameVideoInTwoOwnersStaysIsolated() {
        var owner: QueueOwner = QueueOwner.DEVICE
        val repo = QueueRepository(MemJsonCache()) { owner }
        repo.activate()
        repo.add(item("same"))
        owner = accountA
        repo.activate()
        repo.add(item("same"))
        repo.remove(fixtureVideoId("same"))
        assertTrue(repo.state.value.items.isEmpty())
        owner = QueueOwner.DEVICE
        repo.activate()
        assertEquals(listOf(fixtureVideoId("same")), repo.state.value.items.map { it.videoId })
    }

    @Test
    fun playNextAnchorIsPerOwner() {
        var owner: QueueOwner = QueueOwner.DEVICE
        val repo = QueueRepository(MemJsonCache()) { owner }
        repo.activate()
        repo.add(item("d1")); repo.add(item("d2"))
        repo.upsertPlaying(item("d1"))
        owner = accountA
        repo.activate()
        repo.add(item("a1")); repo.add(item("a2"))
        repo.upsertPlaying(item("a1"))
        repo.addNext(item("an"))

        owner = QueueOwner.DEVICE
        repo.activate()
        repo.addNext(item("dn"))
        assertEquals(listOf(fixtureVideoId("d1"), fixtureVideoId("dn"), fixtureVideoId("d2")), repo.state.value.items.map { it.videoId })

        owner = accountA
        repo.activate()
        assertEquals(listOf(fixtureVideoId("a1"), fixtureVideoId("an"), fixtureVideoId("a2")), repo.state.value.items.map { it.videoId })
    }

    @Test
    fun sameOwnerActivationKeepsStateWithoutReload() {
        var owner: QueueOwner = QueueOwner.DEVICE
        val repo = QueueRepository(MemJsonCache()) { owner }
        repo.activate()
        repo.upsertPlaying(item("d1"))
        repo.add(item("d2"))
        repo.activate()
        assertEquals(listOf(fixtureVideoId("d1"), fixtureVideoId("d2")), repo.state.value.items.map { it.videoId })
        repo.addNext(item("dn"))
        assertEquals(listOf(fixtureVideoId("d1"), fixtureVideoId("dn"), fixtureVideoId("d2")), repo.state.value.items.map { it.videoId })
    }

    @Test
    fun legacyGlobalQueueFallsBackToTheDeviceOwnerOnly() {
        val cache = MemJsonCache()
        cache.put("queue:items", """[{"videoId":"${fixtureVideoId("old")}","title":"Legacy"}]""", 0)
        cache.put("queue:enabled", "true", 0)

        var owner: QueueOwner = QueueOwner.DEVICE
        val device = QueueRepository(cache) { owner }
        device.activate()
        assertEquals(listOf(fixtureVideoId("old")), device.state.value.items.map { it.videoId })
        assertTrue(device.state.value.enabled)

        owner = accountA
        val account = QueueRepository(cache) { owner }
        account.activate()
        assertTrue(account.state.value.items.isEmpty())
        assertFalse(account.state.value.enabled)
    }

    @Test
    fun firstPerOwnerSaveStopsTheLegacyFallback() {
        val cache = MemJsonCache()
        cache.put("queue:items", """[{"videoId":"${fixtureVideoId("old")}","title":"Legacy"}]""", 0)
        val repo = QueueRepository(cache) { QueueOwner.DEVICE }
        repo.activate()
        assertEquals(listOf(fixtureVideoId("old")), repo.state.value.items.map { it.videoId })
        repo.clear()
        val reopened = QueueRepository(cache) { QueueOwner.DEVICE }
        reopened.activate()
        assertTrue(reopened.state.value.items.isEmpty())
    }

    @Test
    fun musicProgramRestoresItsSelectedOccurrenceAndPreservesTheManualQueue() {
        val cache = MemJsonCache()
        val repository = QueueRepository(cache)
        val earlier = item("earlier")
        val saved = item("saved")
        val playing = item("song").copy(music = MusicMetadata())
        val otherSource = playing.copy(entryId = "repeat")
        val recommended = item("radio")
        repository.add(earlier)
        repository.add(saved)
        repository.select(earlier.entryId)
        repository.startProgram(listOf(playing, otherSource), playing.entryId)
        repository.appendRecommendations(listOf(recommended), repository.currentOwner())

        assertEquals(listOf(earlier.entryId, playing.entryId, saved.entryId, otherSource.entryId, recommended.entryId),
            repository.state.value.items.map { it.entryId })
        assertEquals(playing.entryId, repository.state.value.currentEntryId)
        assertTrue(repository.state.value.items.last().recommended)
        repository.select(otherSource.entryId)

        val reopened = QueueRepository(cache)
        assertTrue(reopened.hasProgram())
        assertEquals(repository.state.value, reopened.state.value)
        assertEquals(otherSource.entryId, reopened.state.value.currentEntryId)

        reopened.remove(otherSource.entryId)
        assertNull(reopened.state.value.currentEntryId)
        assertNull(reopened.replaceCurrent(recommended))
        assertEquals(reopened.state.value, QueueRepository(cache).state.value)

        reopened.endProgram()
        assertFalse(reopened.hasProgram())
        assertEquals(listOf(earlier.entryId, saved.entryId), reopened.state.value.items.map { it.entryId })
        assertEquals(earlier.entryId, reopened.state.value.currentEntryId)
        assertEquals(reopened.state.value, QueueRepository(cache).state.value)
    }

    @Test
    fun activeMusicProgramBelongsToItsQueueOwner() {
        val cache = MemJsonCache()
        var owner = accountA
        val repository = QueueRepository(cache) { owner }
        val song = item("song").copy(music = MusicMetadata())
        repository.startProgram(listOf(song), song.entryId)

        owner = QueueOwner.DEVICE
        repository.activate()
        assertFalse(repository.hasProgram())
        assertTrue(repository.state.value.items.isEmpty())

        owner = accountA
        repository.activate()
        assertTrue(repository.hasProgram())
        assertEquals(song.entryId, repository.state.value.currentEntryId)
        assertEquals(accountA, repository.state.value.owner)
    }

    @Test
    fun clearRecommendationsKeepsManualSourceAndPlayingRecommendation() {
        val cache = MemJsonCache()
        val repository = QueueRepository(cache) { accountA }
        val source = item("source")
        val manual = item("manual")
        val playingRec = item("rec-playing")
        val queuedRec = item("rec-queued")
        repository.startProgram(listOf(source), source.entryId)
        repository.add(manual)
        repository.appendRecommendations(listOf(playingRec, queuedRec), repository.currentOwner())

        repository.clearRecommendations(repository.currentOwner())
        assertEquals(listOf(source.entryId, manual.entryId), repository.state.value.items.map { it.entryId })

        repository.appendRecommendations(listOf(playingRec, queuedRec), repository.currentOwner())
        repository.select(playingRec.entryId)
        repository.clearRecommendations(repository.currentOwner())
        assertEquals(
            listOf(source.entryId, manual.entryId, playingRec.entryId),
            repository.state.value.items.map { it.entryId },
        )
        assertEquals(playingRec.entryId, repository.state.value.currentEntryId)
    }

    @Test
    fun addAllEnablesQueueAppendsManualAndPromotesNonManualEntries() {
        val cache = MemJsonCache()
        val freshRepo = QueueRepository(cache) { accountA }
        assertFalse(freshRepo.state.value.enabled)
        val first = item("first")
        freshRepo.addAll(listOf(first), freshRepo.currentOwner())
        assertTrue(freshRepo.state.value.enabled)
        assertEquals(listOf(first.entryId), freshRepo.state.value.items.map { it.entryId })

        val programRepo = QueueRepository(MemJsonCache()) { accountA }
        val source = item("source")
        val rec = item("rec")
        val added = item("added")
        programRepo.startProgram(listOf(source), source.entryId)
        programRepo.appendRecommendations(listOf(rec), programRepo.currentOwner())
        assertEquals(QueueOrigin.RECOMMENDATION, programRepo.state.value.items[1].origin)

        programRepo.addAll(
            listOf(rec.copy(origin = QueueOrigin.MANUAL), added),
            programRepo.currentOwner(),
        )
        assertTrue(programRepo.state.value.enabled)
        assertEquals(listOf(source.entryId, rec.entryId, added.entryId), programRepo.state.value.items.map { it.entryId })
        assertEquals(QueueOrigin.SOURCE, programRepo.state.value.items[0].origin)
        assertEquals(QueueOrigin.MANUAL, programRepo.state.value.items[1].origin)
        assertEquals(QueueOrigin.MANUAL, programRepo.state.value.items[2].origin)
    }

    @Test
    fun movePromotesDraggedRecommendationIntoManualSection() {
        val cache = MemJsonCache()
        val repository = QueueRepository(cache) { accountA }
        val source = item("source")
        val rec = item("rec")
        repository.startProgram(listOf(source), source.entryId)
        repository.appendRecommendations(listOf(rec), repository.currentOwner())
        assertEquals(QueueOrigin.RECOMMENDATION, repository.state.value.items[1].origin)

        repository.move(1, 0, repository.currentOwner())
        assertEquals(listOf(rec.entryId, source.entryId), repository.state.value.items.map { it.entryId })
        assertEquals(QueueOrigin.MANUAL, repository.state.value.items[0].origin)
    }
}

/** In-memory JsonCache shared with PlayerViewModelTest (same package). */
class MemJsonCache : JsonCache {
    private val map = mutableMapOf<String, Any>()

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> get(key: String, type: Class<T>): T? = map[key] as? T

    override fun put(key: String, value: Any, ttlMs: Long) { map[key] = value }

    override fun invalidate(key: String) { map.remove(key) }
}
