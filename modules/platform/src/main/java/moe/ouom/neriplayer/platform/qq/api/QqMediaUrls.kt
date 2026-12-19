package moe.ouom.neriplayer.platform.qq.api

import moe.ouom.neriplayer.platform.stream.mediaUrl
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** Multiple file names can have independent results, and each relative path can have several CDNs. */
internal fun parseQqMediaUrls(root: JSONObject, songMid: String): List<String> {
    val envelope = root.optJSONObject("req_1") ?: return emptyList()
    if (root.optInt("code", 0) != 0 || envelope.optInt("code", 0) != 0) return emptyList()
    val data = envelope.optJSONObject("data") ?: return emptyList()
    val items = data.optJSONArray("midurlinfo") ?: return emptyList()
    val sip = data.optJSONArray("sip")
    val bases = (0 until (sip?.length() ?: 0)).mapNotNull { i ->
        mediaUrl(sip?.opt(i))?.trimEnd('/')?.plus("/")?.toHttpUrlOrNull()?.asQqCdn()
    }.distinct().take(4)
    val candidates = linkedSetOf<String>()
    for (i in 0 until items.length()) {
        val item = items.optJSONObject(i) ?: continue
        if (item.optInt("result", 0) != 0 || item.optInt("code", 0) != 0) continue
        val mid = (item.opt("songmid") as? String)?.trim().orEmpty()
        if (mid.isNotEmpty() && mid != songMid) continue
        for (field in listOf("purl", "wifiurl")) {
            val path = (item.opt(field) as? String)?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: continue
            if (path.any { it.isWhitespace() || it.isISOControl() } || '\\' in path) continue
            val absolute = mediaUrl(path)?.toHttpUrlOrNull()
            if (absolute != null) {
                absolute.asQqCdn()?.let { candidates += it.toString() }
            } else if (':' !in path.substringBefore('?') && !path.startsWith("//")) {
                for (base in bases) base.resolve(path)?.asQqCdn()?.let { candidates += it.toString() }
            }
        }
        if (candidates.size >= 6) break
    }
    return candidates.take(6)
}

private fun HttpUrl.asQqCdn(): HttpUrl? {
    if (username.isNotEmpty() || password.isNotEmpty() || port != HttpUrl.defaultPort(scheme)) return null
    if (!host.endsWith(".qq.com") && !host.endsWith(".qqmusic.com")) return null
    return newBuilder().scheme("https").port(443).build()
}
