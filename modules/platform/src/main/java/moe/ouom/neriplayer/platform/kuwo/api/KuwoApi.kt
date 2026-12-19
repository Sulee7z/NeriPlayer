package moe.ouom.neriplayer.platform.kuwo.api

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 */

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.network.http.readUtf8Bounded
import moe.ouom.neriplayer.network.http.awaitResponse
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import moe.ouom.neriplayer.platform.stream.PlatformMediaCache
import moe.ouom.neriplayer.platform.stream.mediaUrl
import moe.ouom.neriplayer.platform.stream.mediaUrls
import moe.ouom.neriplayer.platform.auth.PlatformLoginCookies

private const val TAG = "KuwoApi"

private const val KUWO_PC_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"

/** 酷我歌单摘要 */
data class KuwoPlaylistSummary(
    val playlistId: Long,
    val title: String,
    val picUrl: String? = null,
    val listenCount: Long = 0L,
    val songCount: Int = 0
)

/** 酷我歌曲信息 */
data class KuwoSong(
    val mid: String,
    val name: String,
    val artist: String,
    val albumName: String? = null,
    val albumId: Long = 0L,
    val durationMs: Long = 0L,
    val coverUrl: String? = null
)

data class KuwoPlaylistDetail(
    val playlistId: Long,
    val title: String,
    val coverUrl: String?,
    val listenCount: Long,
    val totalSongCount: Int,
    val songs: List<KuwoSong>,
    val complete: Boolean = true
)

/**
 * 酷我音乐 API 客户端。
 *
 * - 热门歌单: wapi.kuwo.cn 老接口, 匿名可用
 * - 歌单详情: nplserver.kuwo.cn pl.svc
 * - 播放地址: antiserver.kuwo.cn anti.s (rid=歌曲mid, 无需登录)
 */
