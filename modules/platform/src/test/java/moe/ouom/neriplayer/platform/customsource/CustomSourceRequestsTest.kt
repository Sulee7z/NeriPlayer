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
