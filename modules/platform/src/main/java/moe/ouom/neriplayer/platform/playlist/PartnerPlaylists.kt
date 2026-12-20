package moe.ouom.neriplayer.platform.playlist

import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.data.model.music.partnerAudioId
import moe.ouom.neriplayer.network.http.awaitResponse
import moe.ouom.neriplayer.network.http.readTextBounded
import moe.ouom.neriplayer.platform.auth.PlatformLoginCookies
import moe.ouom.neriplayer.platform.auth.platformCookieHeader
import moe.ouom.neriplayer.platform.kugou.api.KugouApi
import moe.ouom.neriplayer.platform.kuwo.api.KuwoApi
import moe.ouom.neriplayer.platform.qq.api.QQMusicApi
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Cloud list IDs are account scoped. A Kugou public special ID is a different namespace. */
data class PartnerList(
    val platform: PartnerMusicPlatform, val id: Long, val title: String,
    val cover: String? = null, val count: Int = 0, val writable: Boolean = false,
    val directory: Long? = null, val cloud: Boolean = false
) {
    init { require(id > 0 && title.isNotBlank()) }
    val key get() = "${platform.channel}:${if (cloud) "cloud" else "list"}:$id"
}

data class PartnerTrack(val song: SongItem, val fileId: Long? = null, val mixId: Long? = null) {
    val id = requireNotNull(song.partnerAudioId())
    val key = if (song.channelId == "kugou") id.lowercase() else id
}

data class PartnerSnapshot(val target: PartnerList, val tracks: List<PartnerTrack>, val complete: Boolean) {
    val keys = tracks.map { it.key }
}

enum class PlaylistIssue { LOGIN, CHANGED, INCOMPLETE, READ_ONLY, REJECTED, UNVERIFIED, BUSY, NETWORK, FORMAT }
class PlaylistSyncException(val issue: PlaylistIssue, val serviceCode: Int? = null) : IOException(issue.name)
internal fun requireSync(ok: Boolean, issue: PlaylistIssue = PlaylistIssue.REJECTED) {
    if (!ok) throw PlaylistSyncException(issue)
}

interface PartnerCatalog {
    val platform: PartnerMusicPlatform
    val account: String
    fun checkSession()
    suspend fun lists(): List<PartnerList>
    suspend fun read(target: PartnerList): PartnerSnapshot
    suspend fun change(target: PartnerList, tracks: List<PartnerTrack>, add: Boolean)
}

