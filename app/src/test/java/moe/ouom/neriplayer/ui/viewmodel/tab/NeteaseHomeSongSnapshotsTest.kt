package moe.ouom.neriplayer.ui.viewmodel.tab

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.*
import org.junit.Test

class NeteaseHomeSongSnapshotsTest {
    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "Album", 1L, 1L, null)

    @Test fun `reopening after a minute reloads recommendations instead of keeping stale songs all day`() = runTest {
        var now = 0L
        var count = 0
        val store = NeteaseHomeSongSnapshotStore { now }
        suspend fun load() = listOf(song((++count).toLong()))
        store.getOrLoad("A", NeteaseHomeSongSource.DAILY_RECOMMEND, load = ::load)
        now = 59_999L
        assertEquals(1L, store.getOrLoad("A", NeteaseHomeSongSource.DAILY_RECOMMEND, load = ::load).single().id)
        now = 60_000L
        assertEquals(2L, store.getOrLoad("A", NeteaseHomeSongSource.DAILY_RECOMMEND, load = ::load).single().id)
        assertEquals(2, count)
    }

    @Test fun `opening FM list reuses server batch without consuming more recommendations`() = runTest {
        val store = NeteaseHomeSongSnapshotStore()
        var requests = 0
        suspend fun load() = listOf(song((++requests).toLong()))
        val home = store.getOrLoad("A", NeteaseHomeSongSource.PRIVATE_FM, load = ::load)
        val full = store.getOrLoad("A", NeteaseHomeSongSource.PRIVATE_FM, load = ::load)
        assertEquals(home, full)
        assertEquals(1, requests)
        val refreshed = store.getOrLoad("A", NeteaseHomeSongSource.PRIVATE_FM, true, ::load)
        assertEquals(2, requests)
        assertNotEquals(home, refreshed)
    }

    @Test fun `account switch and source change never reuse another recommendation list`() = runTest {
        val store = NeteaseHomeSongSnapshotStore()
        store.getOrLoad("A", NeteaseHomeSongSource.DAILY_RECOMMEND) { listOf(song(1)) }
        val accountB = store.getOrLoad("B", NeteaseHomeSongSource.DAILY_RECOMMEND) { listOf(song(2)) }
        val radar = store.getOrLoad("B", NeteaseHomeSongSource.PERSONAL_RADAR) { listOf(song(3)) }
        assertEquals(listOf(2L), accountB.map { it.id })
        assertEquals(listOf(3L), radar.map { it.id })
    }

    @Test fun `cancelled loads cannot overwrite the last complete batch`() = runTest {
        val store = NeteaseHomeSongSnapshotStore()
        val original = store.getOrLoad("A", NeteaseHomeSongSource.PRIVATE_FM) { listOf(song(1)) }
        val entered = CompletableDeferred<Unit>()
        val refresh = async {
            store.getOrLoad("A", NeteaseHomeSongSource.PRIVATE_FM, true) {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        refresh.cancelAndJoin()
        assertEquals(original, store.getOrLoad("A", NeteaseHomeSongSource.PRIVATE_FM) { error("unexpected request") })
    }
}
