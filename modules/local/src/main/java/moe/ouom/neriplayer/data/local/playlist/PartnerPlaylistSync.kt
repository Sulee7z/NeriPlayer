package moe.ouom.neriplayer.data.local.playlist

import android.content.Context
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.data.model.music.partnerAudioId
import moe.ouom.neriplayer.data.model.music.partnerPlatform
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.platform.playlist.PartnerCatalog
import moe.ouom.neriplayer.platform.playlist.PartnerList
import moe.ouom.neriplayer.platform.playlist.PartnerSnapshot
import moe.ouom.neriplayer.platform.playlist.PartnerTrack
import moe.ouom.neriplayer.platform.playlist.PlaylistIssue
import moe.ouom.neriplayer.platform.playlist.PlaylistSyncException
import moe.ouom.neriplayer.platform.playlist.matchPartnerTrack
import org.json.JSONObject

/** Only previously paired tracks can be interpreted as deletions. The first sync is a union. */
data class PartnerSyncBaseline(val localId: Long, val pairs: Map<String, String>)

interface PartnerSyncStore {
    fun read(key: String): PartnerSyncBaseline?
    fun write(key: String, baseline: PartnerSyncBaseline)
    fun remove(key: String)
}

/** Device-only metadata: no account cookies, stream addresses, paths, or platform write permissions. */
class PartnerSyncPreferences(context: Context) : PartnerSyncStore {
    private val prefs = context.getSharedPreferences("partner_playlist_links", Context.MODE_PRIVATE)
    override fun read(key: String): PartnerSyncBaseline? {
        val raw = prefs.getString(key, null) ?: return null
        val json = JSONObject(raw)
        val pairs = json.getJSONObject("pairs")
        return PartnerSyncBaseline(json.getLong("id"), pairs.keys().asSequence().associateWith(pairs::getString))
    }
    override fun write(key: String, baseline: PartnerSyncBaseline) {
        val json = JSONObject().put("id", baseline.localId).put("pairs", JSONObject(baseline.pairs))
        check(prefs.edit().putString(key, json.toString()).commit())
    }
    override fun remove(key: String) { check(prefs.edit().remove(key).commit()) }
}

class PartnerSyncPreview internal constructor(
    val remote: PartnerSnapshot,
    val local: LocalPlaylist?,
    val upload: List<PartnerTrack>,
    val download: List<PartnerTrack>,
    val removeRemote: List<PartnerTrack>,
    val removeLocal: List<SongItem>,
    val skipped: List<SongItem>,
    val conflicts: List<SongItem>,
    internal val previous: PartnerSyncBaseline?,
    internal val account: String,
    internal val mapping: Map<String, String>
)

private fun SongItem.linkKey() = MessageDigest.getInstance("SHA-256").digest(stableKey().toByteArray()).toHexString()

private data class LocalMatch(val song: SongItem, val identity: String, val native: Boolean, val track: PartnerTrack?)

