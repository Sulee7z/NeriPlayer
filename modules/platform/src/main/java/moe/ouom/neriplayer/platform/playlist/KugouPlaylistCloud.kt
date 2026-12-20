package moe.ouom.neriplayer.platform.playlist

import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.platform.stream.mediaUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

// H5 cloud playlist requests, as used by LxMine's desktop Kugou client.
private fun md5(value: String) = MessageDigest.getInstance("MD5").digest(value.toByteArray()).toHexString()

private suspend fun PartnerPlaylists.kgCall(path: String, body: JSONObject?): JSONObject {
    val daily = body == null
    requireSync(platform == PartnerMusicPlatform.KUGOU)
    requireSync(signedIn || (daily && !hasSavedAccount), PlaylistIssue.LOGIN)
    val token = cookies["token"].orEmpty()
    val mid = sequenceOf("kg_mid", "KG_MID", "KUGOU_API_MID", "mid").mapNotNull(cookies::get).firstOrNull()
        ?: md5("neriplayer-kugou:$user")
    val time = System.currentTimeMillis()
    val dfid = sequenceOf("kg_dfid", "KG_DFID", "dfid", "DFID").mapNotNull(cookies::get).firstOrNull() ?: "-"
    val fields = sortedMapOf("srcappid" to "2919", "clientver" to "20000", "clienttime" to "$time",
        "mid" to mid, "uuid" to "$time", "dfid" to dfid, "appid" to "1014")
    if (signedIn) {
        fields["token"] = token
        fields["userid"] = "$user"
    }
    if (daily) {
        fields["platform"] = "android"
    } else if (path == "v6/add_song") {
        fields["last_time"] = (time / 1000).toString()
        fields["last_area"] = "gztx"
    } else if (path != "v4/delete_songs") fields["plat"] = "1"
    val payload = body?.put("userid", user)?.put("token", token)?.toString().orEmpty()
    val salt = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
    val signature = md5(salt + fields.entries.joinToString("") { "${it.key}=${it.value}" } + payload + salt)
    val url = "https://gateway.kugou.com/$path".toHttpUrl().newBuilder()
    fields.forEach { (key, value) -> url.addQueryParameter(key, value) }
    val request = Request.Builder().url(url.addQueryParameter("signature", signature).build())
        .header("x-router", if (daily) "everydayrec.service.kugou.com" else "cloudlist.service.kugou.com")
    val headers = if (signedIn) cookies + mapOf("kg_mid" to mid, "kg_dfid" to dfid) else emptyMap()
    val response = send(request, "https://www.kugou.com/", payload, headers)
    val code = response.optInt("error_code", response.optInt("err_code", response.optInt("errcode")))
    if (code == 20017 || code == 401) throw PlaylistSyncException(PlaylistIssue.LOGIN, code)
    if (code != 0 || response.optInt("status", -1) != 1) {
        throw PlaylistSyncException(PlaylistIssue.REJECTED, code.takeIf { it != 0 })
    }
    return response.optJSONObject("data") ?: response.optJSONArray("data")?.let { JSONObject().put("info", it) }
        ?: JSONObject()
}

// Standard client 20.8.2 uses v8. A fresh read has no local total_ver, so request a full list.
internal suspend fun PartnerPlaylists.kugouLists(): List<PartnerList> = readCompatible(
    preferred = { requestKugouLists("v8/get_all_list") },
    alternate = { requestKugouLists("v7/get_all_list") }
)