/** A dialog keeps one immutable account snapshot. No redirects, credential persistence or write retries. */
class PartnerPlaylists(
    override val platform: PartnerMusicPlatform,
    client: OkHttpClient,
    private val current: () -> Map<String, String>
) : PartnerCatalog {
    private val original = current().toMap()
    internal val cookies: Map<String, String> = when (platform) {
        PartnerMusicPlatform.QQ -> PlatformLoginCookies.qq(original)
        PartnerMusicPlatform.KUGOU -> PlatformLoginCookies.kugou(original)
        PartnerMusicPlatform.KUWO -> PlatformLoginCookies.kuwo(original)
    }
    internal val user = (if (platform == PartnerMusicPlatform.QQ) cookies["uin"]?.trimStart('o') else cookies["userid"])
        ?.toLongOrNull()?.takeIf { it > 0L } ?: 0L
    val signedIn = user > 0 && when (platform) {
        PartnerMusicPlatform.QQ -> PlatformLoginCookies.hasQq(cookies)
        PartnerMusicPlatform.KUGOU -> PlatformLoginCookies.hasKugou(cookies)
        PartnerMusicPlatform.KUWO -> PlatformLoginCookies.hasKuwo(cookies)
    }
    val hasSavedAccount = original.isNotEmpty()
    override val account = MessageDigest.getInstance("SHA-256").digest("${platform.channel}:$user".toByteArray()).toHexString()
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).cookieJar(CookieJar.NO_COOKIES).callTimeout(18, TimeUnit.SECONDS).build()
    internal val qq: QQMusicApi by lazy { QQMusicApi(http) { this@PartnerPlaylists.cookies } }
    private val kg by lazy { KugouApi(http) { emptyMap() } }
    private val kw: KuwoApi by lazy { KuwoApi(http) { this@PartnerPlaylists.cookies } }

    override fun checkSession() = requireSync(current() == original, PlaylistIssue.CHANGED)

    override suspend fun lists(): List<PartnerList> = withContext(Dispatchers.IO) {
        checkSession()
        requireSync(signedIn, PlaylistIssue.LOGIN)
        val result = when (platform) {
            PartnerMusicPlatform.QQ -> qq.getUserPlaylists(cookies.getValue("uin"), num = 100, maxPages = 50)
                .filter { it.dissId > 0 && it.title.isNotBlank() }.map {
                    PartnerList(platform, it.dissId, it.title, it.picUrl, it.songCount,
                        writable = it.ownedDirectory != null, directory = it.ownedDirectory)
                }
            PartnerMusicPlatform.KUGOU -> kugouLists()
            PartnerMusicPlatform.KUWO -> kuwoLists()
        }
        checkSession()
        result.distinctBy { it.key }
    }

    override suspend fun read(target: PartnerList): PartnerSnapshot = withContext(Dispatchers.IO) {
        checkSession()
        requireSync(target.platform == platform)
        val snapshot = when (platform) {
            PartnerMusicPlatform.QQ -> readQq(target)
            PartnerMusicPlatform.KUGOU -> if (target.cloud) readKugouCloud(target) else {
                val detail = kg.getPlaylistDetail(target.id)
                val tracks = detail.songs.map { PartnerTrack(it.toPartnerSong(detail.coverUrl)) }
                PartnerSnapshot(target.copy(writable = false), tracks, tracks.size == detail.totalSongCount)
            }
            PartnerMusicPlatform.KUWO -> {
                val detail = kw.getPlaylistDetail(target.id)
                val tracks = detail.songs.map { PartnerTrack(it.toPartnerSong(detail.coverUrl)) }
                PartnerSnapshot(target, tracks, detail.complete && tracks.size == detail.totalSongCount)
            }
        }
        checkSession()
        if (snapshot.keys.toSet().size != snapshot.keys.size || snapshot.tracks.any { it.song.name.isBlank() }) {
            snapshot.copy(complete = false)
        } else snapshot
    }

    override suspend fun change(target: PartnerList, tracks: List<PartnerTrack>, add: Boolean) = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext
        checkSession()
        requireSync(signedIn && target.platform == platform && target.writable, PlaylistIssue.READ_ONLY)
        requireSync(tracks.all { it.song.channelId == platform.channel })
        val owned = lists().singleOrNull { it.key == target.key && it.writable && it.directory == target.directory }
            ?: throw PlaylistSyncException(PlaylistIssue.READ_ONLY)
        when (platform) {
            PartnerMusicPlatform.QQ -> changeQq(owned, tracks, add)
            PartnerMusicPlatform.KUGOU -> changeKugou(owned, tracks, add)
            PartnerMusicPlatform.KUWO -> changeKuwo(owned, tracks, add)
        }
        checkSession()
    }

    internal suspend fun send(
        builder: Request.Builder, referer: String, json: String? = null, requestCookies: Map<String, String> = cookies
    ): JSONObject {
        checkSession()
        builder.header("Referer", referer).header("Cache-Control", "no-cache, no-store")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0 Safari/537.36")
        requestCookies.platformCookieHeader().takeIf { it.isNotEmpty() }?.let { builder.header("Cookie", it) }
        if (json != null) builder.post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
        val request = builder.build()
        val allowedHost = when (platform) {
            PartnerMusicPlatform.KUGOU -> "gateway.kugou.com"
            PartnerMusicPlatform.KUWO -> "nplserver.kuwo.cn"
            PartnerMusicPlatform.QQ -> "u.y.qq.com"
        }
        requireSync(request.url.isHttps && request.url.host == allowedHost && request.url.port == 443)
        val result = try {
            http.newCall(request).awaitResponse { response ->
                if (response.code == 401) throw PlaylistSyncException(PlaylistIssue.LOGIN, response.code)
                if (!response.isSuccessful) throw PlaylistSyncException(PlaylistIssue.REJECTED, response.code)
                val text = response.body.readTextBounded(4 * 1024 * 1024).trim().removePrefix("\uFEFF")
                if (!text.startsWith('{')) throw PlaylistSyncException(PlaylistIssue.FORMAT)
                JSONObject(text)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: PlaylistSyncException) { throw error }
        catch (_: IOException) { throw PlaylistSyncException(PlaylistIssue.NETWORK) }
        catch (_: org.json.JSONException) { throw PlaylistSyncException(PlaylistIssue.FORMAT) }
        checkSession()
        return result
    }
}

internal val PlaylistSyncException.canTryAlternateRead: Boolean
    get() = (issue == PlaylistIssue.FORMAT || issue == PlaylistIssue.REJECTED) &&
        serviceCode != 401 && serviceCode != 403 && serviceCode != 429

/** Only for alternate versions of a read endpoint. Never replay writes or switch accounts. */
internal suspend fun <T> PartnerPlaylists.readCompatible(
    preferred: suspend () -> T, alternate: suspend () -> T
): T = try {
    preferred()
} catch (failure: PlaylistSyncException) {
    if (!failure.canTryAlternateRead) throw failure
    checkSession()
    try { alternate() } catch (other: PlaylistSyncException) {
        if (other.issue == PlaylistIssue.FORMAT && failure.serviceCode != null) throw failure
        throw other
    }
}

internal fun JSONObject.text(vararg keys: String): String = keys.asSequence().mapNotNull { key ->
    opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
}.firstOrNull().orEmpty()

internal fun JSONArray.objects() = (0 until length()).mapNotNull(::optJSONObject)

internal fun JSONObject.positive(vararg keys: String) = keys.asSequence().map { optLong(it) }.firstOrNull { it > 0 }
