package moe.ouom.neriplayer.platform.customsource

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CustomSourceRequestsTest {
    @Test fun `fallback skips the original platform and only searches enabled capabilities`() {
        val active = CustomAudioSource("source", "Demo", "1", "", "", "cs_demo.js",
            mapOf("kg" to listOf("128k"), "tx" to listOf("flac"), "wy" to listOf("320k")), enabled = true)
        val disabled = active.copy(enabled = false, supportedSources = mapOf("kw" to listOf("128k")))
        assertEquals(listOf("tx", "wy"), alternateLxPlatforms("kg", listOf(active, disabled), true))
        assertEquals(listOf("kg"), alternateLxPlatforms("tx", listOf(active), false))
        assertEquals(listOf("kg", "tx"), alternateLxPlatforms("wy", listOf(active), true))
    }

    @Test fun `a failed catalog lookup cannot discard other platform matches`() = runTest {
        val matches = searchCustomSourcePlatforms(listOf("wy", "tx"), 500) {
            if (it == "wy") throw java.io.IOException("unavailable")
            PlatformMatch("tx-mid")
        }
        assertEquals(listOf(null, "tx-mid"), matches.map { it.second?.songmid })
    }

    @Test fun `a timed out platform preserves successful matches in LX candidate order`() = runTest {
        val result = searchCustomSourcePlatforms(listOf("kw", "kg", "tx"), 100) { platform ->
            if (platform == "kg") awaitCancellation() else PlatformMatch("$platform-id")
        }
        assertEquals(listOf("kw-id", null, "tx-id"), result.map { it.second?.songmid })
        assertEquals(listOf("kw", "kg", "tx"), result.map { it.first })
    }

    @Test fun `cancelled prefetch lets playback resolve again`() = runTest {
        val requests = CustomSourceRequests()
        val started = CompletableDeferred<Unit>()
        val prefetch = async {
            requests.resolve("song") { started.complete(Unit); awaitCancellation() }
        }
        started.await()
        val playback = async { requests.resolve("song") { "https://example.test/song.mp3" } }
        runCurrent()
        prefetch.cancelAndJoin()
        assertEquals("https://example.test/song.mp3", playback.await())
    }

    @Test fun `concurrent playback and prefetch share one resolution`() = runTest {
        val requests = CustomSourceRequests()
        val response = CompletableDeferred<String>()
        var count = 0
        val first = async { requests.resolve("song") { count++; response.await() } }
        val second = async { requests.resolve("song") { error("duplicate request") } }
        runCurrent()
        response.complete("https://example.test/shared.mp3")
        assertEquals(first.await(), second.await())
        assertEquals(1, count)
    }
}