private suspend fun PartnerPlaylists.requestKugouLists(path: String): List<PartnerList> {
    val lists = linkedMapOf<Long, PartnerList>()
    var revision: Long? = null
    for (page in 1..100) {
        val data = kgCall(path, JSONObject().put("total_ver", 0).put("type", 2)
            .put("page", page).put("pagesize", 30))
        data.positive("userid", "user_id", "uid")?.let { requireSync(it == user, PlaylistIssue.CHANGED) }
        data.positive("total_ver", "totalVer")?.let {
            if (revision != null && revision != it) throw PlaylistSyncException(PlaylistIssue.CHANGED)
            revision = it
        }
        val arrays = listOfNotNull(data.optJSONObject("info"), data).flatMap { obj ->
            listOf("self", "love", "collect", "info", "list", "lists", "data").mapNotNull { name ->
                obj.optJSONArray(name)?.let { name to it }
            }
        }
        if (arrays.isEmpty() && page == 1) throw PlaylistSyncException(PlaylistIssue.FORMAT)
        val before = lists.size
        for ((kind, array) in arrays) for (row in array.objects()) {
            val list = row.kugouPlaylist(kind, user) ?: continue
            val existing = lists[list.id]
            lists[list.id] = if (existing == null) list else existing.copy(writable = existing.writable && list.writable)
        }
        val rows = arrays.sumOf { it.second.length() }
        val total = data.optInt("list_count", data.optInt("listCount", data.optInt("count", -1)))
        if (lists.isEmpty() && (rows > 0 || total > 0)) throw PlaylistSyncException(PlaylistIssue.FORMAT)
        if (lists.size == before || (rows < 30 && lists.size >= total)) break
    }
    return lists.values.toList()
}

private fun JSONObject.kugouPlaylist(kind: String, user: Long): PartnerList? {
    val listId = positive("listid", "list_id", "id") ?: return null
    val title = text("name", "list_name", "listname", "specialname", "title").ifBlank { return null }
    val owner = positive("list_create_userid", "create_userid", "owner_id", "userid", "user_id")
    val type = optInt("type", optInt("list_type", if (kind == "self") 0 else -1))
    val system = optInt("is_def") != 0 || optInt("is_default") != 0 || optInt("default") != 0 ||
        title in setOf("我喜欢", "我喜欢的音乐", "我的收藏", "默认收藏")
    val owned = !system && kind !in setOf("love", "collect") && type == 0 &&
        (owner == user || (owner == null && kind == "self")) && positive("listid", "list_id") != null
    return PartnerList(PartnerMusicPlatform.KUGOU, listId, title,
        kugouCover(text("pic", "imgurl", "cover", "img", "sizable_cover", "flexible_cover")),
        (positive("count", "songcount", "m_count", "song_count", "song_num", "songnum") ?: 0L).toInt(),
        writable = owned, cloud = true)
}

private fun kugouCover(raw: String): String? = mediaUrl(raw.replace("{size}", "400"))?.let {
    if (it.startsWith("http://")) "https://" + it.removePrefix("http://") else it
}

/** Daily recommendations are a changing feed, never a writable or linkable cloud list. */
suspend fun PartnerPlaylists.kugouDailySongs(): List<SongItem> = withContext(Dispatchers.IO) {
    suspend fun load(path: String): List<SongItem> {
        val data = kgCall(path, null)
        data.positive("userid", "user_id")?.let { requireSync(it == user, PlaylistIssue.CHANGED) }
        val rows = data.optJSONArray("song_list") ?: data.optJSONArray("info") ?: data.optJSONArray("songs")
            ?: throw PlaylistSyncException(PlaylistIssue.FORMAT)
        val cover = kugouCover(data.text("cover_img_url"))
        val songs = rows.objects().mapNotNull { it.kugouTrack(cover) }.distinctBy { it.key }.map { it.song }
        if (songs.isEmpty() && (rows.length() > 0 || data.optInt("song_list_size") > 0)) {
            throw PlaylistSyncException(PlaylistIssue.FORMAT)
        }
        checkSession()
        return songs
    }
    readCompatible({ load("v3/everyday_song_recommend") }, { load("everyday_song_recommend") })
}

