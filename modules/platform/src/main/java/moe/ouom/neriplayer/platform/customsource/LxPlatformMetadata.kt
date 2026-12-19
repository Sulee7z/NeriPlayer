package moe.ouom.neriplayer.platform.customsource

import org.json.JSONObject
import java.util.Locale

internal fun kugouLxMatch(song: JSONObject): PlatformMatch? {
    val id = song.optString("Audioid")
    val hash = song.optString("FileHash")
    if (id.isBlank() || hash.isBlank()) return null
    val qualities = buildMap {
        listOf(
            Triple("128k", "FileHash", "FileSize"),
            Triple("320k", "HQFileHash", "HQFileSize"),
            Triple("flac", "SQFileHash", "SQFileSize"),
            Triple("flac24bit", "ResFileHash", "ResFileSize")
        ).forEach { (quality, hashKey, sizeKey) ->
            val qualityHash = song.optString(hashKey)
            if (qualityHash.isNotBlank() && song.optLong(sizeKey) > 0) {
                put(quality, mapOf("hash" to qualityHash, "size" to lxFileSize(song.optLong(sizeKey))))
            }
        }
    }
    return PlatformMatch(id, mapOf(
        "hash" to hash,
        "mixsongid" to song.optString("MixSongID"),
        "albumId" to song.optString("AlbumID"),
        "album_id" to song.optString("AlbumID"),
        "albumName" to song.optString("AlbumName")
    ), qualities)
}

internal fun tencentLxMatch(song: JSONObject): PlatformMatch? {
    val mid = song.optString("songmid").ifBlank { song.optString("mid") }
    if (mid.isBlank()) return null
    val file = song.optJSONObject("file")
    val albumMid = song.optJSONObject("album")?.optString("mid").orEmpty()
        .ifBlank { song.optString("albummid") }
    val qualities = buildMap {
        listOf("128k" to "size_128mp3", "320k" to "size_320mp3", "flac" to "size_flac", "flac24bit" to "size_hires")
            .forEach { (quality, sizeKey) ->
                val size = file?.optLong(sizeKey) ?: 0L
                if (size > 0L) put(quality, mapOf("size" to lxFileSize(size)))
            }
    }
    return PlatformMatch(mid, mapOf(
        "strMediaMid" to file?.optString("media_mid").orEmpty()
            .ifBlank { song.optString("strMediaMid") }.ifBlank { mid },
        "albumId" to albumMid,
        "albumMid" to albumMid,
        "songId" to song.optString("id").ifBlank { song.optString("songid") }
    ), qualities)
}

internal fun miguLxMatch(song: JSONObject): PlatformMatch? {
    val copyright = song.optString("copyrightId")
    val id = song.optString("songId").ifBlank { song.optString("id") }
    if (copyright.isBlank() || id.isBlank()) return null
    val formats = song.optJSONArray("audioFormats")
    val qualities = buildMap {
        if (formats != null) for (i in 0 until formats.length()) {
            val format = formats.optJSONObject(i) ?: continue
            val quality = when (format.optString("formatType")) {
                "PQ" -> "128k"; "HQ" -> "320k"; "SQ" -> "flac"; "ZQ", "ZQ24" -> "flac24bit"
                else -> continue
            }
            put(quality, mapOf("size" to lxFileSize(format.optLong("asize", format.optLong("isize")))))
        }
    }
    return PlatformMatch(id, mapOf(
        "copyrightId" to copyright,
        "albumId" to song.optString("albumId"),
        "albumName" to song.optString("album"),
        "lrcUrl" to song.optString("lrcUrl").ifBlank { song.optString("lyricUrl") },
        "mrcUrl" to song.optString("mrcurl"),
        "trcUrl" to song.optString("trcUrl")
    ), qualities)
}

private fun lxFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2fM", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.2fK", bytes / 1024.0)
    else -> "${bytes}B"
}
