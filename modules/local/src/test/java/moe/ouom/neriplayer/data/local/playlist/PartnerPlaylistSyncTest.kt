package moe.ouom.neriplayer.data.local.playlist

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.platform.playlist.*
import org.junit.Assert.*
import org.junit.Test

class PartnerPlaylistSyncTest : LocalPlaylistRepositoryTestSupport() {
    private val store = object : PartnerSyncStore {
        val entries = mutableMapOf<String, PartnerSyncBaseline>()
        override fun read(key: String) = entries[key]
        override fun write(key: String, baseline: PartnerSyncBaseline) { entries[key] = baseline }
        override fun remove(key: String) { entries.remove(key) }
    }
    private fun song(id: Long) = SongItem(id, "Song $id", "Singer", "KuwoAlbum", 0L, 120000L, null,
        channelId = "kuwo", audioId = "$id")
    private val target = PartnerList(PartnerMusicPlatform.KUWO, 100L, "Remote", writable = true)
    private val cloud = object : PartnerCatalog {
        override val platform = target.platform
        override var account = "A"
        var complete = true
        var writable = true
        var accept = true
        var afterWrite: () -> Unit = {}
        var session = true
        val writes = mutableListOf<String>()
        val tracks = mutableListOf(PartnerTrack(song(2)), PartnerTrack(song(3)))
        override fun checkSession() { if (!session) throw PlaylistSyncException(PlaylistIssue.CHANGED) }
        override suspend fun lists() = listOf(target.copy(writable = writable))
        override suspend fun read(target: PartnerList) = PartnerSnapshot(target, tracks.toList(), complete)
        override suspend fun change(target: PartnerList, tracks: List<PartnerTrack>, add: Boolean) {
            checkSession()
            for (t in tracks) {
                writes += (if (add) "+" else "-") + t.id
                if (accept) {
                    if (add) this.tracks.add(t) else this.tracks.removeAll { it.key == t.key }
                }
                afterWrite()
            }
        }
    }
    private val repo by lazy { LocalPlaylistRepository.createForTest(mockContext(), tempFolder.root.resolve("lists.json")) }
    private fun service() = PartnerPlaylistSync(repo, store, cloud) { _, _ -> null }

    @Test fun `first sync merges both lists then repeated preview has no changes`() = runBlocking<Unit> {
        val local = repo.createPlaylistWithPreparedSongs("Local", listOf(song(1), song(2)))
        val sync = service()
        val plan = sync.preview(target, local.id, true)
        assertEquals(listOf("1"), plan.upload.map { it.id })
        assertEquals(listOf("3"), plan.download.map { it.id })
        assertTrue(cloud.writes.isEmpty())
        assertTrue(plan.removeRemote.isEmpty() && plan.removeLocal.isEmpty())
        val result = sync.apply(plan, false)
        assertEquals(setOf("1", "2", "3"), result.songs.map { it.audioId }.toSet())
        assertEquals(listOf("+1"), cloud.writes)
        val repeat = service().preview(target, null, true)
        assertEquals(local.id, repeat.local?.id)
        assertTrue(repeat.upload.isEmpty() && repeat.download.isEmpty())
        assertEquals(1, repo.playlists.value.size)
    }

    @Test fun `deletion needs shared baseline and separate opt in on both sides`() = runBlocking<Unit> {
        val sync = service()
        val local = sync.apply(sync.preview(target, null, true), false)
        repo.removeSongFromPlaylist(local.id, song(2))
        cloud.tracks.removeAll { it.id == "3" }
        val plan = service().preview(target, local.id, true)
        assertEquals(listOf("2"), plan.removeRemote.map { it.id })
        assertEquals(listOf("3"), plan.removeLocal.map { it.audioId })
        assertEquals(1, sync.apply(plan, false).songs.size)
        assertTrue(cloud.writes.isEmpty())
        val after = sync.apply(sync.preview(target, local.id, true), true)
        assertTrue(after.songs.isEmpty())
        assertEquals(listOf("-2"), cloud.writes)
        assertTrue(cloud.tracks.isEmpty())
    }

