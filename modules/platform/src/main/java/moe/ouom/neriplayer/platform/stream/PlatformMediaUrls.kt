package moe.ouom.neriplayer.platform.stream

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

internal fun mediaUrl(raw: Any?): String? {
    val text = (raw as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val value = if (text.startsWith("//")) "https:$text" else text
    if (value.any { it.isWhitespace() || it.isISOControl() } ||
        !(value.startsWith("https://", true) || value.startsWith("http://", true))) return null
    val parsed = value.toHttpUrlOrNull() ?: return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
    return value
}

internal fun JSONObject.mediaUrls(vararg fields: String): List<String> = buildList {
    for (field in fields) {
        val value = opt(field)
        if (value is JSONArray) {
            for (i in 0 until minOf(12, value.length())) mediaUrl(value.opt(i))?.let(::add)
        } else mediaUrl(value)?.let(::add)
    }
}.distinct()

/** Only cache nonempty results for the account which requested them. */
internal class PlatformMediaCache(private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private data class Entry(val urls: List<String>, val loadedAt: Long)
    private var session: Map<String, String> = emptyMap()
    private val entries = LinkedHashMap<String, Entry>()

    suspend fun get(
        key: String,
        forceRefresh: Boolean,
        cookies: () -> Map<String, String>,
        load: suspend (Map<String, String>) -> List<String>
    ): List<String> {
        val snapshot = cookies().toMap()
        synchronized(entries) {
            if (session != snapshot) {
                entries.clear()
                session = snapshot
            }
            val entry = entries[key]
            if (!forceRefresh && entry != null && nowMs() - entry.loadedAt in 0L until 600_000L) return entry.urls
            entries.remove(key)
        }
        val urls = load(snapshot)
        if (cookies() != snapshot) return emptyList()
        synchronized(entries) {
            if (session == snapshot && urls.isNotEmpty()) {
                if (entries.size >= 256) entries.remove(entries.keys.first())
                entries[key] = Entry(urls, nowMs())
            }
        }
        return urls
    }
}
