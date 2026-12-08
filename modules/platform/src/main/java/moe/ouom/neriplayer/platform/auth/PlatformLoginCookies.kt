package moe.ouom.neriplayer.platform.auth

import java.net.URLDecoder

/** Website login cookies and their API aliases. CSRF and visitor cookies alone are not account credentials. */
object PlatformLoginCookies {
    fun qq(cookies: Map<String, String>): Map<String, String> = sanitizePlatformCookies(cookies).toMutableMap().apply {
        if (get("uin").isNullOrBlank()) {
            (get("wxuin") ?: get("p_uin"))?.let { put("uin", it) }
        }
    }

    fun hasQq(cookies: Map<String, String>): Boolean {
        val normalized = qq(cookies)
        return !normalized["uin"].isNullOrBlank() &&
            listOf("qm_keyst", "qqmusic_key", "wxrefresh_token").any { !normalized[it].isNullOrBlank() }
    }

    fun kugou(cookies: Map<String, String>): Map<String, String> = sanitizePlatformCookies(cookies).toMutableMap().apply {
        // The official KgUser SDK reads these subkeys from the single KuGoo cookie.
        get("KuGoo")?.split('&')?.forEach { pair ->
            val parts = pair.split('=', limit = 2)
            if (parts.size == 2) {
                val value = runCatching { URLDecoder.decode(parts[1].replace("+", "%2B"), "UTF-8") }.getOrDefault(parts[1])
                when (parts[0]) {
                    "KugooID" -> put("userid", value)
                    "t" -> put("token", value)
                }
            }
        }
        if (get("userid").isNullOrBlank()) get("KugooID")?.let { put("userid", it) }
    }

    fun hasKugou(cookies: Map<String, String>): Boolean {
        val normalized = kugou(cookies)
        return normalized["userid"]?.toLongOrNull()?.let { it > 0L } == true &&
            listOf("token", "t", "t1").any { !normalized[it].isNullOrBlank() }
    }

    fun hasKuwo(cookies: Map<String, String>): Boolean =
        cookies["userid"]?.toLongOrNull()?.let { it > 0L } == true &&
            listOf("sid", "websid").any { !cookies[it].isNullOrBlank() }
}