class KuwoApi(
    private val client: OkHttpClient,
    private val cookieProvider: () -> Map<String, String> = { emptyMap() }
) {
    private val playUrlCache = PlatformMediaCache()

    fun hasLogin(): Boolean = PlatformLoginCookies.hasKuwo(cookieProvider())

    /** 热门歌单 */
    suspend fun getHotPlaylists(page: Int = 1, count: Int = 30): List<KuwoPlaylistSummary> {
        return withContext(Dispatchers.IO) {
            try {
                val url = "https://wapi.kuwo.cn/api/pc/classify/playlist/getRcmPlayList"
                    .toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("loginUid", "0")
                    .addQueryParameter("loginSid", "0")
                    .addQueryParameter("appUid", "76039576")
                    .addQueryParameter("pn", page.toString())
                    .addQueryParameter("rn", count.toString())
                    .addQueryParameter("order", "hot")
                    .build()
                val responseJson = execute(url.toString())
                val root = JSONObject(responseJson)
                val list = root.optJSONObject("data")
                    ?.optJSONArray("data")
                    ?: return@withContext emptyList()
                buildList {
                    for (i in 0 until list.length()) {
                        val item = list.optJSONObject(i) ?: continue
                        val id = item.optString("id").toLongOrNull() ?: continue
                        add(
                            KuwoPlaylistSummary(
                                playlistId = id,
                                title = item.optString("name"),
                                picUrl = item.optString("img")
                                    .takeIf { it.isNotBlank() }
                                    ?.let { if (it.startsWith("http://")) "https://" + it.removePrefix("http://") else it },
                                listenCount = item.optLong("listencnt"),
                                songCount = item.optInt("total")
                            )
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NPLogger.d(TAG, "热门歌单加载失败: ${e.message}")
                emptyList()
            }
        }
    }

    /** 登录用户的歌单(尽力而为, 需要 kw_token csrf, 失败返回空由调用方回退热门) */
    suspend fun getUserPlaylists(uid: String, count: Int = 30): List<KuwoPlaylistSummary> {
        if (uid.isBlank()) return emptyList()
        return withContext(Dispatchers.IO) {
            try {
                val url = "https://www.kuwo.cn/api/www/playlist/getUserPlaylist"
                    .toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("uid", uid)
                    .addQueryParameter("pn", "1")
                    .addQueryParameter("rn", count.toString())
                    .build()
                val responseJson = execute(url.toString())
                val root = JSONObject(responseJson)
                if (root.optInt("code") != 200) return@withContext emptyList()
                val dataObj = root.optJSONObject("data") ?: return@withContext emptyList()
                val list = dataObj.optJSONArray("list")
                    ?: dataObj.optJSONObject("list")?.optJSONArray("data")
                    ?: return@withContext emptyList()
                buildList {
                    for (i in 0 until list.length()) {
                        val item = list.optJSONObject(i) ?: continue
                        val id = item.optString("id").toLongOrNull()
                            ?: item.optLong("playlistId").takeIf { it > 0L }
                            ?: continue
                        val title = item.optString("name").takeIf { it.isNotBlank() } ?: continue
                        add(
                            KuwoPlaylistSummary(
                                playlistId = id,
                                title = title,
                                picUrl = item.optString("pic")
                                    .takeIf { it.isNotBlank() },
                                listenCount = item.optLong("listencnt"),
                                songCount = item.optInt("total")
                            )
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NPLogger.d(TAG, "我的歌单加载失败: ${e.message}")
                emptyList()
            }
        }
    }

    /** 歌单详情 */
    suspend fun getPlaylistDetail(playlistId: Long): KuwoPlaylistDetail {
        require(playlistId > 0L) { "invalid playlist id" }
        return withContext(Dispatchers.IO) {
            val url = "https://nplserver.kuwo.cn/pl.svc"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("op", "getlistinfo")
                .addQueryParameter("pid", playlistId.toString())
                .addQueryParameter("pn", "0")
                .addQueryParameter("rn", "500")
                .addQueryParameter("encode", "utf8")
                .addQueryParameter("keyset", "pl2012")
                .addQueryParameter("identity", "kuwo")
                .addQueryParameter("pcmp4", "1")
                .addQueryParameter("vipver", "MUSIC_9.0.5.0_W1")
                .addQueryParameter("newver", "1")
                .build()
            val responseJson = execute(url.toString())
            val root = JSONObject(responseJson)
            if (root.optString("result") != "ok") {
                throw IOException("酷我歌单不存在: $playlistId")
            }
            val musicList = root.optJSONArray("musiclist") ?: throw IOException("酷我歌单缺少歌曲列表")
            val total = root.optInt("total", -1)
            val firstPageSize = musicList.length()
            if (total > firstPageSize && firstPageSize > 0) {
                val seen = hashSetOf(musicList.optJSONObject(0)?.kuwoTrackId())
                for (page in 1..minOf(199, (total - 1) / firstPageSize)) {
                    val next = JSONObject(execute(url.newBuilder().setQueryParameter("pn", "$page").build().toString()))
                    if (next.optString("result") != "ok" || next.optInt("total", -1) != total) break
                    val rows = next.optJSONArray("musiclist") ?: break
                    if (rows.length() == 0 || !seen.add(rows.optJSONObject(0)?.kuwoTrackId())) break
                    for (i in 0 until rows.length()) musicList.put(rows.get(i))
                    if (musicList.length() >= total) break
                }
            }
            val songs = ArrayList<KuwoSong>()
            if (musicList.length() > 0) {
                for (i in 0 until musicList.length()) {
                    val item = musicList.optJSONObject(i) ?: continue
                    val mid = item.kuwoTrackId() ?: continue
                    songs.add(
                        KuwoSong(
                            mid = mid,
                            name = item.optString("name"),
                            artist = item.optString("artist").replace('&', '/'),
                            albumName = item.optString("album").takeIf { it.isNotBlank() },
                            albumId = item.optLong("albumid"),
                            durationMs = item.kuwoDurationMs(),
                            coverUrl = (mediaUrl(item.opt("albumpic")) ?: mediaUrl(item.opt("pic")))
                                ?.replace("/albumcover/120/", "/albumcover/500/")
                        )
                    )
                }
            }
            KuwoPlaylistDetail(
                playlistId = playlistId,
                title = root.optString("title"),
                coverUrl = root.optString("pic").takeIf { it.isNotBlank() },
                listenCount = root.optLong("playnum"),
                totalSongCount = total.takeIf { it >= 0 } ?: songs.size,
                songs = songs,
                complete = total == songs.size && total == musicList.length()
            )
        }
    }

    /**
     * 解析歌曲播放地址(mid)。antiserver 接口无需登录。
     */
    suspend fun resolvePlayUrl(mid: String, forceRefresh: Boolean = false): String? =
        resolvePlayUrls(mid, forceRefresh).firstOrNull()

    suspend fun resolvePlayUrls(mid: String, forceRefresh: Boolean = false): List<String> {
        val rid = mid.trim().removePrefix("MUSIC_")
        if (rid.isBlank()) return emptyList()
        return playUrlCache.get(rid, forceRefresh, cookieProvider) { cookies ->
            if (PlatformLoginCookies.hasKuwo(cookies)) {
                val target = "https://www.kuwo.cn/api/v1/www/music/playUrl".toHttpUrl().newBuilder()
                    .addQueryParameter("mid", rid).addQueryParameter("type", "music")
                    .addQueryParameter("httpsStatus", "1").addQueryParameter("plat", "web_www").build()
                try {
                    val result = parseKuwoMediaUrls(execute(target.toString(), cookies))
                    if (result.isNotEmpty()) return@get result
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    NPLogger.d(TAG, "酷我账号播放请求失败: ${error.javaClass.simpleName}")
                }
            }
            try {
                val target = "https://antiserver.kuwo.cn/anti.s"
                    .toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("type", "convert_url")
                    .addQueryParameter("rid", rid)
                    .addQueryParameter("format", "mp3")
                    .addQueryParameter("response", "url")
                    .build()
                parseKuwoMediaUrls(execute(target.toString()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NPLogger.d(TAG, "酷我播放地址解析失败: ${e.javaClass.simpleName}")
                emptyList()
            }
        }
    }

    @Throws(IOException::class)
    private suspend fun execute(url: String, cookies: Map<String, String> = cookieProvider()): String {
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", KUWO_PC_UA)
        if (url.startsWith("https://www.kuwo.cn/") || url.startsWith("https://nplserver.kuwo.cn/")) {
            requestBuilder.header("Referer", "https://www.kuwo.cn/")
            if (cookies.isNotEmpty()) requestBuilder.header("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            cookies["kw_token"]?.takeIf(String::isNotBlank)?.let { requestBuilder.header("csrf", it) }
        }
        return client.newCall(requestBuilder.build()).awaitResponse { response ->
            if (!response.isSuccessful) {
                throw IOException("酷我请求失败: ${response.code} for url: $url")
            }
            response.body.readUtf8Bounded(4 * 1024 * 1024)
        }
    }
}

private fun JSONObject.kuwoTrackId(): String? = sequenceOf("id", "rid", "musicrid").mapNotNull { key ->
    optString(key).trim().removePrefix("MUSIC_").toLongOrNull()?.takeIf { it > 0 }
}.firstOrNull()?.toString()

private fun JSONObject.kuwoDurationMs(): Long {
    for (key in listOf("song_duration", "duration", "DURATION", "songTimeMinutes")) {
        val parts = optString(key).trim().split(':')
        if (parts.size !in 1..3) continue
        val numbers = parts.mapNotNull(String::toDoubleOrNull)
        if (numbers.size != parts.size || numbers.first() < 0 || numbers.drop(1).any { it < 0 || it >= 60 }) continue
        val seconds = numbers.fold(0.0) { acc, unit -> acc * 60 + unit }
        if (seconds > 0 && seconds <= 86_400) return (seconds * 1000).toLong()
    }
    return 0L
}

internal fun parseKuwoMediaUrls(raw: String): List<String> {
    val text = raw.trim().removePrefix("\uFEFF").trim()
    mediaUrl(text)?.let { return listOf(it).filterNot(::isKuwoNoticeAudio) }
    if (!text.startsWith('{')) return emptyList()
    val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
    if (root.optInt("code", 200) !in listOf(0, 200) || root.optBoolean("success", true).not()) return emptyList()
    return (root.optJSONObject("data") ?: root).mediaUrls("url", "playUrl", "backupUrl").filterNot(::isKuwoNoticeAudio)
}

// The legacy endpoint returns this identical short clip for unrelated long tracks.
internal fun isKuwoNoticeAudio(url: String): Boolean {
    val parsed = url.toHttpUrl()
    return parsed.host == "kw-er.kuwo.cn" ||
        (parsed.host.endsWith(".kuwo.cn") && parsed.pathSegments.lastOrNull() == "588957081.mp3")
}
