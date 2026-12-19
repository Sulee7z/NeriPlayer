package moe.ouom.neriplayer.core.player.url

import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.platform.customsource.CustomSourceManager
import moe.ouom.neriplayer.platform.customsource.resolvePartnerSongUrls
import moe.ouom.neriplayer.data.model.music.partnerPlatform
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

internal fun customPlatformKey(song: SongItem): String? = song.partnerPlatform()?.lxKey

internal class CustomPlatformPlayback(
    private val repositories: () -> PlayerRepositoryDependencies,
    private val quality: () -> String,
    private val events: PlaybackUrlEventsPort
) {
    internal suspend fun resolveCustomPlatformAudio(
        song: SongItem,
        suppressError: Boolean,
        sideEffects: RefreshResolverSideEffects,
        forceRefresh: Boolean = false,
        rejectedUrls: Set<String> = emptySet()
    ): SongUrlResult {
        val sources = repositories()
        val requestedQuality = quality()
        val urls = resolvePartnerSongUrls(
            song, requestedQuality, sources.customSourceManager, sources.qqMusicApi, sources.kugouApi,
            sources.kuwoApi, forceRefresh, rejectedUrls
        )
        if (urls.isNotEmpty()) {
            val candidates = urls.map { customAudioResult(song, it, requestedQuality) }
            return candidates.first().copy(fallbackCandidates = candidates.drop(1).map { it.playbackCandidates().first() })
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
    forceRefresh: Boolean,
    rejectedUrls: Set<String> = emptySet()
): SongUrlResult.Success? {
    manager ?: return null
    return try {
        val url = manager.resolveNeteaseUrl(song, quality, forceRefresh, rejectedUrls)?.takeUnless { it in rejectedUrls }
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
    forceRefresh: Boolean = false,
    rejectedUrls: Set<String> = emptySet()
): SongUrlResult.Success? {
    manager ?: return null
    return try {
        val url = manager.resolveNeteaseViaOtherPlatforms(song, quality, forceRefresh, rejectedUrls)?.takeUnless { it in rejectedUrls }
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
