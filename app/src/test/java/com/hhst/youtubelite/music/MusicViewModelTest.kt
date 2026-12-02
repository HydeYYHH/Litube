package com.hhst.youtubelite.music

import androidx.lifecycle.SavedStateHandle
import com.hhst.youtubelite.music.domain.*
import com.hhst.youtubelite.music.presentation.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import com.hhst.youtubelite.content.KeywordFilterRules
import com.hhst.youtubelite.content.KeywordFilters
import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class MusicViewModelTest {
    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun cleanup() { Dispatchers.resetMain() }

    @Test fun intentDefaultBrowseSelectsTheDirectLibraryRoot() = runTest {
        val request=MusicRequest(MusicTab.Library.browseId)
        val model=MusicViewModel(Pages(),SavedStateHandle(mapOf("music_browse" to request.browseId)),initialRequest=request)
        advanceUntilIdle()
        assertEquals(MusicTab.Library,model.state.value.tab)
        assertEquals(request,model.state.value.request)
    }

    @Test fun intentDefaultBrowseSelectsTheDirectExploreRoot() = runTest {
        val request=MusicRequest(MusicTab.Explore.browseId)
        val model=MusicViewModel(Pages(),SavedStateHandle(mapOf("music_browse" to request.browseId)),initialRequest=request)
        advanceUntilIdle()
        assertEquals(MusicTab.Explore,model.state.value.tab)
        assertEquals(request,model.state.value.request)
    }

    @Test fun directLibraryDetailInvalidatesOnTheSameLibraryChangeAsUiNavigation() = runTest {
        var reads=0
        val repo=object:MusicRepository by Pages() {
            override suspend fun page(request:MusicRequest):MusicPage { reads++;return MusicPage(title=request.browseId) }
        }
        val request=MusicRequest(MusicTab.Library.browseId)
        val model=MusicViewModel(repo,SavedStateHandle(mapOf("music_browse" to request.browseId)),initialRequest=request)
        advanceUntilIdle();model.open(MusicRequest("VLalbum"));advanceUntilIdle()
        val before=reads
        model.invalidateLibrary();advanceUntilIdle()
        assertEquals(before+1,reads)
        assertEquals(MusicTab.Library,model.state.value.tab)
    }

    @Test fun explicitV4SavedTabAndBackStackStillWinOverTheIncomingRoot() = runTest {
        val saved=SavedStateHandle(mapOf("music_tab" to "Library","music_browse" to "VLalbum",
            "music_stack" to arrayListOf(MusicTab.Library.browseId,"")))
        val model=MusicViewModel(Pages(),saved,initialRequest=MusicRequest(MusicTab.Explore.browseId))
        advanceUntilIdle()
        assertEquals(MusicTab.Library,model.state.value.tab)
        assertEquals("VLalbum",model.state.value.request.browseId)
        assertEquals(1,model.state.value.depth)
        assertTrue(model.back());advanceUntilIdle()
        assertEquals(MusicTab.Library.browseId,model.state.value.request.browseId)
    }

    @Test fun tabsRetainTheirPageAndDetailBackRestoresTheOpenedLibrary() = runTest {
        val model = MusicViewModel(Pages(), SavedStateHandle())
        advanceUntilIdle()
        model.tab(MusicTab.Library)
        advanceUntilIdle()
        model.open(MusicRequest("album"))
        advanceUntilIdle()
        assertEquals("album", model.state.value.page?.title)
        assertTrue(model.back())
        assertEquals(MusicTab.Library.browseId, model.state.value.page?.title)
        model.tab(MusicTab.Home)
        assertEquals(MusicTab.Home.browseId, model.state.value.page?.title)
    }

    @Test fun homeCategoriesKeepTheirNavigationAcrossLibraryAndFilterResponses() = runTest {
        val categories = listOf(MusicCommand("Relax", "relax-v1", selectionId = "relax"),
            MusicCommand("Feel good", "feel-v1", selectionId = "feel"))
        val requestedFilters = mutableListOf<String>()
        var homeReads = 0
        val filtered = CompletableDeferred<MusicPage>()
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest) = MusicPage(title = request.browseId,
                filters = if (request.browseId == MusicTab.Home.browseId) {
                    if (homeReads++ == 0) categories else categories.reversed().map { it.copy(title = "Server changed ${it.title}") }
                } else emptyList())
            override suspend fun filter(key: String): MusicPage {
                requestedFilters += key
                return filtered.await()
            }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        advanceUntilIdle()
        model.tab(MusicTab.Library)
        assertEquals(categories, model.state.value.navigationFilters)
        advanceUntilIdle()
        assertTrue(model.state.value.page!!.filters.isEmpty())
        assertEquals(categories, model.state.value.navigationFilters)
        model.filter("relax")
        runCurrent()
        assertEquals(listOf("relax-v1"), requestedFilters)
        assertEquals(MusicTab.Home, model.state.value.tab)
        assertEquals("relax", model.state.value.filterId)
        assertEquals(categories, model.state.value.navigationFilters)
        filtered.complete(MusicPage(filters = listOf(MusicCommand("Changed title", "relax-v2", selectionId = "relax"))))
        advanceUntilIdle()
        assertEquals(listOf("Relax", "Feel good"), model.state.value.navigationFilters.map { it.title })
        assertEquals(listOf("relax", "feel"), model.state.value.navigationFilters.map { it.selectionId })
        assertEquals("relax-v2", model.state.value.navigationFilters.first().key)
        model.tab(MusicTab.Library)
        model.clearFilter()
        assertEquals(MusicTab.Home, model.state.value.tab)
        assertNull(model.state.value.filterId)
        assertEquals(listOf("Relax", "Feel good"), model.state.value.navigationFilters.map { it.title })
        advanceUntilIdle()
        assertEquals(listOf("Relax", "Feel good"), model.state.value.navigationFilters.map { it.title })
    }

    @Test fun sessionChangeRetiresPrivatePagesAndSectionPagingKeepsOtherShelves() = runTest {
        val model = MusicViewModel(Pages(), SavedStateHandle())
        advanceUntilIdle()
        model.more(0)
        advanceUntilIdle()
        assertEquals(2, model.state.value.page!!.sections[0].entries.size)
        assertEquals("second", model.state.value.page!!.sections[1].title)
        model.resetSession()
        assertNull(model.state.value.page)
        advanceUntilIdle()
        assertEquals(1, model.state.value.page!!.sections[0].entries.size)
    }

    @Test fun activeMusicLibraryKeepsRowsWhenAWriteInvalidatesItsCatalog() = runTest {
        val replacement = CompletableDeferred<MusicPage>()
        val initial = MusicPage(title = "Library", sections = listOf(MusicSection("Songs", listOf(MusicEntry(MusicKind.SONG, "First")))))
        var reads = 0
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest): MusicPage = if (++reads == 1) initial else replacement.await()
        }
        val model = MusicViewModel(repository, SavedStateHandle(), initialRequest = MusicRequest(MusicTab.Library.browseId))
        runCurrent()
        model.invalidateLibrary()
        runCurrent()
        assertTrue(model.state.value.loading)
        assertEquals(initial, model.state.value.page)
        replacement.complete(initial.copy(sections = emptyList()))
        advanceUntilIdle()
        assertFalse(model.state.value.loading)
        assertTrue(model.state.value.page?.entries.orEmpty().isEmpty())
    }

    @Test fun playAllEnumeratesEveryShelfBeforePublishingTheQueue() = runTest {
        val model = MusicViewModel(Pages(), SavedStateHandle())
        advanceUntilIdle()
        var played = emptyList<MusicEntry>()
        model.playAll({ played = it }, { throw it })
        advanceUntilIdle()
        assertEquals(listOf("one", "two"), played.map { it.title })
        assertFalse(model.state.value.playbackPending)
    }

    @Test fun refreshUsesTheSelectedServerFilter() = runTest {
        var filteredReads = 0
        val repository = object : MusicRepository by Pages() {
            override suspend fun filter(key: String): MusicPage {
                assertEquals("albums", key)
                filteredReads++
                return MusicPage(title = "Albums", filters = listOf(MusicCommand("Albums", key, true)))
            }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        advanceUntilIdle()
        model.filter("albums")
        advanceUntilIdle()
        model.refresh()
        advanceUntilIdle()
        assertEquals(2, filteredReads)
        assertEquals("Albums", model.state.value.page?.title)
    }

    @Test fun retriesTheFailedFilterAndRestoresItsIdentityWithAReissuedHandle() = runTest {
        var requests = 0
        var failed = false
        val calls = mutableListOf<String>()
        val request = MusicRequest("moods", "warm")
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest): MusicPage {
                assertEquals("moods", request.browseId)
                assertEquals("warm", request.params)
                requests++
                return MusicPage(title = "Root", filters = listOf(
                    MusicCommand("Albums", "issued-$requests", selectionId = "albums"),
                ))
            }
            override suspend fun filter(key: String): MusicPage {
                calls += key
                if (!failed) {
                    failed = true
                    throw CancellationException("Catalog cursor expired")
                }
                return MusicPage(title = "Albums")
            }
        }
        val saved = SavedStateHandle(mapOf("music_browse" to request.browseId, "music_params" to request.params))
        val model = MusicViewModel(repository, saved)
        advanceUntilIdle()
        model.filter("issued-1")
        advanceUntilIdle()
        assertTrue(model.state.value.failed)
        assertFalse(model.state.value.loading)
        model.refresh()
        advanceUntilIdle()
        assertEquals(listOf("issued-1", "issued-1"), calls)
        assertEquals("Albums", model.state.value.page?.title)
        val restored = MusicViewModel(repository, SavedStateHandle(mapOf(
            "music_browse" to saved.get<String>("music_browse"),
            "music_params" to saved.get<String>("music_params"),
            "music_filter" to saved.get<String>("music_filter"),
        )))
        advanceUntilIdle()
        assertEquals("issued-2", calls.last())
        assertTrue(restored.state.value.page?.filters?.singleOrNull()?.selected == true)
        restored.clearFilter()
        advanceUntilIdle()
        assertEquals(request, restored.state.value.request)
        assertEquals("Root", restored.state.value.page?.title)
    }

    @Test fun primaryShelfContinuationKeepsAlbumRowsTogether() = runTest {
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest) = MusicPage(sections = listOf(
                MusicSection("Tracks", listOf(MusicEntry(MusicKind.SONG, "First"))),
                MusicSection("More", listOf(MusicEntry(MusicKind.ALBUM, "Album"))),
            ), next = "albumNext", primaryShelfIndex = 0)

            override suspend fun next(cursor: String): MusicPage = MusicPage(sections = listOf(
                MusicSection("", listOf(MusicEntry(MusicKind.SONG, "Second"))),
            ))
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        advanceUntilIdle()
        model.more()
        advanceUntilIdle()
        assertEquals(listOf(listOf("First", "Second"), listOf("Album")),
            model.state.value.page!!.sections.map { section -> section.entries.map { it.title } })
    }

    @Test fun restoredDetailsKeepTheirBackStackAndNavigatingCancelsQueueEnumeration() = runTest {
        val saved = SavedStateHandle(mapOf("music_tab" to "Library", "music_browse" to "album",
            "music_stack" to arrayListOf(MusicTab.Library.browseId, "")))
        val repository = object : MusicRepository by Pages() {
            override suspend fun next(cursor: String): MusicPage { awaitCancellation() }
        }
        val model = MusicViewModel(repository, saved)
        advanceUntilIdle()
        assertEquals(1, model.state.value.depth)
        assertTrue(model.back())
        advanceUntilIdle()
        var played = false
        model.playAll({ played = true }, { throw it })
        runCurrent()
        assertTrue(model.state.value.playbackPending)
        model.tab(MusicTab.Home)
        advanceUntilIdle()
        model.tab(MusicTab.Library)
        assertFalse(model.state.value.playbackPending)
        assertFalse(played)
    }

    @Test fun clearFilterAndConcurrentHorizontalVerticalInfiniteScrollWorkIndependently() = runTest {
        var pageCalls = 0
        var failNext = false
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest): MusicPage {
                pageCalls++
                return MusicPage(
                    title = request.browseId,
                    sections = listOf(MusicSection("shelf", listOf(MusicEntry(MusicKind.SONG, "s1")), next = "shelf-more")),
                    next = "page-more",
                )
            }
            override suspend fun filter(key: String) = MusicPage(
                title = "Filtered",
                filters = listOf(MusicCommand("Filtered", key, selected = true)),
                next = null,
            )
            override suspend fun next(cursor: String): MusicPage {
                if (failNext) error("network")
                return when (cursor) {
                    "shelf-more" -> MusicPage(sections = listOf(MusicSection("", listOf(MusicEntry(MusicKind.SONG, "s2")), next = null)))
                    "page-more" -> MusicPage(sections = listOf(MusicSection("added", listOf(MusicEntry(MusicKind.SONG, "p1")))), next = null)
                    else -> error("unexpected $cursor")
                }
            }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        advanceUntilIdle()
        assertEquals(1, pageCalls)

        model.more(0)
        model.more(null)
        advanceUntilIdle()
        assertEquals(listOf("s1", "s2"), model.state.value.page!!.sections[0].entries.map { it.title })
        assertEquals("added", model.state.value.page!!.sections[1].title)

        model.filter("mood")
        advanceUntilIdle()
        assertEquals("Filtered", model.state.value.page?.title)
        model.clearFilter()
        advanceUntilIdle()
        assertEquals(2, pageCalls)
        assertEquals(MusicTab.Home.browseId, model.state.value.page?.title)

        failNext = true
        model.more(0)
        advanceUntilIdle()
        assertTrue(0 in model.state.value.failedSections)
        failNext = false
        model.more(0)
        advanceUntilIdle()
        assertFalse(0 in model.state.value.failedSections)
        assertEquals(listOf("s1", "s2"), model.state.value.page!!.sections[0].entries.map { it.title })
    }

    @Test fun directBrowseInitializesAtDepthZeroAndDeduplicatesReopen() = runTest {
        val model = MusicViewModel(Pages(), SavedStateHandle(), initialRequest = MusicRequest("MPRE_album"))
        advanceUntilIdle()
        assertEquals(0, model.state.value.depth)
        assertFalse(model.state.value.isRootTab)
        assertEquals("MPRE_album", model.state.value.page?.title)
        assertFalse(model.back())
        model.open(MusicRequest("MPRE_album"))
        assertEquals(0, model.state.value.depth)
        model.open(MusicRequest("UC_artist"))
        advanceUntilIdle()
        assertEquals(1, model.state.value.depth)
        assertTrue(model.back())
        assertEquals(0, model.state.value.depth)
        assertFalse(model.back())
    }

    @Test fun aPendingCommandDoesNotBlockCollectionPlaybackOrLoseItsOwnPendingKey() = runTest {
        val writeGate = CompletableDeferred<Unit>()
        var writes = 0
        var reads = 0
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest): MusicPage { reads++; return actionPage("One") }
            override suspend fun perform(key: String) { writes++; writeGate.await() }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        runCurrent()
        model.command(MusicCommand("Follow", "follow"), { throw it })
        runCurrent()
        var played = emptyList<MusicEntry>()
        model.playAll({ played = it }, { throw it })
        runCurrent()
        assertEquals(listOf("One"), played.map { it.title })
        assertEquals("follow", model.state.value.pendingCommandKey)
        assertEquals(1, writes)
        writeGate.complete(Unit)
        advanceUntilIdle()
        assertNull(model.state.value.pendingCommandKey)
        assertEquals(2, reads)
    }

    @Test fun writeCompletionAndItsRefreshDoNotCancelACollectionBeingPrepared() = runTest {
        val writeGate = CompletableDeferred<Unit>()
        val nextGate = CompletableDeferred<MusicPage>()
        var nextCalls = 0
        var nextCancelled = false
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest) = actionPage("One", "more")
            override suspend fun perform(key: String) { writeGate.await() }
            override suspend fun next(cursor: String): MusicPage {
                nextCalls++
                try { return nextGate.await() }
                catch (cancelled: CancellationException) { nextCancelled = true; throw cancelled }
            }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        runCurrent()
        model.command(MusicCommand("Follow", "follow"), { throw it })
        var played = emptyList<MusicEntry>()
        model.playAll({ played = it }, { throw it })
        runCurrent()
        assertEquals(1, nextCalls)
        writeGate.complete(Unit)
        runCurrent()
        assertNull(model.state.value.pendingCommandKey)
        assertFalse(nextCancelled)
        assertTrue(played.isEmpty())
        nextGate.complete(actionPage("Two"))
        advanceUntilIdle()
        assertEquals(listOf("One", "Two"), played.map { it.title })
    }

    @Test fun collectionPreparationDoesNotBlockACommandAndSamePageRefreshKeepsBothOwners() = runTest {
        val writeGate = CompletableDeferred<Unit>()
        val nextGate = CompletableDeferred<MusicPage>()
        var writes = 0
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest) = actionPage("One", "more")
            override suspend fun next(cursor: String) = nextGate.await()
            override suspend fun perform(key: String) { writes++; writeGate.await() }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        runCurrent()
        var played = emptyList<MusicEntry>()
        model.playAll({ played = it }, { throw it })
        runCurrent()
        model.command(MusicCommand("Follow", "follow"), { throw it })
        runCurrent()
        assertEquals(1, writes)
        model.refresh()
        runCurrent()
        nextGate.complete(actionPage("Two"))
        runCurrent()
        assertEquals(listOf("One", "Two"), played.map { it.title })
        assertEquals("follow", model.state.value.pendingCommandKey)
        writeGate.complete(Unit)
        advanceUntilIdle()
        assertNull(model.state.value.pendingCommandKey)
    }

    @Test fun aReadRefreshDoesNotRetireThePendingCommandsCompletionOrPermitADuplicate() = runTest {
        val writeGate = CompletableDeferred<Unit>()
        var writes = 0
        var reads = 0
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest): MusicPage { reads++; return actionPage("One") }
            override suspend fun perform(key: String) { writes++; writeGate.await() }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        runCurrent()
        val command = MusicCommand("Follow", "follow")
        model.command(command, { throw it })
        runCurrent()
        model.refresh()
        runCurrent()
        model.command(command, { throw it })
        runCurrent()
        assertEquals(1, writes)
        writeGate.complete(Unit)
        advanceUntilIdle()
        assertNull(model.state.value.pendingCommandKey)
        assertEquals(3, reads)
    }

    @Test fun choosingAFilterRetiresOldCommandFeedbackAndDoesNotReloadOverTheFilter() = runTest {
        val writeGate = CompletableDeferred<Unit>()
        var reads = 0
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest): MusicPage { reads++; return actionPage("One") }
            override suspend fun filter(key: String) = actionPage("Filtered").copy(title = "Filtered")
            override suspend fun perform(key: String) { writeGate.await() }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        runCurrent()
        model.command(MusicCommand("Follow", "follow"), { throw it })
        runCurrent()
        model.filter("albums")
        runCurrent()
        assertNull(model.state.value.pendingCommandKey)
        writeGate.complete(Unit)
        advanceUntilIdle()
        assertEquals("Filtered", model.state.value.page?.title)
        assertEquals("albums", model.state.value.filterId)
        assertEquals(1, reads)
    }

    @Test fun changingTheSessionFencesBothLateCollectionAndWriteCompletions() = runTest {
        val writeGate = CompletableDeferred<Unit>()
        val nextGate = CompletableDeferred<MusicPage>()
        var reads = 0
        var writes = 0
        var played = false
        var failures = 0
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest): MusicPage {
                reads++
                return actionPage(if (reads == 1) "Old" else "Fresh", if (reads == 1) "more" else null)
            }
            override suspend fun next(cursor: String) = withContext(NonCancellable) { nextGate.await() }
            override suspend fun perform(key: String) {
                writes++
                withContext(NonCancellable) { writeGate.await() }
            }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        runCurrent()
        model.playAll({ played = true }, { failures++ })
        model.command(MusicCommand("Follow", "follow"), { failures++ })
        runCurrent()
        assertEquals(1, writes)
        model.resetSession()
        runCurrent()
        writeGate.complete(Unit)
        nextGate.complete(actionPage("Late"))
        advanceUntilIdle()
        assertFalse(played)
        assertEquals(0, failures)
        assertEquals(listOf("Fresh"), model.state.value.page!!.entries.map { it.title })
        assertNull(model.state.value.pendingCommandKey)
        assertEquals(2, reads)
    }

    @Test fun commandFailureDoesNotCancelTheIndependentlyPreparedCollection() = runTest {
        val writeGate = CompletableDeferred<Unit>()
        val nextGate = CompletableDeferred<MusicPage>()
        var writes = 0
        var failures = 0
        var played = emptyList<MusicEntry>()
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest) = actionPage("One", "more")
            override suspend fun next(cursor: String) = nextGate.await()
            override suspend fun perform(key: String) { writes++; writeGate.await(); throw IOException("fixture-write-failure") }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        runCurrent()
        model.playAll({ played = it }, { throw it })
        model.command(MusicCommand("Follow", "follow"), { failures++ })
        runCurrent()
        assertEquals(1, writes)
        writeGate.complete(Unit)
        runCurrent()
        assertEquals(1, failures)
        assertNull(model.state.value.pendingCommandKey)
        nextGate.complete(actionPage("Two"))
        advanceUntilIdle()
        assertEquals(listOf("One", "Two"), played.map { it.title })
    }


    @Test fun repeatedCompleteProgramKeepsOrderAndOccurrencesWithoutRereading() = runTest {
        var reads = 0
        val page = reusePage("One", "a")
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest) = page
            override suspend fun next(cursor: String): MusicPage {
                reads++
                delay(200)
                return if (cursor == "a") reusePage("Two", "b") else reusePage("One again")
            }
        }
        val model = MusicViewModel(repository, SavedStateHandle(), now = { testScheduler.currentTime })
        advanceUntilIdle()
        val queues = mutableListOf<List<MusicEntry>>()
        model.playAll({ queues += it }, { throw it })
        advanceUntilIdle()
        assertEquals(2, reads)
        val started = testScheduler.currentTime
        model.playAll({ queues += it }, { throw it })
        advanceUntilIdle()
        assertEquals(2, reads)
        assertEquals(started, testScheduler.currentTime)
        assertEquals(listOf("One", "Two", "One again"), queues.first().map { it.title })
        assertEquals(queues.first(), queues.last())
    }

    @Test fun reuseExpiresAndBackwardsClockDoesNotReviveIt() = runTest {
        var clock = 1_000L
        var reads = 0
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest) = reusePage("One", "a")
            override suspend fun next(cursor: String): MusicPage { reads++; return reusePage("Two") }
        }
        val model = MusicViewModel(repository, SavedStateHandle(), now = { clock })
        advanceUntilIdle()
        fun play() { model.playAll({}, { throw it }) }
        play(); advanceUntilIdle()
        clock += 60_000
        play(); advanceUntilIdle()
        assertEquals(2, reads)
        clock -= 1
        play(); advanceUntilIdle()
        assertEquals(3, reads)
    }

    @Test fun explicitRefreshRetiresReuseEvenWhenRepositoryReturnsTheSamePageObject() = runTest {
        var reads = 0
        val samePage = reusePage("One", "a")
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest) = samePage
            override suspend fun next(cursor: String): MusicPage { reads++; return reusePage("Two") }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        advanceUntilIdle()
        model.playAll({}, { throw it }); advanceUntilIdle()
        model.refresh(); advanceUntilIdle()
        model.playAll({}, { throw it }); advanceUntilIdle()
        assertEquals(2, reads)
    }

    @Test fun aScheduledReuseCannotSurviveAConcurrentCommandStart() = runTest {
        var reads = 0
        val write = CompletableDeferred<Unit>()
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest) = reusePage("One", "a")
            override suspend fun next(cursor: String): MusicPage { reads++; return reusePage("Two") }
            override suspend fun perform(key: String) { write.await() }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        advanceUntilIdle()
        model.playAll({}, { throw it }); advanceUntilIdle()
        model.playAll({}, { throw it })
        model.command(MusicCommand("Follow", "follow"), { throw it })
        runCurrent()
        assertEquals(2, reads)
        assertTrue(model.state.value.commandPending)
        assertFalse(model.state.value.playbackPending)
        model.playAll({}, { throw it }); runCurrent()
        assertEquals(3, reads)
        write.complete(Unit)
        advanceUntilIdle()
    }

    @Test fun keywordRevisionChangeAndReturnInvalidatePreparedEntries() = runTest {
        val previous = KeywordFilters.state.value.rules
        var reads = 0
        try {
            KeywordFilters.update(KeywordFilterRules())
            val repository = object : MusicRepository by Pages() {
                override suspend fun page(request: MusicRequest) = reusePage("One", "a")
                override suspend fun next(cursor: String): MusicPage { reads++; return reusePage("Two") }
            }
            val model = MusicViewModel(repository, SavedStateHandle())
            advanceUntilIdle()
            model.playAll({}, { throw it }); advanceUntilIdle()
            KeywordFilters.update(KeywordFilterRules(true, listOf("Two")))
            KeywordFilters.update(KeywordFilterRules())
            var played = emptyList<MusicEntry>()
            model.playAll({ played = it }, { throw it }); advanceUntilIdle()
            assertEquals(2, reads)
            assertEquals(listOf("One", "Two"), played.map { it.title })
        } finally { KeywordFilters.update(previous) }
    }

    @Test fun navigationAndSessionResetCannotReuseThePreviousProgram() = runTest {
        var reads = 0
        val samePage = reusePage("One", "a")
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest) = samePage
            override suspend fun next(cursor: String): MusicPage { reads++; return reusePage("Two") }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        advanceUntilIdle()
        model.playAll({}, { throw it }); advanceUntilIdle()
        model.open(MusicRequest("other")); advanceUntilIdle()
        assertTrue(model.back()); advanceUntilIdle()
        model.playAll({}, { throw it }); advanceUntilIdle()
        model.resetSession(); advanceUntilIdle()
        model.playAll({}, { throw it }); advanceUntilIdle()
        assertEquals(3, reads)
    }

    @Test fun partialFailureIsNeverPublishedOrReused() = runTest {
        val calls = mutableListOf<String>()
        var fail = true
        var failures = 0
        var ready = 0
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest) = reusePage("One", "a")
            override suspend fun next(cursor: String): MusicPage {
                calls += cursor
                if (cursor == "b" && fail) { fail = false; throw IOException("fixture") }
                return if (cursor == "a") reusePage("Two", "b") else reusePage("Three")
            }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        advanceUntilIdle()
        model.playAll({ ready++ }, { failures++ }); advanceUntilIdle()
        assertEquals(0, ready); assertEquals(1, failures)
        model.playAll({ ready++ }, { failures++ }); advanceUntilIdle()
        assertEquals(listOf("a", "b", "a", "b"), calls)
        assertEquals(1, ready); assertEquals(1, failures)
    }

    @Test fun changedPageRowsDoNotReuseTheOldEnumeration() = runTest {
        var reads = 0
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest) = reusePage("One", "a")
            override suspend fun next(cursor: String): MusicPage { reads++; return reusePage("Two") }
        }
        val model = MusicViewModel(repository, SavedStateHandle())
        advanceUntilIdle()
        model.playAll({}, { throw it }); advanceUntilIdle()
        model.more(); advanceUntilIdle()
        var played = emptyList<MusicEntry>()
        model.playAll({ played = it }, { throw it }); advanceUntilIdle()
        assertEquals(2, reads)
        assertEquals(listOf("One", "Two"), played.map { it.title })
    }

    @Test fun libraryMutationInvalidatesPreparedHomeCollectionWithoutReloadingItsPage() = runTest {
        var pageReads = 0
        var continuationReads = 0
        var lastTitle = "Two"
        val repository = object : MusicRepository by Pages() {
            override suspend fun page(request: MusicRequest): MusicPage { pageReads++; return reusePage("One", "a") }
            override suspend fun next(cursor: String): MusicPage { continuationReads++; return reusePage(lastTitle) }
        }
        val model = MusicViewModel(repository, SavedStateHandle(), initialRequest = MusicRequest("VLsaved"))
        advanceUntilIdle()
        model.playAll({}, { throw it }); advanceUntilIdle()
        lastTitle = "Changed"
        model.invalidateLibrary(); advanceUntilIdle()
        assertEquals(1, pageReads)
        var played = emptyList<MusicEntry>()
        model.playAll({ played = it }, { throw it }); advanceUntilIdle()
        assertEquals(2, continuationReads)
        assertEquals(listOf("One", "Changed"), played.map { it.title })
    }

    private fun reusePage(title: String, next: String? = null) = MusicPage(
        title = "Collection", next = next, primaryShelfIndex = 0,
        sections = listOf(MusicSection("Songs", listOf(MusicEntry(MusicKind.SONG, title,
            videoId = if (title == "Two") "ZYXWVUTSRQP" else "abcdefghijk",
            entryId = title)))),
    )

    private fun actionPage(title: String, next: String? = null) = MusicPage(
        title = "Collection", next = next, primaryShelfIndex = 0,
        sections = listOf(MusicSection("Songs", listOf(MusicEntry(MusicKind.SONG, title,
            videoId = if (title == "Two") "ZYXWVUTSRQP" else "abcdefghijk")))),
    )

    private class Pages : MusicRepository {
        override suspend fun page(request: MusicRequest) = MusicPage(title = request.browseId,
            sections = listOf(MusicSection("first", listOf(MusicEntry(MusicKind.SONG, "one")), next = "next"), MusicSection("second", emptyList())))
        override suspend fun next(cursor: String) = MusicPage(sections = listOf(MusicSection("", listOf(MusicEntry(MusicKind.SONG, "two")))))
        override suspend fun filter(key: String) = error("unused")
        override suspend fun search(query: String, kind: MusicKind?) = error("unused")
        override suspend fun suggestions(query: String) = emptyList<String>()
        override suspend fun track(videoId: String, playlistId: String?) = error("unused")
        override suspend fun radio(videoId: String) = error("unused")
        override suspend fun nextQueue(cursor: String) = error("unused")
        override suspend fun lyrics(track: String) = error("unused")
        override suspend fun related(track: String) = error("unused")
        override suspend fun perform(key: String) = Unit
    }
}
