package moe.ouom.neriplayer.platform.playlist

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.platform.kugou.api.KugouSong
import moe.ouom.neriplayer.platform.kuwo.api.KuwoSong

fun KugouSong.toPartnerSong(fallback: String?) = partnerSong(PartnerMusicPlatform.KUGOU, hash, name, artist,
    albumName, albumId, durationMs, coverUrl ?: fallback, audioId)

fun KuwoSong.toPartnerSong(fallback: String?) = partnerSong(PartnerMusicPlatform.KUWO, mid, name, artist,
    albumName, albumId, durationMs, coverUrl ?: fallback)

internal fun partnerSong(
    platform: PartnerMusicPlatform, id: String, name: String, artist: String,
    album: String?, albumId: Long, duration: Long, cover: String?, secondary: String? = null
) = SongItem(
    id = id.hashCode().toLong() and 0x7fffffffL, name = name, artist = artist,
    album = platform.albumPrefix + album.orEmpty(), albumId = albumId,
    durationMs = duration, coverUrl = cover, channelId = platform.channel, audioId = id,
    subAudioId = secondary, sourceStableKey = "${platform.channel}:$id"
)
