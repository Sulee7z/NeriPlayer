package moe.ouom.neriplayer.ui.viewmodel.tab

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.data.model.SongItem
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

private const val PERSONAL_SONG_SNAPSHOT_TTL_MS = 60_000L

/** Keep the server's ordered batch when opening a second ViewModel for the list page. */
internal class NeteaseHomeSongSnapshotStore(
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private data class Snapshot(val account: String, val day: LocalDate, val loadedAtMs: Long, val songs: List<SongItem>)
    private val locks = NeteaseHomeSongSource.entries.associateWith { Mutex() }
    private val snapshots = ConcurrentHashMap<NeteaseHomeSongSource, Snapshot>()

    suspend fun getOrLoad(
        account: String,
        source: NeteaseHomeSongSource,
        forceRefresh: Boolean = false,
        load: suspend () -> List<SongItem>
    ): List<SongItem> = locks.getValue(source).withLock {
        val day = LocalDate.now(ZoneId.of("Asia/Shanghai"))
        val cached = snapshots[source]
        val age = cached?.let { elapsedMs() - it.loadedAtMs }
        if (!forceRefresh && cached?.account == account && cached.day == day &&
            age != null && age >= 0L && age < PERSONAL_SONG_SNAPSHOT_TTL_MS
        ) return@withLock cached.songs
        load().also {
            currentCoroutineContext().ensureActive()
            snapshots[source] = Snapshot(account, day, elapsedMs(), it)
        }
    }
}

internal val neteaseHomeSongSnapshots = NeteaseHomeSongSnapshotStore()
