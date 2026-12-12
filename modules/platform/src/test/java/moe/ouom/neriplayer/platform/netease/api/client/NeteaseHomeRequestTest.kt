package moe.ouom.neriplayer.platform.netease.api.client

import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.URLDecoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseCrypto

class NeteaseHomeRequestTest {
    @Test fun `daily songs use verified client identity without replacing today's batch`() {
        val requests = mutableListOf<Request>()
        val client = client(requests)
        assertEquals(SONGS, client.getDailyRecommendedSongs())
        assertEquals(listOf("/weapi/w/nuser/account/get", "/weapi/v3/discovery/recommend/songs"), requests.map { it.url.encodedPath })
        requests.forEach(::assertMatchingIdentity)
    }

    @Test fun `daily replacement uses the same authenticated web endpoint`() {
        val requests = mutableListOf<Request>()
        val client = client(requests)
        client.getDailyRecommendedSongs(afresh = true)
        assertEquals("/weapi/v3/discovery/recommend/songs", requests.last().url.encodedPath)
        assertMatchingIdentity(requests.last())
    }

    @Test fun `FM follows CirrusMusic web protocol and reads one server batch`() {
        val requests = mutableListOf<Request>()
        val client = client(requests)
        client.getPersonalFmSongs()
        assertEquals(2, requests.size)
        assertEquals("/weapi/v1/radio/get", requests.last().url.encodedPath)
        assertMatchingIdentity(requests.last())
    }

    @Test fun `private radar uses the same verified account and bypasses public playlist responses`() {
        val requests = mutableListOf<Request>()
        val client = client(requests)
        client.getDailyRecommendedSongs()
        client.getPersonalFmSongs()
        client.getPersonalRadarSongs(3_136_952_023L)
        client.getDailyRecommendedPlaylists()
        assertEquals(1, requests.count { it.url.encodedPath == "/weapi/w/nuser/account/get" })
        val radar = requests.single { it.url.encodedPath == "/eapi/v6/playlist/detail" }
        assertEquals("3136952023", decrypt(radar).getString("id"))
        requests.forEach(::assertMatchingIdentity)
    }

    @Test fun `200 with null account rejects guest recommendations before fetching songs`() {
        val requests = mutableListOf<Request>()
        val client = client(requests, """{"code":200,"account":null,"profile":null}""")
        val error = assertThrows(NeteaseApiException::class.java) { client.getDailyRecommendedSongs() }
        assertEquals(301, error.code)
        assertEquals(listOf("/weapi/w/nuser/account/get"), requests.map { it.url.encodedPath })
    }

    @Test fun `mismatched account and profile cannot be accepted as a verified login`() {
        val client = client(mutableListOf(), """{"code":200,"account":{"id":12},"profile":{"userId":13}}""")
        assertEquals(301, assertThrows(NeteaseApiException::class.java) { client.getPersonalFmSongs() }.code)
    }

    @Test fun `missing login never requests the guest feed`() {
        val requests = mutableListOf<Request>()
        val client = client(requests)
        client.logout()
        assertEquals(301, assertThrows(NeteaseApiException::class.java) { client.getDailyRecommendedSongs() }.code)
        assertTrue(requests.isEmpty())
    }

    @Test fun `personalized transport cannot replace its explicit cookie with runtime cookies`() {
        val session = NeteaseRequestSession(mapOf("MUSIC_U" to "saved-login"))
        assertSame(CookieJar.NO_COOKIES, session.personalizedHttpClient.cookieJar)
        assertFalse(session.personalizedHttpClient.followRedirects)
        assertFalse(session.personalizedHttpClient.followSslRedirects)
    }

