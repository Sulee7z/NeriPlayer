package moe.ouom.neriplayer.platform.playlist

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

private const val ENDPOINT = "https://nplserver.kuwo.cn/pl.svc"

// TuneFree_Mobile: getlistbyuid returns the complete catalog; only getlistinfo takes pages.
internal suspend fun PartnerPlaylists.kuwoLists(): List<PartnerList> {
    val url = ENDPOINT.toHttpUrl().newBuilder().addQueryParameter("op", "getlistbyuid")
        .addQueryParameter("bigid", "1").addQueryParameter("uid", user.toString()).addQueryParameter("encode", "utf8").build()
    val result = send(Request.Builder().url(url), "https://www.kuwo.cn/")
    requireSync(result.text("result") == "ok")
    val rows = result.optJSONArray("plist") ?: throw PlaylistSyncException(PlaylistIssue.INCOMPLETE)
    return rows.objects().mapNotNull { row ->
        val id = row.positive("id", "pid") ?: return@mapNotNull null
        val title = row.text("title", "name").ifBlank { return@mapNotNull null }
        val owned = row.positive("uid") == user && row.text("type").equals("GENERAL", true)
        PartnerList(platform, id, title, row.text("pic"), row.optInt("musicnum"), owned)
    }
}

internal suspend fun PartnerPlaylists.changeKuwo(target: PartnerList, tracks: List<PartnerTrack>, add: Boolean) {
    val sid = cookies["websid"] ?: cookies["sid"] ?: throw PlaylistSyncException(PlaylistIssue.LOGIN)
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
