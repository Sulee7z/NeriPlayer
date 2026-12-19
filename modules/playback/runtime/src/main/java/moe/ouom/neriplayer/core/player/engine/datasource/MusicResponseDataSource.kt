@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine.datasource

import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger

/** Inspect the actual GET, before CacheDataSource writes any bytes. No separate probe or HEAD. */
internal class MusicResponseDataSource(private val upstream: HttpDataSource) : HttpDataSource by upstream {
    private val prefix = ByteArray(64)
    private var offset = 0
    private var count = 0

    override fun open(dataSpec: DataSpec): Long {
        offset = 0
        count = 0
        val length = upstream.open(dataSpec)
        val key = dataSpec.key.orEmpty()
        if (dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET || dataSpec.position != 0L ||
            upstream.responseCode == 416 || MUSIC_KEYS.none { key.startsWith(it) }) return length
        try {
            val limit = minOf(prefix.size.toLong(), length.takeIf { it >= 0 } ?: Long.MAX_VALUE,
                dataSpec.length.takeIf { it >= 0 } ?: Long.MAX_VALUE).toInt()
            while (count < limit) {
                val read = upstream.read(prefix, count, limit - count)
                if (read == C.RESULT_END_OF_INPUT) break
                if (read <= 0) throw IOException("No progress reading media prefix")
                count += read
            }
            val type = upstream.responseHeaders.entries.firstOrNull { it.key.equals("Content-Type", true) }
                ?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val invalid = mediaResponseError(type, prefix, count)
            if (invalid != null) {
                NPLogger.w("NERI-PlaybackHttp", "Rejected music response: host=${dataSpec.uri.host}, status=${upstream.responseCode}, kind=$invalid")
                throw HttpDataSource.InvalidContentTypeException(invalid, dataSpec)
            }
            return length
        } catch (error: IOException) {
            count = 0
            runCatching { upstream.close() }
            throw error
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (this.offset == count) return upstream.read(buffer, offset, length)
        val size = minOf(length, count - this.offset)
        prefix.copyInto(buffer, offset, this.offset, this.offset + size)
        this.offset += size
        return size
    }

    override fun close() {
        offset = 0
        count = 0
        upstream.close()
    }

    private companion object {
        val MUSIC_KEYS = listOf("custom-source-", "netease-", "qq-", "kugou-", "kuwo-")
    }
}

// Prefer real media signatures over unreliable CDN MIME labels. Unknown binary formats go to Media3.
internal fun mediaResponseError(type: String, bytes: ByteArray, count: Int): String? {
    if (count == 0) return "empty response"
    val text = String(bytes, 0, count, Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
    if (text.startsWith("ID3") || text.startsWith("fLaC") || text.startsWith("OggS") ||
        text.startsWith("RIFF") || text.startsWith("#EXTM3U") || bytes[0] == 0xff.toByte() ||
        (count >= 8 && String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp")) return null
    return when {
        text.startsWith("<html", true) || text.startsWith("<!doctype", true) ||
            text.startsWith("<head", true) || text.startsWith("<body", true) -> "text/html"
        text.startsWith("<?xml", true) || text.startsWith("<Error", true) -> "application/xml"
        text.startsWith("{") || text.startsWith("[{") || text.startsWith("[\"") -> "application/json"
        type in setOf("text/html", "application/json", "application/xml", "text/xml", "application/xhtml+xml") ||
            type.endsWith("+json") || type.startsWith("image/") -> type
        else -> null
    }
}