class PartnerPlaylistSync(
    private val local: LocalPlaylistRepository,
    private val store: PartnerSyncStore,
    private val catalog: PartnerCatalog,
    private val match: suspend (SongItem, PartnerMusicPlatform) -> PartnerTrack? = ::matchPartnerTrack
) {
    private fun key(target: PartnerList) = "${catalog.account}:${target.key}"

    suspend fun linkedId(target: PartnerList): Long? = linkedIds(listOf(target))[target.key]

    suspend fun linkedIds(targets: List<PartnerList>): Map<String, Long> = withContext(Dispatchers.IO) {
        local.requireInitialized()
        catalog.checkSession()
        val localIds = local.playlists.value.filter(local::canLinkPartnerPlaylist).mapTo(hashSetOf()) { it.id }
        buildMap {
            for (target in targets) {
                val id = store.read(key(target))?.localId ?: continue
                if (id in localIds) put(target.key, id)
            }
        }
    }

    suspend fun unlink(target: PartnerList, expectedId: Long) = withContext(Dispatchers.IO) {
        if (!commitLock.tryLock()) throw PlaylistSyncException(PlaylistIssue.BUSY)
        try {
            catalog.checkSession()
            val binding = key(target)
            if (target.platform != catalog.platform || store.read(binding)?.localId != expectedId) {
                throw PlaylistSyncException(PlaylistIssue.CHANGED)
            }
            store.remove(binding)
        } finally { commitLock.unlock() }
    }

    private suspend fun matchLocal(
        song: SongItem, base: Map<String, String>, remote: Map<String, PartnerTrack>, bidirectional: Boolean
    ): LocalMatch {
        val identity = song.linkKey()
        val oldId = base[identity]
        val native = song.partnerPlatform() == catalog.platform && song.partnerAudioId() != null
        val track = when {
            native -> PartnerTrack(song.copy(channelId = catalog.platform.channel))
            oldId != null -> remote[oldId]
            bidirectional -> {
                catalog.checkSession()
                match(song, catalog.platform)
            }
            else -> null
        }
        return LocalMatch(song, identity, native, track)
    }

    suspend fun preview(target: PartnerList, localId: Long?, bidirectional: Boolean): PartnerSyncPreview = withContext(Dispatchers.IO) {
        local.requireInitialized()
        catalog.checkSession()
        val account = catalog.account
        if (target.platform != catalog.platform) throw PlaylistSyncException(PlaylistIssue.CHANGED)
        val previous = store.read(key(target))
        val linked = previous?.let { baseline -> local.playlists.value.singleOrNull { it.id == baseline.localId } }
        val selected = if (localId == null) linked else {
            local.playlists.value.singleOrNull { it.id == localId } ?: throw PlaylistSyncException(PlaylistIssue.CHANGED)
        }
        if (selected != null && (!local.canLinkPartnerPlaylist(selected) || (linked != null && linked.id != selected.id))) {
            throw PlaylistSyncException(PlaylistIssue.CHANGED)
        }
        val snapshot = selected?.copy(songs = selected.songs.toMutableList())
        val owned = if (bidirectional) {
            catalog.lists().singleOrNull { it.key == target.key && it.writable }
                ?: throw PlaylistSyncException(PlaylistIssue.READ_ONLY)
        } else target.copy(writable = false)
        val remote = catalog.read(owned)
        if (!remote.complete || remote.target.key != target.key || remote.keys.distinct().size != remote.tracks.size) {
            throw PlaylistSyncException(PlaylistIssue.INCOMPLETE)
        }
        val base = previous?.takeIf { it.localId == selected?.id }?.pairs.orEmpty()
        val byId = remote.tracks.associateBy { it.key }
        val mapping = linkedMapOf<String, String>()
        val upload = mutableListOf<PartnerTrack>()
        val removeLocal = mutableListOf<SongItem>()
        val skipped = mutableListOf<SongItem>()
        val conflicts = mutableListOf<SongItem>()
        val matches = linkedMapOf<String, MutableList<LocalMatch>>()
        // Limit simultaneous catalog searches and keep the preview in local playlist order.
        for (batch in snapshot?.songs.orEmpty().chunked(3)) {
            currentCoroutineContext().ensureActive()
            val rows = coroutineScope {
                batch.map { song -> async { matchLocal(song, base, byId, bidirectional) } }.awaitAll()
            }
            for (row in rows) {
                val id = base[row.identity] ?: row.track?.key
                if (id == null) {
                    if (bidirectional) skipped += row.song
                } else {
                    matches.getOrPut(id) { mutableListOf() } += row
                }
            }
        }
        val prior = base.values.toSet()
        for ((id, candidates) in matches) {
            // An ambiguous match cannot authorize an upload or a removal, regardless of local order.
            if (candidates.size != 1) {
                conflicts += candidates.map { it.song }
                continue
            }
            val (song, identity, native, track) = candidates.single()
            when {
                track != null && track.key != id -> conflicts += song
                id in byId -> mapping[identity] = id
                !bidirectional -> continue
                id in prior -> {
                    if (native && base[identity] == id && song.localFilePath.isNullOrBlank() &&
                        song.localFileName.isNullOrBlank() && song.explicitLocalSourceReference.isNullOrBlank() &&
                        song.mediaUri.isNullOrBlank()) removeLocal += song
                    else conflicts += song
                }
                track != null -> {
                    upload += track
                    mapping[identity] = id
                }
            }
        }
        val download = remote.tracks.filter { it.key !in matches && (!bidirectional || it.key !in prior) }
        val removeRemote = remote.tracks.filter { it.key !in matches && it.key in prior && bidirectional }
        if (removeRemote.isNotEmpty() && (skipped.isNotEmpty() || conflicts.isNotEmpty())) {
            conflicts += removeRemote.map { it.song }
        }
        catalog.checkSession()
        if (catalog.account != account) throw PlaylistSyncException(PlaylistIssue.CHANGED)
        PartnerSyncPreview(remote, snapshot, upload, download,
            if (skipped.isEmpty() && conflicts.isEmpty()) removeRemote else emptyList(), removeLocal, skipped, conflicts,
            previous, account, mapping)
    }

    /** No implicit retries of cloud writes. The common baseline advances only after a verified commit. */
    suspend fun apply(plan: PartnerSyncPreview, syncRemovals: Boolean): LocalPlaylist = withContext(Dispatchers.IO) {
        if (!commitLock.tryLock()) throw PlaylistSyncException(PlaylistIssue.BUSY)
        try {
            val target = plan.remote.target
            val binding = key(target)
            fun unchanged() {
                catalog.checkSession()
                if (plan.account != catalog.account || target.platform != catalog.platform || store.read(binding) != plan.previous ||
                    (plan.local != null && local.playlists.value.singleOrNull { it.id == plan.local.id } != plan.local)) {
                    throw PlaylistSyncException(PlaylistIssue.CHANGED)
                }
            }
            unchanged()
            if (target.writable && catalog.lists().none { it.key == target.key && it.writable && it.directory == target.directory }) {
                throw PlaylistSyncException(PlaylistIssue.READ_ONLY)
            }
            val fresh = catalog.read(target)
            if (!fresh.complete || fresh.target.key != target.key || fresh.keys != plan.remote.keys ||
                fresh.tracks.map { it.fileId } != plan.remote.tracks.map { it.fileId }) {
                throw PlaylistSyncException(PlaylistIssue.CHANGED)
            }
            val remove = if (syncRemovals) plan.removeRemote.map { it.key }.toSet() else emptySet()
            val removeLocal = if (syncRemovals) plan.removeLocal else emptyList()
            if (plan.upload.isNotEmpty() || remove.isNotEmpty()) {
                if (!target.writable) throw PlaylistSyncException(PlaylistIssue.READ_ONLY)
                unchanged()
                if (plan.upload.isNotEmpty()) catalog.change(target, plan.upload, true)
                unchanged()
                if (remove.isNotEmpty()) {
                    val beforeRemove = if (plan.upload.isEmpty()) fresh else catalog.read(target)
                    val expected = fresh.keys.toSet() + plan.upload.map { it.key }
                    if (!beforeRemove.verifies(target, expected) ||
                        beforeRemove.tracks.filter { it.key in remove }.associate { it.key to it.fileId } !=
                        plan.removeRemote.associate { it.key to it.fileId }) {
                        throw PlaylistSyncException(PlaylistIssue.UNVERIFIED)
                    }
                    unchanged()
                    catalog.change(target, beforeRemove.tracks.filter { it.key in remove }, false)
                }
                val expected = fresh.keys.toSet() + plan.upload.map { it.key } - remove
                var after = catalog.read(target)
                if (!after.verifies(target, expected)) {
                    delay(500)
                    after = catalog.read(target)
                }
                if (!after.verifies(target, expected)) {
                    throw PlaylistSyncException(PlaylistIssue.UNVERIFIED)
                }
            }
            unchanged()
            val additions = plan.download.map { it.song.copy(streamUrl = null) }
            val result = if (plan.local == null) local.createPlaylistWithPreparedSongs(target.title, additions)
                else local.applyPartnerChanges(plan.local, additions, removeLocal)
            val pairs = plan.previous?.takeIf { it.localId == result.id }?.pairs.orEmpty().toMutableMap()
            val localKeys = result.songs.mapTo(hashSetOf()) { it.linkKey() }
            if (additions.any { it.linkKey() !in localKeys } || removeLocal.any { it.linkKey() in localKeys }) {
                throw PlaylistSyncException(PlaylistIssue.UNVERIFIED)
            }
            val remoteKeys = fresh.keys.toSet() + plan.upload.map { it.key } - remove
            val newlyLinked = plan.mapping.values.toSet() + plan.download.map { it.key }
            pairs.entries.removeAll { it.key !in localKeys && (it.value !in remoteKeys || it.value in newlyLinked) }
            plan.mapping.filterValues { it in remoteKeys }.forEach { (id, value) -> pairs[id] = value }
            plan.download.forEach { pairs[it.song.linkKey()] = it.key }
            store.write(binding, PartnerSyncBaseline(result.id, pairs))
            result
        } finally { commitLock.unlock() }
    }

    private fun PartnerSnapshot.verifies(expectedList: PartnerList, expectedKeys: Set<String>) =
        complete && target.key == expectedList.key && keys.size == expectedKeys.size && keys.toSet() == expectedKeys

    private companion object { val commitLock = Mutex() }
}
