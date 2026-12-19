package moe.ouom.neriplayer.data.local.playlist

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.store.LocalPlaylistRoomStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.platform.playlist.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PartnerPlaylistPersistenceTest : LocalPlaylistRepositoryTestSupport() {
    @Test fun reopenRoomAndLinks() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val target = PartnerList(PartnerMusicPlatform.QQ, 8L, "Test", writable = true, directory = 11)
        val song = SongItem(123, "Title", "Singer", "QQMusic", 0L, 230000L, null, audioId = "songMID",
            channelId = "qq", subAudioId = "mediaMID", streamUrl = "https://test.invalid/private-stream")
        val cloud = object : PartnerCatalog {
            override val platform = target.platform
            override val account = "account-digest"
            var rows = listOf(PartnerTrack(song))
            override fun checkSession() = Unit
            override suspend fun lists() = listOf(target)
            override suspend fun read(target: PartnerList) = PartnerSnapshot(target, rows, true)
            override suspend fun change(target: PartnerList, tracks: List<PartnerTrack>, add: Boolean) = error("unexpected write")
        }
        suspend fun <T> withDatabase(block: suspend (NeriUserDataDatabase) -> T): T {
            val db = Room.databaseBuilder(context, NeriUserDataDatabase::class.java, "partner-sync.db")
                .allowMainThreadQueries().build()
            return try { block(db) } finally { db.close() }
        }
        fun service(db: NeriUserDataDatabase): PartnerPlaylistSync {
            val repo = LocalPlaylistRepository.createForTest(context, tempFolder.root.resolve("lists.json"),
                roomStore = LocalPlaylistRoomStore(db))
            return PartnerPlaylistSync(repo, PartnerSyncPreferences(context), cloud)
        }
        val first = withDatabase { db ->
            val sync = service(db)
            sync.apply(sync.preview(target, null, true), false)
        }
        withDatabase { db ->
            val sync = service(db)
            assertEquals(first.id, sync.linkedId(target))
            val plan = sync.preview(target, null, true)
            assertTrue(plan.upload.isEmpty() && plan.download.isEmpty())
            val restored = plan.local!!.songs.single()
            assertEquals("mediaMID", restored.subAudioId)
            assertNull(restored.streamUrl)
            cloud.rows = emptyList()
            val deletion = sync.preview(target, null, true)
            assertEquals("songMID", deletion.removeLocal.single().audioId)
            sync.apply(deletion, true)
        }
        withDatabase { db -> assertTrue(service(db).preview(target, null, true).local!!.songs.isEmpty()) }
        val data = context.getSharedPreferences("partner_playlist_links", Context.MODE_PRIVATE).all.toString()
        assertFalse(data.contains("private-stream") || data.contains("Singer"))
    }
}
