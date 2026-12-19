@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.datasource

import androidx.media3.common.C
import androidx.media3.datasource.HttpDataSource
import org.junit.Assert.*
import org.junit.Test

class MusicResponseDataSourceTest {
    private val uri = mockHttpUri("https://cdn.test/song.mp3")
    private fun spec(key: String = "custom-source-abc", position: Long = 0) =
        httpGet(uri, position).buildUpon().setKey(key).build()

    @Test fun `200 errors disguised as audio fail before any bytes can enter the cache`() {
        for (body in listOf("\uFEFF  <!doctype html><html>oops", "{\"code\":403}", "<Error>denied</Error>", "")) {
            val server = ScriptedHttpServer {
                ScriptedHttpResponse(headers = mapOf("Content-Type" to listOf("audio/mpeg")), body = body.toByteArray())
            }
            val source = MusicResponseDataSource(server.createDataSource())
            assertThrows(HttpDataSource.InvalidContentTypeException::class.java) { source.open(spec()) }
            assertEquals(1, server.requests.size)
            assertEquals(1, server.connections.single().closeCount)
        }
    }

    @Test fun `valid prefixes are replayed exactly once including tiny reads and unknown lengths`() {
        for (header in listOf("fLaC", "ID3", "OggS", "RIFF", "\u0000\u0000\u0000 ftyp", "#EXTM3U")) {
            val bytes = header.toByteArray() + ByteArray(177) { it.toByte() }
            val server = ScriptedHttpServer {
                ScriptedHttpResponse(headers = mapOf("content-type" to listOf("text/html; charset=utf-8")),
                    body = bytes, openLength = C.LENGTH_UNSET.toLong())
            }
            val source = MusicResponseDataSource(server.createDataSource())
            assertEquals(-1L, source.open(spec("netease-1-standard")))
            assertArrayEquals(bytes, source.readToEnd(3))
            assertEquals(1, server.requests.size)
            source.close()
        }
    }

    @Test fun `range seek and unrelated manifests do not get interpreted as the start of audio`() {
        val bytes = "{data inside a range}".toByteArray()
        val server = ScriptedHttpServer { ScriptedHttpResponse(body = bytes) }
        for (request in listOf(spec(position = 500), spec("ytmusic-1"), spec("bili-1"), httpGet(uri))) {
            val source = MusicResponseDataSource(server.createDataSource())
            source.open(request)
            assertArrayEquals(bytes, source.readToEnd())
            source.close()
        }
    }

    @Test fun `a response with JSON mime and a non-JSON error message is rejected for a partner track`() {
        val server = ScriptedHttpServer { ScriptedHttpResponse(body = "error".toByteArray(),
            headers = mapOf("Content-Type" to listOf("application/problem+json; charset=utf-8"))) }
        val source = MusicResponseDataSource(server.createDataSource())
        assertThrows(HttpDataSource.InvalidContentTypeException::class.java) { source.open(spec("kuwo-abc-exhigh")) }
    }
}