    @Test fun `readonly import never writes or duplicates on repeated sync and account switch isolates links`() = runBlocking<Unit> {
        cloud.writable = false
        val first = service().apply(service().preview(target, null, false), false)
        assertEquals(first.id, service().linkedId(target))
        val second = service().apply(service().preview(target, null, false), false)
        assertEquals(first.id, second.id)
        val blocked = runCatching { service().preview(target, first.id, true) }
        assertEquals(PlaylistIssue.READ_ONLY, (blocked.exceptionOrNull() as PlaylistSyncException).issue)
        cloud.account = "B"
        assertNull(service().linkedId(target))
        assertTrue(cloud.writes.isEmpty())
    }

    @Test fun `incomplete pages duplicate rows and stale previews do not write`() = runBlocking<Unit> {
        val local = repo.createPlaylistWithPreparedSongs("Local", listOf(song(1)))
        val sync = service()
        cloud.complete = false
        assertTrue(runCatching { sync.preview(target, local.id, true) }.isFailure)
        cloud.complete = true
        val plan = sync.preview(target, local.id, true)
        cloud.tracks += PartnerTrack(song(2))
        assertTrue(runCatching { sync.preview(target, local.id, true) }.isFailure)
        assertTrue(runCatching { sync.apply(plan, false) }.isFailure)
        cloud.tracks.removeAt(2)
        repo.addSongToPlaylist(local.id, song(9))
        assertTrue(runCatching { sync.apply(plan, false) }.isFailure)
        val next = sync.preview(target, local.id, true)
        cloud.session = false
        assertTrue(runCatching { sync.apply(next, false) }.isFailure)
        assertTrue(store.entries.isEmpty() && cloud.writes.isEmpty())
    }

    @Test fun `a cloud no-op is never reported as a successful upload`() = runBlocking<Unit> {
        val local = repo.createPlaylistWithPreparedSongs("Local", listOf(song(1)))
        cloud.accept = false
        val sync = service()
        val error = runCatching { sync.apply(sync.preview(target, local.id, true), false) }.exceptionOrNull()
        assertEquals(PlaylistIssue.UNVERIFIED, (error as PlaylistSyncException).issue)
        assertEquals(listOf("+1"), cloud.writes)
        assertTrue(store.entries.isEmpty())
        assertEquals(listOf("1"), repo.playlists.value.single().songs.map { it.audioId })
    }

    @Test fun `cross platform matches are paired by identity without replacing original local songs`() = runBlocking<Unit> {
        val foreign = song(9).copy(channelId = "qq", audioId = "qq-mid", album = "QQMusic")
        val local = repo.createPlaylistWithPreparedSongs("Local", listOf(foreign, song(10).copy(channelId = "netease")))
        val sync = PartnerPlaylistSync(repo, store, cloud) { song, _ -> if (song.id == 9L) PartnerTrack(song(2)) else null }
        val preview = sync.preview(target, local.id, true)
        assertEquals(1, preview.skipped.size)
        assertEquals(listOf("3"), preview.download.map { it.id })
        val saved = sync.apply(preview, false)
        assertTrue(saved.songs.any { it.audioId == "qq-mid" })
        assertTrue(service().preview(target, local.id, true).download.isEmpty())
        assertTrue(cloud.writes.isEmpty())
    }

    @Test fun `read only import can restore missing local rows but never propagates removals`() = runBlocking<Unit> {
        val sync = service()
        val first = sync.apply(sync.preview(target, null, false), false)
        repo.removeSongFromPlaylist(first.id, song(2))
        cloud.tracks.removeAll { it.id == "3" }
        val plan = sync.preview(target, null, false)
        assertTrue(plan.removeLocal.isEmpty() && plan.removeRemote.isEmpty())
        assertEquals(listOf("2"), plan.download.map { it.id })
        assertEquals(setOf("2", "3"), sync.apply(plan, true).songs.map { it.audioId }.toSet())
        assertTrue(cloud.writes.isEmpty())
    }

