package moe.ouom.neriplayer.platform.playlist

import moe.ouom.neriplayer.platform.qq.api.toSongItem
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

private suspend fun PartnerPlaylists.qqCall(module: String, method: String, params: JSONObject): JSONObject {
    val ticket = cookies["qm_keyst"] ?: cookies["qqmusic_key"].orEmpty()
    val comm = JSONObject().put("ct", 11).put("cv", 14090008).put("format", "json").put("tmeAppID", "qqmusic")
        .put("qq", user.toString()).put("authst", ticket).put("tmeLoginType", cookies["loginType"]?.toIntOrNull()
            ?: if (ticket.startsWith("W_X")) 1 else 2)
    if (method == "CgiGetDiss") comm.put("ct", 19).put("cv", 0)
    val call = JSONObject().put("module", module).put("method", method).put("param", params)
    val body = JSONObject().put("comm", comm).put("req_0", call)
    val response = send(Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg"), "https://y.qq.com/", body.toString())
    val result = response.optJSONObject("req_0")
    requireSync(response.optInt("code", -1) == 0 && result?.optInt("code", -1) == 0)
    return result?.optJSONObject("data") ?: throw PlaylistSyncException(PlaylistIssue.REJECTED)
}

internal suspend fun PartnerPlaylists.readQq(target: PartnerList): PartnerSnapshot {
    val tracks = mutableListOf<PartnerTrack>()
    var total = -1
    var offset = 0
    val pages = mutableSetOf<List<String>>()
    while (offset < 10000) {
        val params = JSONObject().put("disstid", target.id).put("dirid", 0).put("song_begin", offset)
            .put("song_num", 100).put("tag", true).put("userinfo", true).put("orderlist", true).put("onlysonglist", false)
        val data = qqCall("music.srfDissInfo.DissInfo", "CgiGetDiss", params)
        requireSync(data.optInt("subcode", 0) == 0)
        val count = data.optInt("total_song_num", -1)
        if (offset == 0) total = count else requireSync(count == total, PlaylistIssue.CHANGED)
        val list = data.optJSONArray("songlist") ?: throw PlaylistSyncException(PlaylistIssue.INCOMPLETE)
        val page = list.objects().mapNotNull { item ->
            val raw = item.optJSONObject("track") ?: item.optJSONObject("songInfo") ?: item.optJSONObject("song") ?: item
            val song = qq.parseSong(raw)
            if (song.songMid.isBlank() || song.songMid == "null" || song.songName.isBlank()) null
            else PartnerTrack(song.toSongItem())
        }
        if (page.size != list.length()) return PartnerSnapshot(target, tracks + page, false)
        if (page.isEmpty() || !pages.add(page.map { it.key })) break
        tracks += page
        offset += list.length()
        if (offset >= total || data.optInt("hasmore", 1) == 0) break
    }
    return PartnerSnapshot(target, tracks, total == tracks.size && tracks.size == offset)
}

// PlaylistDetailWrite parameters follow Troisfosref/NeriPlayer's QQMusicPlaylistEditor (MusicOne).
internal suspend fun PartnerPlaylists.changeQq(target: PartnerList, tracks: List<PartnerTrack>, add: Boolean) {
    val directory = target.directory ?: throw PlaylistSyncException(PlaylistIssue.READ_ONLY)
    val ids = tracks.map { track ->
        val data = qqCall("music.pf_song_detail_svr", "get_song_detail_yqq", JSONObject().put("song_mid", track.id))
        val detail = data.optJSONObject("track_info") ?: data.optJSONObject("trackInfo")
            ?: throw PlaylistSyncException(PlaylistIssue.REJECTED)
        requireSync(detail.text("mid", "songmid") == track.id)
        val id = detail.positive("id", "songid") ?: throw PlaylistSyncException(PlaylistIssue.REJECTED)
        val type = when (val raw = detail.optInt("type", detail.optInt("songtype"))) {
            0, 1 -> 0
            5, 111, 112, 113 -> raw
            else -> 1
        }
        JSONObject().put("songId", id).put("songType", type)
    }
    for (batch in ids.chunked(100)) {
        val params = JSONObject().put("dirId", directory).put("tid", target.id).put("dirName", target.title)
            .put("bFmtUtf8", true).put("source", "normal").put("v_songInfo", JSONArray(batch))
        val result = qqCall("music.musicasset.PlaylistDetailWrite", if (add) "AddSonglist" else "DelSonglist", params)
        requireSync(result.optInt("retCode", -1) == 0)
    }
}
