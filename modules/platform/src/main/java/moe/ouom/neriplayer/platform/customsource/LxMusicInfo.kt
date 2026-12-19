package moe.ouom.neriplayer.platform.customsource

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.partnerPlatform
import org.json.JSONArray
import org.json.JSONObject

/** LX Mobile src/utils/index.ts: toOldMusicInfo. Native IDs and hashes are distinct. */
internal fun buildLxMusicInfo(
    song: SongItem,
    platform: String = CustomAudioSource.LX_SOURCE_NETEASE,
    nativeId: String = song.audioId?.takeIf { it.isNotBlank() } ?: song.id.toString(),
    match: PlatformMatch? = null
): JSONObject {
    val qualities = match?.qualityTypes?.takeIf { it.isNotEmpty() }
        ?: listOf("128k", "320k", "flac", "flac24bit").associateWith { emptyMap() }
    val seconds = song.durationMs.coerceAtLeast(0) / 1000
    val original = song.partnerPlatform()
    val samePlatform = original?.lxKey == platform
    val secondaryId = song.subAudioId?.trim()?.takeIf { samePlatform && it.isNotEmpty() && it != "null" }
    val songMid = match?.songmid ?: (if (platform == "kg") secondaryId else null) ?: nativeId
    return JSONObject().apply {
        put("songmid", songMid)
        put("id", songMid)
        put("source", platform)
        put("name", song.name)
        put("singer", song.artist)
        put("albumName", original?.let { song.album.removePrefix(it.albumPrefix) } ?: song.album)
        put("albumId", if ((platform == "wy" && original == null) || (samePlatform && song.albumId > 0)) song.albumId.toString() else "")
        put("interval", if (seconds > 0) "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}" else "")
        put("img", song.coverUrl.orEmpty())
        put("typeUrl", JSONObject())
        put("types", JSONArray().apply {
            qualities.forEach { (quality, fields) -> put(JSONObject(fields).put("type", quality)) }
        })
        put("_types", JSONObject().apply {
            qualities.forEach { (quality, fields) -> put(quality, JSONObject(fields)) }
        })
        when (platform) {
            "kg" -> put("hash", nativeId)
            "tx" -> {
                put("strMediaMid", secondaryId ?: nativeId)
                put("albumMid", "")
                put("songId", "")
            }
            "mg" -> put("copyrightId", nativeId)
        }
        match?.extra?.forEach { (key, value) -> if (value.isNotBlank()) put(key, value) }
        if (platform == "tx" && secondaryId != null) put("strMediaMid", secondaryId)
    }
}
