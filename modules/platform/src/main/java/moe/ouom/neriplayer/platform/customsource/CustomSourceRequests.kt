package moe.ouom.neriplayer.platform.customsource

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** A cancelled prefetch must let a foreground waiter take ownership of resolution. */
internal class CustomSourceRequests {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<String?>>()

    suspend fun resolve(key: String, load: suspend () -> String?): String? {
        while (true) {
            currentCoroutineContext().ensureActive()
            val request = CompletableDeferred<String?>()
            val existing = pending.putIfAbsent(key, request)
            if (existing != null) {
                try {
                    return existing.await()
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    pending.remove(key, existing)
                    continue
                }
            }
            return try {
                load().also { request.complete(it) }
            } catch (cancelled: CancellationException) {
                request.cancel()
                throw cancelled
            } catch (error: Throwable) {
                request.completeExceptionally(error)
                throw error
            } finally {
                pending.remove(key, request)
            }
        }
    }
}

/** A slow search must not erase the matches already returned by other platforms. */
internal suspend fun searchCustomSourcePlatforms(
    platforms: List<String>,
    timeoutMs: Long,
    search: suspend (String) -> PlatformMatch?
): List<Pair<String, PlatformMatch?>> = coroutineScope {
    platforms.map { platform ->
        async {
            val match = try {
                withTimeoutOrNull(timeoutMs) { search(platform) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            platform to match
        }
    }.awaitAll()
}

internal fun alternateLxPlatforms(
    original: String, sources: List<CustomAudioSource>, canMatchNetease: Boolean
): List<String> = listOf("kw", "kg", "tx", "wy", "mg").filter { platform ->
    platform != original && (platform != "wy" || canMatchNetease) && sources.any { source ->
        source.enabled && (source.supportedSources[platform]?.isNotEmpty() == true ||
            (platform != "wy" && source.supportedSources.isEmpty()))
    }
}
