package moe.ouom.neriplayer.platform.playlist

import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.platform.auth.PlatformLoginCookies
import moe.ouom.neriplayer.platform.stream.mediaUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject

private const val ENDPOINT = "https://nplserver.kuwo.cn/pl.svc"

// TuneFree_Mobile uses getlistbyuid. LxMine's getlist can also return session-only playlists.
internal suspend fun PartnerPlaylists.kuwoLists(): List<PartnerList> {
    val byUser = try { requestKuwoLists(session = false) } catch (failure: PlaylistSyncException) {
        if (!failure.canTryAlternateRead) throw failure
        null
    }
    if (!byUser.isNullOrEmpty()) return byUser
    checkSession()
    return try { requestKuwoLists(session = true) } catch (failure: PlaylistSyncException) {
        if (byUser != null && failure.issue == PlaylistIssue.FORMAT) byUser else throw failure
    }
}

private suspend fun PartnerPlaylists.requestKuwoLists(session: Boolean): List<PartnerList> {
    val url = ENDPOINT.toHttpUrl().newBuilder().addQueryParameter("uid", user.toString())
        .addQueryParameter("encode", "utf8")
    if (session) {
        val sid = PlatformLoginCookies.kuwoSessionId(cookies) ?: throw PlaylistSyncException(PlaylistIssue.LOGIN)
        url.addQueryParameter("op", "getlist").addQueryParameter("sid", sid)
            .addQueryParameter("keyset", "pl2012").addQueryParameter("rformat", "json")
    } else url.addQueryParameter("op", "getlistbyuid").addQueryParameter("bigid", "1")
    val result = send(Request.Builder().url(url.build()), "https://www.kuwo.cn/")
    val code = result.optInt("code", result.optInt("status", -1))
    if (code == 401 || result.text("reason").uppercase() in setOf("NOT_LOGIN", "LOGIN_FAILED", "SID_INVALID", "INVALID_SID")) {
        throw PlaylistSyncException(PlaylistIssue.LOGIN)
    }
    if ((result.has("result") && !result.text("result").equals("ok", true)) ||
        !result.optBoolean("success", true) || code !in listOf(-1, 0, 1, 200)) {
        throw PlaylistSyncException(PlaylistIssue.REJECTED, code.takeIf { it >= 0 })
    }
    result.positive("uid", "userid")?.let { requireSync(it == user, PlaylistIssue.CHANGED) }
    val data = result.optJSONObject("data") ?: result
    val rows = data.optJSONArray("plist") ?: data.optJSONArray("musiclist") ?: data.optJSONArray("list")
        ?: data.optJSONArray("lists") ?: result.optJSONArray("data") ?: throw PlaylistSyncException(PlaylistIssue.FORMAT)
    val confirmed = result.text("result").equals("ok", true) || code == 200 || result.optBoolean("success")
    val lists = rows.objects().mapNotNull { row -> row.kuwoPlaylist(user, confirmed) }
    if (lists.isEmpty() && (rows.length() > 0 || data.optInt("total") > 0)) throw PlaylistSyncException(PlaylistIssue.FORMAT)
    return lists
}

private fun JSONObject.kuwoPlaylist(user: Long, confirmed: Boolean): PartnerList? {
    val id = positive("id", "pid", "listid", "playlistId") ?: return null
    val title = text("title", "name", "listname").ifBlank { return null }
    val owned = confirmed && positive("uid", "userid") == user && text("type").equals("GENERAL", true) &&
        title !in setOf("我喜欢", "我喜欢的音乐", "默认收藏")
    val cover = mediaUrl(text("pic", "img", "cover"))?.let {
        if (it.startsWith("http://")) "https://" + it.removePrefix("http://") else it
    }
    return PartnerList(PartnerMusicPlatform.KUWO, id, title, cover,
        optInt("musicnum", optInt("total", optInt("count"))), owned)
}

internal suspend fun PartnerPlaylists.changeKuwo(target: PartnerList, tracks: List<PartnerTrack>, add: Boolean) {
    val sid = PlatformLoginCookies.kuwoSessionId(cookies) ?: throw PlaylistSyncException(PlaylistIssue.LOGIN)
    requireSync(tracks.all { (it.id.toLongOrNull() ?: 0) > 0 })
    for (track in tracks) {
        // Use only track operations. The similarly named 'del' can remove the entire list.
        val url = ENDPOINT.toHttpUrl().newBuilder().addQueryParameter("op", if (add) "addsong" else "delsong")
            .addQueryParameter("uid", user.toString()).addQueryParameter("sid", sid)
            .addQueryParameter("pid", target.id.toString()).addQueryParameter("rid", track.id)
            .addQueryParameter("encode", "utf8").addQueryParameter("keyset", "pl2012").addQueryParameter("rformat", "json").build()
        val result = send(Request.Builder().url(url), "https://www.kuwo.cn/")
        requireSync(if (result.has("result")) result.text("result") == "ok"
            else result.optInt("code") == 200 || result.optInt("status") == 200)
    }
}