    @Test fun `account changing while login verification runs discards the response`() {
        var current = true
        var count = 0
        val reader = NeteasePersonalizedRequests(
            cookies = { mapOf("MUSIC_U" to "account-a") },
            isCurrentSession = { current },
            execute = { count++; current = false; ACCOUNT }
        )
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            reader.request("/api/v1/radio/get", emptyMap())
        }
        assertEquals(1, count)
    }

    @Test fun `account changing while songs load cannot publish an earlier account's recommendations`() {
        var current = true
        val reader = NeteasePersonalizedRequests(
            cookies = { mapOf("MUSIC_U" to "account-a") },
            isCurrentSession = { current },
            execute = { request ->
                if (request.url.encodedPath == "/weapi/w/nuser/account/get") ACCOUNT
                else { current = false; SONGS }
            }
        )
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            reader.request("/api/v1/radio/get", emptyMap())
        }
    }

    @Test fun `rejected recommendation invalidates the previously verified identity`() {
        var checks = 0
        var valid = true
        val reader = NeteasePersonalizedRequests(
            cookies = { mapOf("MUSIC_U" to "saved-login") },
            isCurrentSession = { true },
            execute = { request ->
                if (request.url.encodedPath == "/weapi/w/nuser/account/get") {
                    checks++
                    if (valid) ACCOUNT else """{"code":200,"account":null,"profile":null}"""
                } else """{"code":301}"""
            }
        )
        assertThrows(NeteaseApiException::class.java) { reader.request("/api/v1/radio/get", emptyMap()) }
        valid = false
        assertThrows(NeteaseApiException::class.java) { reader.request("/api/v1/radio/get", emptyMap()) }
        assertEquals(2, checks)
    }

    @Test fun `verified login expires and cannot keep serving songs after session expiry`() {
        var now = 0L
        var account = ACCOUNT
        var songRequests = 0
        val reader = NeteasePersonalizedRequests(
            cookies = { mapOf("MUSIC_U" to "saved-login") },
            isCurrentSession = { true },
            elapsedMs = { now },
            execute = { request ->
                if (request.url.encodedPath == "/weapi/w/nuser/account/get") account
                else { songRequests++; SONGS }
            }
        )
        reader.request("/api/v1/radio/get", emptyMap())
        account = """{"code":200,"account":null,"profile":null}"""
        now = 60_000L
        assertEquals(301, assertThrows(NeteaseApiException::class.java) {
            reader.request("/api/v1/radio/get", emptyMap())
        }.code)
        assertEquals(1, songRequests)
    }

    @Test fun `failed account verification is not cached even for the same ticket`() {
        var checks = 0
        var valid = false
        val reader = NeteasePersonalizedRequests(
            cookies = { mapOf("MUSIC_U" to "saved-login") },
            isCurrentSession = { true },
            execute = { request ->
                if (request.url.encodedPath == "/weapi/w/nuser/account/get") {
                    checks++
                    if (valid) ACCOUNT else """{"code":200,"account":null,"profile":null}"""
                } else SONGS
            }
        )
        assertThrows(NeteaseApiException::class.java) { reader.request("/api/v1/radio/get", emptyMap()) }
        valid = true
        assertEquals(SONGS, reader.request("/api/v1/radio/get", emptyMap()))
        assertEquals(2, checks)
    }

    @Test fun `parallel recommendation sections share one successful account verification`() {
        val checks = AtomicInteger()
        val recommendations = AtomicInteger()
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        val reader = NeteasePersonalizedRequests(
            cookies = { mapOf("MUSIC_U" to "saved-login") },
            isCurrentSession = { true },
            execute = { request ->
                if (request.url.encodedPath == "/weapi/w/nuser/account/get") {
                    checks.incrementAndGet()
                    ACCOUNT
                } else {
                    recommendations.incrementAndGet()
                    SONGS
                }
            }
        )
        try {
            val results = listOf("/api/v1/radio/get", "/api/v3/discovery/recommend/songs").map { path ->
                executor.submit<String> {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    reader.request(path, emptyMap())
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            results.forEach { assertEquals(SONGS, it.get(5, TimeUnit.SECONDS)) }
            assertEquals(1, checks.get())
            assertEquals(2, recommendations.get())
        } finally {
            start.countDown()
            executor.shutdownNow()
        }
    }

    private fun client(requests: MutableList<Request>, account: String = ACCOUNT): NeteaseClient {
        val client = NeteaseClient { error("No comment token needed") }
        client.setPersistedCookies(mapOf("MUSIC_U" to "saved-login", "__csrf" to "saved-csrf",
            "MUSIC_A" to "guest-ticket", "os" to "pc", "appver" to "8.10.35"))
        val session = client.sessionStoreForTest().currentSession()
        session.setOkHttpClientForTest(session.okHttpClient.newBuilder().addInterceptor { chain ->
            requests += chain.request()
            val body = if (chain.request().url.encodedPath == "/weapi/w/nuser/account/get") account else SONGS
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build())
        return client
    }

    private fun assertMatchingIdentity(request: Request) {
        if (request.url.encodedPath.startsWith("/weapi/")) {
            assertEquals("music.163.com", request.url.host)
            assertEquals("https://music.163.com/", request.header("Referer"))
            assertEquals("saved-csrf", request.url.queryParameter("csrf_token"))
            assertEquals(setOf("params", "encSecKey"), (request.body as FormBody).let { body ->
                (0 until body.size).map { body.name(it) }.toSet()
            })
            val cookie = request.header("Cookie")!!
            assertTrue(cookie.contains("MUSIC_U=saved-login"))
            assertTrue(cookie.contains("__csrf=saved-csrf"))
            assertFalse(cookie.contains("MUSIC_A="))
            assertFalse(request.header("User-Agent")!!.contains("NeteaseMusic/"))
            return
        }
        assertEquals("interfacepc.music.163.com", request.url.host)
        val header = decrypt(request).getJSONObject("header")
        val cookie = request.header("Cookie")!!.split("; ").associate { part ->
            part.substringBefore('=') to URLDecoder.decode(part.substringAfter('='), "UTF-8")
        }
        header.keys().forEach { assertEquals(it, header.getString(it), cookie[it]) }
        assertEquals("saved-login", cookie["MUSIC_U"])
        assertEquals("saved-csrf", cookie["__csrf"])
        assertFalse(cookie.containsKey("MUSIC_A"))
        assertTrue(request.header("User-Agent")!!.contains("NeteaseMusic/${cookie["appver"]}"))
        assertTrue(request.header("Cache-Control")!!.contains("no-store"))
    }

    @Test fun `web cookies retain percent escapes and csrf is encrypted without an Android header`() {
        val payloads = mutableListOf<Map<String, Any>>()
        val requests = mutableListOf<Request>()
        val reader = NeteasePersonalizedRequests(
            cookies = { mapOf("MUSIC_U" to "ticket%2Fplus+equals=", "__csrf" to "csrf", "MUSIC_A" to "guest") },
            isCurrentSession = { true },
            encryptWeapi = { payload -> payloads += payload; NeteaseCrypto.weApiEncrypt(payload) },
            execute = { request ->
                requests += request
                if (request.url.encodedPath.endsWith("/account/get")) ACCOUNT else SONGS
            }
        )
        reader.request("/api/v3/discovery/recommend/songs", mapOf("afresh" to false))
        reader.request("/api/v1/radio/get", emptyMap())
        assertEquals(3, requests.size)
        requests.forEach { request ->
            assertTrue(request.header("Cookie")!!.contains("MUSIC_U=ticket%2Fplus+equals="))
            assertFalse(request.header("Cookie")!!.contains("MUSIC_A="))
            assertEquals("csrf", request.url.queryParameter("csrf_token"))
        }
        payloads.forEach { payload ->
            assertEquals("csrf", payload["csrf_token"])
            assertEquals(false, payload["e_r"])
            assertFalse(payload.containsKey("header"))
        }
        assertEquals(false, payloads[1]["afresh"])
        assertEquals(setOf("csrf_token", "e_r"), payloads[2].keys)
    }

    private fun decrypt(request: Request): JSONObject {
        val body = request.body as FormBody
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec("e82ckenh8dichen8".toByteArray(), "AES"))
        val plain = cipher.doFinal(body.value(0).chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            .toString(Charsets.UTF_8).split("-36cd479b6b5-")
        assertEquals(request.url.encodedPath.replaceFirst("/eapi/", "/api/"), plain[0])
        assertEquals(NeteaseCrypto.md5Hex("nobody${plain[0]}use${plain[1]}md5forencrypt"), plain[2])
        return JSONObject(plain[1]).also { assertFalse(it.getBoolean("e_r")) }
    }

    companion object {
        private const val ACCOUNT = """{"code":200,"account":{"id":12},"profile":{"userId":12}}"""
        private const val SONGS = """{"code":200,"data":{"dailySongs":[{"id":777,"name":"personal song"}]}}"""
    }
}
