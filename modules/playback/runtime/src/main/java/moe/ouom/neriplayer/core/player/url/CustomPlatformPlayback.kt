package moe.ouom.neriplayer.core.player.url

import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.platform.customsource.CustomSourceManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

internal fun customPlatformKey(song: SongItem): String? = when {
    song.channelId == "qq" || song.album.startsWith("QQMusic") -> "tx"
    song.channelId == "kugou" || song.album.startsWith("Kugou") -> "kg"
    song.channelId == "kuwo" || song.album.startsWith("Kuwo") -> "kw"
    else -> null
}

internal class CustomPlatformPlayback(
    private val repositories: () -> PlayerRepositoryDependencies,
    private val quality: () -> String,
    private val events: PlaybackUrlEventsPort
) {
internal suspend fun resolveCustomPlatformAudio(
    song: SongItem,
    suppressError: Boolean,
    sideEffects: RefreshResolverSideEffects,
    forceRefresh: Boolean = false
): SongUrlResult {
    val platform = customPlatformKey(song) ?: return SongUrlResult.Failure
    val repositories = repositories()
    val id = song.audioId?.takeIf { it.isNotBlank() } ?: return SongUrlResult.Failure
    try {
        val custom = repositories.customSourceManager?.resolveSongByPlatform(
            song, platform, id, qualityKey = quality(), forceRefresh = forceRefresh
        )
        val url = custom ?: when (platform) {
            "tx" -> repositories.qqMusicApi?.resolveSongPlayUrl(id, forceRefresh)
            "kg" -> repositories.kugouApi?.resolvePlayUrl(id)
            "kw" -> repositories.kuwoApi?.resolvePlayUrl(id)
            else -> null
        }
        if (!url.isNullOrBlank()) return customAudioResult(song, url, quality())
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w("NERI-PlayerManager", "自有平台音源解析失败: $platform", error)
    }
    if (!suppressError) sideEffects.emitError {
        events.postPlayerEvent(PlayerEvent.ShowError(events.getLocalizedString(CoreCommonR.string.error_no_play_url)))
    }
    return SongUrlResult.Failure
}
}

internal suspend fun resolveNeteaseCustomAudio(
    song: SongItem,
    manager: CustomSourceManager?,
    quality: String,
    forceRefresh: Boolean
): SongUrlResult.Success? {
    manager ?: return null
    return try {
        val url = manager.resolveNeteaseUrl(song, quality, forceRefresh)
        url?.let { customAudioResult(song, it, quality) }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w("NERI-PlayerManager", "自定义音源解析失败，继续使用上游回退", error)
        null
    }
}

internal suspend fun resolveNeteaseOtherSourceAudio(
    song: SongItem,
    manager: CustomSourceManager?,
    quality: String,
    forceRefresh: Boolean = false
): SongUrlResult.Success? {
    manager ?: return null
    return try {
        val url = manager.resolveNeteaseViaOtherPlatforms(song, quality, forceRefresh)
        url?.let { customAudioResult(song, it, quality) }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w("NERI-PlayerManager", "自定义音源跨平台回退失败，继续使用内置回退", error)
        null
    }
}

internal fun customAudioResult(song: SongItem, url: String, quality: String): SongUrlResult.Success {
    val identity = "${song.channelId}:${song.audioId}:${song.id}:$quality:$url"
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
        .joinToString("") { "%02x".format(it) }
    return SongUrlResult.Success(url, durationMs = song.durationMs.takeIf { it > 0L },
        cacheKeyOverride = "custom-source-$digest", representationIdentity = "custom-source-$digest")
}