private fun JSONObject.kugouTrack(fallback: String?): PartnerTrack? {
    val hash = sequenceOf("hash", "FileHash", "hash_128", "hash_320", "hash_flac")
        .map { text(it) }.firstOrNull { it.matches(KUGOU_HASH) } ?: return null
    val file = text("filename", "name", "FileName")
    val title = text("songname", "song_name", "SongName", "ori_audio_name", "official_songname")
        .ifBlank { file.substringAfter(" - ", file).trim() }.ifBlank { return null }
    val singers = optJSONArray("singerinfo") ?: optJSONArray("Singers")
    val artist = singers?.objects()?.map { it.text("name", "SingerName") }?.filter(String::isNotBlank)?.joinToString("/")
        .orEmpty().ifBlank { text("author_name", "SingerName", "singername").ifBlank { file.substringBefore(" - ", "") } }
    val album = optJSONObject("albuminfo")
    val song = partnerSong(PartnerMusicPlatform.KUGOU, hash, title, artist,
        album?.text("name") ?: text("album_name", "AlbumName"), album?.positive("id") ?: positive("album_id", "AlbumID") ?: 0L,
        positive("timelen") ?: ((positive("time_length", "duration", "Duration") ?: 0L) * 1000L),
        kugouCover(text("cover", "img", "Image", "sizable_cover", "imgurl")) ?: fallback,
        positive("audio_id", "Audioid", "audioid")?.toString())
    return PartnerTrack(song, positive("fileid", "file_id"), positive("mixsongid", "MixSongID", "album_audio_id"))
}

internal suspend fun PartnerPlaylists.readKugouCloud(target: PartnerList): PartnerSnapshot = readCompatible(
    preferred = { requestKugouTracks(target, "v4/get_list_all_file") },
    alternate = { requestKugouTracks(target, "v5/get_list_all_file") }
)

private suspend fun PartnerPlaylists.requestKugouTracks(target: PartnerList, path: String): PartnerSnapshot {
    requireSync(signedIn, PlaylistIssue.LOGIN)
    val tracks = mutableListOf<PartnerTrack>()
    val seen = hashSetOf<List<String>>()
    var total = -1
    var received = 0
    for (page in 1..200) {
        val data = kgCall(path, JSONObject().put("listid", target.id).put("type", 0)
            .put("area_code", 1).put("show_relate_goods", 0).put("allplatform", 1).put("show_cover", 1)
            .put("page", page).put("pagesize", 50))
        data.positive("listid", "list_id")?.let { requireSync(it == target.id, PlaylistIssue.CHANGED) }
        val count = data.optInt("count", data.optInt("total", -1))
        if (page == 1) total = count else requireSync(total == count, PlaylistIssue.CHANGED)
        val items = data.optJSONArray("info") ?: data.optJSONArray("songs") ?: data.optJSONArray("file") ?: data.optJSONArray("song_list")
            ?: data.optJSONObject("info")?.optJSONArray("file") ?: data.optJSONArray("lists")
            ?: throw PlaylistSyncException(PlaylistIssue.FORMAT)
        val chunk = items.objects().mapNotNull { it.kugouTrack(target.cover) }
        if (chunk.size != items.length()) return PartnerSnapshot(target, tracks + chunk, false)
        if (chunk.isEmpty() || !seen.add(chunk.map { it.key })) break
        tracks += chunk
        received += items.length()
        if (total < 0 || received >= total) break
    }
    val files = tracks.mapNotNull { it.fileId }
    return PartnerSnapshot(target, tracks, total == received && files.distinct().size == files.size)
}

private val KUGOU_HASH = Regex("[a-fA-F0-9]{32}")

internal suspend fun PartnerPlaylists.changeKugou(target: PartnerList, tracks: List<PartnerTrack>, add: Boolean) {
    requireSync(target.cloud && tracks.all { if (add) it.id.matches(KUGOU_HASH) else it.fileId != null })
    for (batch in tracks.chunked(50)) {
        val data = JSONArray()
        for (track in batch) {
            val song = track.song
            data.put(if (!add) JSONObject().put("fileid", requireNotNull(track.fileId)) else
                JSONObject().put("number", 1).put("name", "${song.artist} - ${song.name}").put("hash", track.key)
                    .put("size", 0).put("sort", 0).put("timelen", song.durationMs).put("bitrate", 0)
                    .put("album_id", song.albumId).put("mixsongid", track.mixId ?: 0L))
        }
        val body = JSONObject().put("listid", target.id).put("list_ver", 0).put("type", 0).put("data", data)
        if (add) body.put("slow_upload", 1).put("scene", "false;null")
        kgCall(if (add) "v6/add_song" else "v4/delete_songs", body)
    }
}
