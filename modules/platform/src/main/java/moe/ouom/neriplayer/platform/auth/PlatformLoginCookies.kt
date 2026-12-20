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

    private fun decode(value: String) = runCatching {
        URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(value)

    private fun Map<String, String>.accountId(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
        get(key)?.trim()?.toLongOrNull()?.takeIf { it > 0L }?.toString()
    }

    private fun Map<String, String>.ticket(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
        get(key)?.trim()?.takeIf { it.isNotEmpty() && it != "0" && it != "null" && it != "undefined" &&
            it.all { ch -> ch.code in 33..126 && ch != ';' } }
    }

    fun kugou(cookies: Map<String, String>): Map<String, String> = sanitizePlatformCookies(cookies).toMutableMap().apply {
        // WebView and pasted cookies can encode the whole KuGoo value or only its subvalues.
        val raw = (get("KuGoo") ?: get("Kugou") ?: get("kugou")).orEmpty().removeSurrounding("\"")
        val compound = if ('=' !in raw || ('&' !in raw && raw.contains("%26", ignoreCase = true) &&
                raw.contains("%3D", ignoreCase = true))) decode(raw) else raw
        val parts = compound.split('&').filter { '=' in it }.associate {
            it.substringBefore('=').trim() to decode(it.substringAfter('='))
        }
        val webId = parts.accountId("KugooID", "kugouID", "userid", "uid")
        val webToken = parts.ticket("t", "token", "t1")
        val id = accountId("userid", "UserId", "KugooID", "kugouID")
        val token = ticket("token", "Token", "t", "T", "t1")
        // A partial new login must not be combined with a different saved account.
        if (webId != null && webToken != null) {
            put("userid", webId)
            put("token", webToken)
        } else if (webId != null && id != null && id != webId) {
            // Remain incomplete even after another normalization pass when the repository reopens.
            listOf("userid", "UserId", "KugooID", "kugouID", "token", "Token", "t", "T", "t1").forEach(::remove)
        } else {
            (webId ?: id)?.let { put("userid", it) }
            (token ?: webToken)?.let { put("token", it) }
        }
    }

    fun hasKugou(cookies: Map<String, String>): Boolean {
        val normalized = kugou(cookies)
        return normalized.accountId("userid") != null && normalized.ticket("token") != null
    }

    fun kuwo(cookies: Map<String, String>): Map<String, String> = sanitizePlatformCookies(cookies).toMutableMap().apply {
        accountId("userid", "uid", "kw_uid")?.let { put("userid", it) }
        if (ticket("sid", "websid") == null) ticket("kw_sid")?.let { put("sid", it) }
    }

    internal fun kuwoSessionId(cookies: Map<String, String>): String? =
        listOf("sid", "websid", "kw_sid").firstNotNullOfOrNull { key ->
            cookies.ticket(key)?.substringBefore('_')?.takeUnless { it.isBlank() || it == "0" }
        }

    fun hasKuwo(cookies: Map<String, String>): Boolean = kuwo(cookies).let {
        it.accountId("userid") != null && kuwoSessionId(it) != null
    }
}

/** Android's HTTP client rejects non-ASCII header values (some websites set raw display names). */
internal fun Map<String, String>.platformCookieHeader() = entries.asSequence()
    .filter { (_, value) -> value.all { it.code in 32..126 && it != ';' } }
    .joinToString("; ") { "${it.key}=${it.value}" }
