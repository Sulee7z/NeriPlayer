package moe.ouom.neriplayer.data.model.music

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels

/** Keep the app channel, LX source and legacy album marker in one place. */
enum class PartnerMusicPlatform(val channel: String, val lxKey: String, val albumPrefix: String) {
    QQ(ListenTogetherChannels.QQ_MUSIC, "tx", "QQMusic"),
    KUGOU(ListenTogetherChannels.KUGOU, "kg", "Kugou"),
    KUWO(ListenTogetherChannels.KUWO, "kw", "Kuwo");

    companion object {
        fun channel(value: String?): PartnerMusicPlatform? = when (value?.trim()?.lowercase()) {
            "qq", "qqmusic", "qq_music", "tx" -> QQ
            "kugou", "kg" -> KUGOU
            "kuwo", "kw" -> KUWO
            else -> null
        }
    }
}

fun SongItem.partnerPlatform(): PartnerMusicPlatform? {
    if (!channelId.isNullOrBlank()) return PartnerMusicPlatform.channel(channelId)
    return PartnerMusicPlatform.entries.firstOrNull { album.startsWith(it.albumPrefix, ignoreCase = true) }
        ?: sourceStableKey?.takeIf { ':' in it }?.substringBefore(':')?.let(PartnerMusicPlatform::channel)
}

/** The local numeric id can be a hashCode. Never send it as an upstream media id. */
fun SongItem.partnerAudioId(): String? {
    val platform = partnerPlatform() ?: return null
    val raw = audioId?.trim()?.takeIf { it.isNotEmpty() }
        ?: sourceStableKey?.takeIf { ':' in it && PartnerMusicPlatform.channel(it.substringBefore(':')) == platform }
            ?.substringAfter(':')?.trim() ?: return null
    val id = if (platform == PartnerMusicPlatform.KUWO) raw.removePrefix("MUSIC_") else raw
    return id.takeIf { it.isNotBlank() && !it.equals("null", true) }
}
