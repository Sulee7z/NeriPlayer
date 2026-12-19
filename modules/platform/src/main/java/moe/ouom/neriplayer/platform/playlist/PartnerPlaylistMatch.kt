package moe.ouom.neriplayer.platform.playlist

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.platform.customsource.PlatformSongMatcher

/** Only catalog identifiers go to the destination; never send file paths, original IDs or playback URLs. */
suspend fun matchPartnerTrack(song: SongItem, platform: PartnerMusicPlatform): PartnerTrack? {
    val name = song.originalName?.takeIf(String::isNotBlank) ?: song.name
    val artist = song.originalArtist?.takeIf(String::isNotBlank) ?: song.artist
    if (name.isBlank() || artist.isBlank()) return null
    val match = PlatformSongMatcher.findNativeId(platform.lxKey, name, artist, song.durationMs) ?: return null
    val id = if (platform == PartnerMusicPlatform.KUGOU) match.extra["hash"] ?: return null else match.songmid
    val secondary = when (platform) {
        PartnerMusicPlatform.QQ -> match.extra["strMediaMid"]
        PartnerMusicPlatform.KUGOU -> match.songmid
        PartnerMusicPlatform.KUWO -> null
    }
    return PartnerTrack(partnerSong(platform, id, name, artist, match.extra["albumName"],
        match.extra["albumId"]?.toLongOrNull() ?: 0L, song.durationMs, null, secondary),
        mixId = match.extra["mixsongid"]?.toLongOrNull())
}
