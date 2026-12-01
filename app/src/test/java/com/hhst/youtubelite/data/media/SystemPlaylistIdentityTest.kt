package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.library.domain.HistoryEntry
import com.hhst.youtubelite.playlist.domain.SystemPlaylistKind
import org.junit.Assert.*
import org.junit.Test

class SystemPlaylistIdentityTest {
    @Test fun systemLabelsUseTheStoredIdentityAndNeverTheUsersTitle() {
        val storage = MemoryAuthStore()
        val local = LocalLibraryStore(storage)
        val video = HistoryEntry("video", "video", "Video", "Author", "channel", "cover", "1:00", section = "")
        val user = local.create("Watch later", "On this device", video)
        local.setContaining(LocalLibraryStore.WATCH_LATER, video, true)
        val before = storage.values.toMap()
        val reloaded = LocalLibraryStore(storage)
        val system = requireNotNull(reloaded.playlist(LocalLibraryStore.WATCH_LATER)).summary
        val custom = requireNotNull(reloaded.playlist(user.id)).summary
        assertEquals(SystemPlaylistKind.WatchLater, system.systemKind)
        assertNull(custom.systemKind)
        assertEquals("Watch later", system.title)
        assertEquals("Watch later", custom.title)
        assertEquals("On this device", reloaded.playlist(user.id)?.description)
        assertTrue(system.local)
        assertTrue(custom.local)
        assertEquals(SystemPlaylistKind.WatchLater, reloaded.choices("video").first { it.id == system.id }.systemKind)
        assertNull(reloaded.choices("video").first { it.id == custom.id }.systemKind)
        assertEquals(before, storage.values)
    }
}