    @Test fun `two local tracks matching one cloud id are both conflicts even if native comes first`() = runBlocking<Unit> {
        val foreign = song(9).copy(channelId = "qq", audioId = "otherMID")
        val local = repo.createPlaylistWithPreparedSongs("Local", listOf(song(1), foreign))
        val sync = PartnerPlaylistSync(repo, store, cloud) { _, _ -> PartnerTrack(song(1)) }
        val plan = sync.preview(target, local.id, true)
        assertEquals(2, plan.conflicts.size)
        assertTrue(plan.upload.isEmpty())
        assertEquals(4, sync.apply(plan, true).songs.size)
        assertTrue(cloud.writes.isEmpty())
    }

    @Test fun `changed permissions or replaced cloud membership invalidate an existing review`() = runBlocking<Unit> {
        val sync = service()
        val first = sync.apply(sync.preview(target, null, true), false)
        repo.removeSongFromPlaylist(first.id, song(2))
        val plan = sync.preview(target, first.id, true)
        cloud.writable = false
        assertEquals(PlaylistIssue.READ_ONLY, (runCatching { sync.apply(plan, true) }.exceptionOrNull() as PlaylistSyncException).issue)
        cloud.writable = true
        cloud.tracks[0] = cloud.tracks[0].copy(fileId = 999L)
        assertEquals(PlaylistIssue.CHANGED, (runCatching { sync.apply(plan, true) }.exceptionOrNull() as PlaylistSyncException).issue)
        assertTrue(cloud.writes.isEmpty())
    }

    @Test fun `concurrent cloud edit after upload blocks pending deletion and baseline advance`() = runBlocking<Unit> {
        val sync = service()
        val local = sync.apply(sync.preview(target, null, true), false)
        val baseline = store.entries.toMap()
        repo.addSongToPlaylist(local.id, song(1))
        repo.removeSongFromPlaylist(local.id, song(2))
        cloud.afterWrite = { cloud.tracks += PartnerTrack(song(8)) }
        val plan = sync.preview(target, local.id, true)
        assertEquals(PlaylistIssue.UNVERIFIED, (runCatching { sync.apply(plan, true) }.exceptionOrNull() as PlaylistSyncException).issue)
        assertEquals(listOf("+1"), cloud.writes)
        assertEquals(baseline, store.entries)
        assertTrue(cloud.tracks.any { it.id == "2" })
    }

    @Test fun `unlink invalidates an old review without changing songs and permits a new pairing`() = runBlocking<Unit> {
        val sync = service()
        val local = sync.apply(sync.preview(target, null, true), false)
        val next = repo.createPlaylistWithPreparedSongs("Next", listOf(song(1)))
        val review = sync.preview(target, local.id, true)
        assertTrue(runCatching { sync.unlink(target, next.id) }.isFailure)
        assertEquals(local.id, sync.linkedId(target))
        sync.unlink(target, local.id)
        assertNull(sync.linkedId(target))
        assertTrue(runCatching { sync.apply(review, true) }.isFailure)
        assertEquals(2, repo.playlists.value.single { it.id == local.id }.songs.size)
        val newPlan = sync.preview(target, next.id, true)
        assertEquals(2, newPlan.download.size)
        assertTrue(newPlan.removeRemote.isEmpty() && cloud.writes.isEmpty())
    }

    @Test fun `baseline storage failure is surfaced and a new preview does not repeat the upload`() = runBlocking<Unit> {
        val broken = object : PartnerSyncStore by store {
            override fun write(key: String, baseline: PartnerSyncBaseline) { throw java.io.IOException("write failed") }
        }
        val sync = PartnerPlaylistSync(repo, broken, cloud)
        val local = repo.createPlaylistWithPreparedSongs("Local", listOf(song(1)))
        val plan = sync.preview(target, local.id, true)
        assertTrue(runCatching { sync.apply(plan, false) }.isFailure)
        assertTrue(store.entries.isEmpty())
        val retry = service().preview(target, local.id, true)
        assertTrue(retry.upload.isEmpty() && retry.download.isEmpty())
        service().apply(retry, false)
        assertEquals(listOf("+1"), cloud.writes)
    }
}
