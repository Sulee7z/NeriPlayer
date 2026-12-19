package moe.ouom.neriplayer.platform.customsource

import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import moe.ouom.neriplayer.data.model.music.partnerAudioId
import moe.ouom.neriplayer.data.model.music.partnerPlatform
import moe.ouom.neriplayer.platform.kugou.api.KugouApi
import moe.ouom.neriplayer.platform.kuwo.api.KuwoApi
import moe.ouom.neriplayer.platform.qq.api.QQMusicApi
import moe.ouom.neriplayer.platform.stream.mediaUrl

/** Playback and download use the same platform identity, ordering and failure rules. */
suspend fun resolvePartnerSongUrls(
    song: SongItem,
    quality: String,
    manager: CustomSourceManager?,
    qq: QQMusicApi?,
    kugou: KugouApi?,
    kuwo: KuwoApi?,
    forceRefresh: Boolean,
    rejectedUrls: Set<String> = emptySet()
): List<String> {
    val platform = song.partnerPlatform() ?: return emptyList()
    val id = song.partnerAudioId() ?: return emptyList()
    val refresh = forceRefresh || rejectedUrls.isNotEmpty()
    suspend fun <T> attempt(stage: String, block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NPLogger.w("PartnerSongResolver", "${platform.channel}/$stage: ${error.javaClass.simpleName}")
        null
    }
    val priority = manager != null && attempt("settings") {
        manager.repository.load()
        manager.repository.priorityMode.value
    } == true
    suspend fun nativeUrls(): List<String> = attempt("native") {
        when (platform) {
            PartnerMusicPlatform.QQ -> qq?.resolveSongPlayUrls(id, song.subAudioId, refresh)
            PartnerMusicPlatform.KUGOU -> kugou?.resolvePlayUrls(id, refresh)
            PartnerMusicPlatform.KUWO -> kuwo?.resolvePlayUrls(id, refresh)
        }.orEmpty().mapNotNull(::mediaUrl).filterNot { it in rejectedUrls }.distinct().take(6)
    }.orEmpty()
    suspend fun scripts(): List<String> {
        if (manager == null) return emptyList()
        val direct = attempt("script") {
            manager.resolveSongByPlatform(song, platform.lxKey, id, qualityKey = quality,
                forceRefresh = refresh, rejectedUrls = rejectedUrls)
        }
        mediaUrl(direct)?.takeUnless { it in rejectedUrls }?.let { return listOf(it) }
        val other = attempt("cross-platform") {
            manager.resolveOtherPlatforms(song, platform.lxKey, quality, refresh, rejectedUrls)
        }
        return listOfNotNull(mediaUrl(other)?.takeUnless { it in rejectedUrls })
    }
    return if (priority) scripts().ifEmpty { nativeUrls() } else nativeUrls().ifEmpty { scripts() }
}
