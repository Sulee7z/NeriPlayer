package moe.ouom.neriplayer.core.player.download.source

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.customsource.CustomSourceManager
import moe.ouom.neriplayer.platform.customsource.CustomSourceRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.mockito.stubbing.Answer
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class CustomDownloadSourceTest {
    private var previousHosts: DownloadHostBindings? = null
    private val calls = mutableListOf<String>()
    private val priority = MutableStateFlow(true)
    private var customUrl: String? = "https://custom.example/song.flac"
    private var official = OFFICIAL
    private val song = SongItem(1L, "Song", "Artist", "Album", 2L, 180000L, null)

    @Before fun install() {
        val repository = mock(CustomSourceRepository::class.java)
        `when`(repository.priorityMode).thenReturn(priority)
        val manager = mock(CustomSourceManager::class.java, Answer<Any?> { invocation ->
            when (invocation.method.name) {
                "getRepository" -> repository
                "resolveSongByPlatform" -> {
                    calls += "${invocation.getArgument<String>(1)}:${invocation.getArgument<String>(2)}"
                    assertEquals(true, invocation.getArgument<Boolean>(6))
                    null
                }
                "resolveOtherPlatforms" -> {
                    calls += "other:${invocation.getArgument<String>(1)}"
                    assertEquals(true, invocation.getArgument<Boolean>(3))
                    customUrl
                }
                "resolveNeteaseUrl" -> { calls += "wy"; assertEquals(true, invocation.getArgument<Boolean>(2)); null }
                "resolveNeteaseViaOtherPlatforms" -> {
                    calls += "other"
                    assertEquals(true, invocation.getArgument<Boolean>(2))
                    customUrl
                }
                else -> RETURNS_DEFAULTS.answer(invocation)
            }
        })
        val client = mock(NeteaseClient::class.java, Answer<Any?> { invocation ->
            if (invocation.method.name in listOf("getSongDownloadUrl", "getSongUrl")) {
                calls += "official"
                official
            } else RETURNS_DEFAULTS.answer(invocation)
        })
        val sources = mock(DownloadSourceServices::class.java)
        `when`(sources.customSourceManager).thenReturn(manager)
        `when`(sources.neteaseClient).thenReturn(client)
        previousHosts = DownloadHosts.replaceForTest(DownloadHostBindings(
            mock(DownloadEnvironment::class.java), sources, mock(DownloadLyricServices::class.java),
            mock(DownloadCredentials::class.java), mock(DownloadedPlaybackHost::class.java)))
    }

    @After fun restore() { DownloadHosts.replaceForTest(previousHosts) }

    @Test fun `partner downloads use original native id then resolve other declared platforms`() = runTest {
        for ((channel, platform) in listOf("qq" to "tx", "kg" to "kg", "kuwo" to "kw")) {
            calls.clear()
            val track = song.copy(channelId = channel, audioId = if (channel == "kuwo") "MUSIC_42" else "42")
            assertEquals(customUrl, AudioDownloadSourceResolver.resolveCustom(track, "exhigh")?.url)
            assertEquals(listOf("$platform:42", "other:$platform"), calls)
        }
    }

    @Test fun `download priority uses other script platforms before official`() = runTest {
        assertEquals(customUrl, AudioDownloadSourceResolver.resolveNeteaseWithCustom(song, "exhigh")?.url)
        assertEquals(listOf("wy", "other"), calls)
    }

    @Test fun `partner retry never selects a rejected media address`() = runTest {
        val track = song.copy(channelId = "kw", audioId = "123")
        val first = requireNotNull(AudioDownloadSourceResolver.resolveCustom(track, "standard"))
        assertNull(AudioDownloadSourceResolver.resolveCustom(track, "standard", setOf(first.url)))
        customUrl = "https://backup.example/123.mp3"
        assertEquals(customUrl, AudioDownloadSourceResolver.resolveCustom(track, "standard", setOf(first.url))?.url)
    }

    @Test fun `download fallback preserves official success`() = runTest {
        priority.value = false
        assertEquals("https://official.example/song.mp3",
            AudioDownloadSourceResolver.resolveNeteaseWithCustom(song, "exhigh")?.url)
        assertEquals(listOf("official"), calls)
    }

    @Test fun `download refusal resolves through another script platform`() = runTest {
        priority.value = false
        official = """{"code":200,"data":[{"id":1,"url":null,"code":404}]}"""
        assertEquals(customUrl, AudioDownloadSourceResolver.resolveNeteaseWithCustom(song, "standard")?.url)
        assertEquals(listOf("wy", "other"), calls.takeLast(2))
    }

    @Test fun `download priority failure does not run the same script twice`() = runTest {
        customUrl = null
        official = """{"code":200,"data":[{"id":1,"url":null,"code":404}]}"""
        val result = runCatching { AudioDownloadSourceResolver.resolveNeteaseWithCustom(song, "standard") }
        assertTrue(result.exceptionOrNull() is DownloadSourceUnavailableException)
        assertEquals(1, calls.count { it == "wy" })
        assertEquals(1, calls.count { it == "other" })
    }

    private companion object {
        const val OFFICIAL = """{"code":200,"data":[{"id":1,"url":"https://official.example/song.mp3","code":200,"time":180000,"size":7000000,"br":320000}]}"""
    }
}
