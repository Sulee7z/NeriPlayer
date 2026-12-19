package moe.ouom.neriplayer.platform.playlist

import java.security.MessageDigest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

// H5 cloud playlist requests, as used by LxMine's desktop Kugou client.
private fun md5(value: String) = MessageDigest.getInstance("MD5").digest(value.toByteArray()).toHexString()

private suspend fun PartnerPlaylists.kgCall(path: String, body: JSONObject): JSONObject {
    val token = sequenceOf("token", "t", "t1").mapNotNull(cookies::get).firstOrNull(String::isNotBlank)
        ?: throw PlaylistSyncException(PlaylistIssue.LOGIN)
    val mid = sequenceOf("kg_mid", "KG_MID", "KUGOU_API_MID", "mid").mapNotNull(cookies::get).firstOrNull()
        ?: md5("neriplayer-kugou:$user")
    val time = System.currentTimeMillis()
    val fields = sortedMapOf("srcappid" to "2919", "clientver" to "20000", "clienttime" to "$time",
        "mid" to mid, "uuid" to "$time", "dfid" to (cookies["kg_dfid"] ?: cookies["dfid"] ?: "-"),
        "appid" to "1014", "token" to token, "userid" to "$user")
    if (path == "v6/add_song") {
        fields["last_time"] = (time / 1000).toString()
        fields["last_area"] = "gztx"
    } else if (path != "v4/delete_songs") fields["plat"] = "1"
    val payload = body.put("userid", user).put("token", token).toString()
    val salt = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
    val signature = md5(salt + fields.entries.joinToString("") { "${it.key}=${it.value}" } + payload + salt)
    val url = "https://gateway.kugou.com/$path".toHttpUrl().newBuilder()
    fields.forEach { (key, value) -> url.addQueryParameter(key, value) }
    val request = Request.Builder().url(url.addQueryParameter("signature", signature).build())
        .header("x-router", "cloudlist.service.kugou.com")
    val response = send(request, "https://www.kugou.com/", payload)
    requireSync(response.optInt("status", -1) == 1 && response.optInt("error_code", 0) == 0)
    return response.optJSONObject("data") ?: JSONObject()
}

internal suspend fun PartnerPlaylists.kugouLists(): List<PartnerList> {
    val lists = linkedMapOf<Long, PartnerList>()
    for (page in 1..100) {
        val data = kgCall("v7/get_all_list", JSONObject().put("total_ver", 979).put("type", 2)
            .put("page", page).put("pagesize", 50))
        val info = data.optJSONObject("info") ?: data
        val arrays = listOfNotNull(data.optJSONArray("info")?.let { "info" to it }) +
            listOf("self", "love", "collect", "list").mapNotNull { name -> info.optJSONArray(name)?.let { name to it } }
        requireSync(arrays.isNotEmpty(), PlaylistIssue.INCOMPLETE)
        val before = lists.size
        for ((kind, array) in arrays) for (row in array.objects()) {
            val listId = row.positive("listid", "list_id", "list_create_listid") ?: continue
            val title = row.text("name", "listname", "specialname", "title").ifBlank { continue }
            val owner = row.positive("list_create_userid", "owner_id", "userid", "user_id")
            val owned = kind !in setOf("love", "collect") && (owner == user || (owner == null && kind == "self")) &&
                row.optInt("type", 0) == 0 && title !in setOf("我喜欢", "我喜欢的音乐", "我的收藏", "默认收藏")
            lists.putIfAbsent(listId, PartnerList(platform, listId, title,
                row.text("pic", "imgurl", "cover", "img", "sizable_cover").replace("{size}", "400"),
                row.optInt("count", row.optInt("songcount", row.optInt("m_count", row.optInt("song_count")))),
                writable = owned, cloud = true))
        }
        if (lists.size == before || arrays.sumOf { it.second.length() } < 50) break
    }
    return lists.values.toList()
}

internal suspend fun PartnerPlaylists.readKugouCloud(target: PartnerList): PartnerSnapshot {
    requireSync(signedIn, PlaylistIssue.LOGIN)
    val tracks = mutableListOf<PartnerTrack>()
    val seen = hashSetOf<List<String>>()
    var total = -1
    var received = 0
    for (page in 1..200) {
        val data = kgCall("v4/get_list_all_file", JSONObject().put("listid", target.id).put("type", 0)
            .put("area_code", 1).put("show_relate_goods", 0).put("allplatform", 1).put("show_cover", 1)
            .put("page", page).put("pagesize", 50))
        val count = data.optInt("count", data.optInt("total", -1))
        if (page == 1) total = count else requireSync(total == count, PlaylistIssue.CHANGED)
        val items = data.optJSONArray("info") ?: data.optJSONArray("songs") ?: data.optJSONArray("file")
            ?: data.optJSONObject("info")?.optJSONArray("file") ?: data.optJSONArray("lists")
            ?: throw PlaylistSyncException(PlaylistIssue.INCOMPLETE)
        val chunk = items.objects().mapNotNull { row ->
            val hash = row.text("hash", "FileHash").takeIf { it.matches(KUGOU_HASH) } ?: return@mapNotNull null
            val file = row.text("name", "filename", "SongName").ifBlank { return@mapNotNull null }
            val singers = row.optJSONArray("singerinfo") ?: row.optJSONArray("Singers")
            val artist = singers?.objects()?.joinToString("/") { it.text("name", "SingerName") }
                .orEmpty().ifBlank { row.text("SingerName").ifBlank { file.substringBefore(" - ", "") } }
            val album = row.optJSONObject("albuminfo")
            val song = partnerSong(platform, hash, file.substringAfter(" - ", file), artist,
                album?.text("name") ?: row.text("album_name", "AlbumName"),
                album?.positive("id") ?: row.positive("album_id", "AlbumID") ?: 0L,
                row.positive("timelen") ?: (row.optLong("duration", row.optLong("Duration")) * 1000L),
                row.text("cover", "img", "Image").replace("{size}", "400").ifBlank { target.cover },
                row.positive("audio_id", "Audioid")?.toString())
            PartnerTrack(song, row.positive("fileid", "file_id"), row.positive("mixsongid", "MixSongID", "album_audio_id"))
        }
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
