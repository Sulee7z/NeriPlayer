package moe.ouom.neriplayer.platform.netease.api.client

import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseCrypto
import okhttp3.FormBody
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlin.random.Random

private const val PERSONALIZED_ACCOUNT_TTL_MS = 60_000L
private const val PERSONALIZED_APP_VERSION = "9.4.32"
private const val PERSONALIZED_ANDROID_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/124.0.0.0 Mobile Safari/537.36 NeteaseMusic/$PERSONALIZED_APP_VERSION"

private const val PERSONALIZED_WEB_USER_AGENT =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36 Edg/124.0.0.0"

/** CirrusMusic: daily songs/FM use WEAPI with saved account cookies and a browser profile.
 * A 200 recommendation response alone does not prove login: NetEase also returns guest songs.
 */
internal class NeteasePersonalizedRequests(
    private val cookies: () -> Map<String, String>,
    private val isCurrentSession: () -> Boolean,
    private val execute: (Request) -> String,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val encryptWeapi: (Map<String, Any>) -> Map<String, String> = NeteaseCrypto::weApiEncrypt
) {
    private val accountLock = Any()
    private val fallbackDeviceId = UUID.randomUUID().toString().replace("-", "")
    private var verifiedTicket: String? = null
    private var verifiedAtMs = Long.MIN_VALUE

    fun request(path: String, params: Map<String, Any>): String {
        checkCurrentSession()
        // The saved login is authoritative. A runtime CookieJar must not replace its ticket.
        val snapshot = cookies().toMap()
        val ticket = snapshot["MUSIC_U"]?.takeIf(String::isNotBlank)
            ?: throw NeteaseApiException(301, "请先登录网易云音乐")
        synchronized(accountLock) {
            checkCurrentSession()
            val age = elapsedMs() - verifiedAtMs
            if (verifiedTicket != ticket || age < 0L || age >= PERSONALIZED_ACCOUNT_TTL_MS) {
                verifiedTicket = null
                val account = checkedJson(execute(buildRequest("/api/w/nuser/account/get", emptyMap(), snapshot)))
                checkCurrentSession()
                val accountId = account.optJSONObject("account")?.optLong("id", 0L) ?: 0L
                val profileId = account.optJSONObject("profile")?.optLong("userId", 0L) ?: 0L
                if (accountId <= 0L || profileId <= 0L || accountId != profileId) {
                    throw NeteaseApiException(301, "网易云登录已失效，请重新登录")
                }
                verifiedTicket = ticket
                verifiedAtMs = elapsedMs()
            }
        }
        checkCurrentSession()
        val raw = execute(buildRequest(path, params, snapshot))
        checkCurrentSession()
        try {
            checkedJson(raw)
        } catch (error: NeteaseApiException) {
            if (error.code == 301 || error.code == 401 || error.code == 50000005) {
                synchronized(accountLock) { verifiedTicket = null }
            }
            throw error
        }
        return raw
    }

    private fun checkCurrentSession() {
        if (!isCurrentSession()) throw CancellationException("NetEase account changed")
    }

    private fun buildRequest(path: String, params: Map<String, Any>, snapshot: Map<String, String>): Request {
        require(path.startsWith("/api/"))
        // Radar still uses its native playlist endpoint. Do not change daily/FM to that profile.
        if (path == "/api/v6/playlist/detail") return buildEapiRequest(path, params, snapshot)
        val csrf = snapshot["__csrf"].orEmpty()
        val encrypted = encryptWeapi(params + mapOf("e_r" to false, "csrf_token" to csrf))
        val requestCookies = snapshot.filterKeys { it != "MUSIC_A" }.toMutableMap().apply {
            putIfAbsent("deviceId", fallbackDeviceId)
        }
        return Request.Builder()
            .url(("https://music.163.com/weapi/" + path.removePrefix("/api/")).toHttpUrl()
                .newBuilder().setQueryParameter("csrf_token", csrf).build())
            .header("User-Agent", PERSONALIZED_WEB_USER_AGENT)
            .header("Referer", "https://music.163.com/")
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache, no-store, max-age=0")
            // Cookie values from the login response are already wire values (may contain %2F).
            .header("Cookie", requestCookies.entries.joinToString("; ") { (name, value) -> "$name=$value" })
            .post(FormBody.Builder().apply { encrypted.forEach { (name, value) -> add(name, value) } }.build())
            .build()
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun buildEapiRequest(path: String, params: Map<String, Any>, snapshot: Map<String, String>): Request {
        val now = System.currentTimeMillis()
        val header = linkedMapOf(
            "os" to "android",
            "appver" to PERSONALIZED_APP_VERSION,
            "osver" to "14",
            "versioncode" to "6006066",
            "channel" to "netease",
            "mobilename" to "",
            "resolution" to "2268x1080",
            "deviceId" to snapshot["deviceId"]?.takeIf(String::isNotBlank).orEmpty().ifBlank { fallbackDeviceId },
            "buildver" to (now / 1000L).toString(),
            "requestId" to "${now}_${Random.nextInt(10_000).toString().padStart(4, '0')}",
            "__csrf" to snapshot["__csrf"].orEmpty(),
            "MUSIC_U" to snapshot.getValue("MUSIC_U")
        )
        snapshot["NMTID"]?.takeIf(String::isNotBlank)?.let { header["NMTID"] = it }
        val payload = params + mapOf("header" to header, "e_r" to false)
        val encrypted = NeteaseCrypto.eApiEncrypt(path, payload)
        return Request.Builder()
            .url("https://interfacepc.music.163.com/eapi/" + path.removePrefix("/api/"))
            .header("User-Agent", PERSONALIZED_ANDROID_USER_AGENT)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache, no-store, max-age=0")
            .header("Cookie", header.entries.joinToString("; ") { (name, value) -> "$name=${encode(value)}" })
            .post(FormBody.Builder().apply { encrypted.forEach { (name, value) -> add(name, value) } }.build())
            .build()
    }

    private fun checkedJson(raw: String): JSONObject {
        val root = try { JSONObject(raw) } catch (_: Exception) {
            throw IOException("网易云个人推荐返回了无效响应")
        }
        neteaseApiFailureOrNull(root)?.let { throw it }
        if (root.optInt("code", -1) != 200) throw IOException("网易云个人推荐响应缺少状态码")
        return root
    }
}
