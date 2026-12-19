package moe.ouom.neriplayer.platform.stream

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.platform.kugou.api.KugouApi
import moe.ouom.neriplayer.platform.kugou.api.parseKugouMediaUrls
import moe.ouom.neriplayer.platform.kuwo.api.KuwoApi
import moe.ouom.neriplayer.platform.kuwo.api.parseKuwoMediaUrls
import moe.ouom.neriplayer.platform.qq.api.QQMusicApi
import moe.ouom.neriplayer.platform.qq.api.parseQqMediaUrls
import moe.ouom.neriplayer.platform.qq.api.toSongItem
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlatformMediaUrlsTest {
    @Test fun `Kugou tracks use paged data instead of repeating the mobile preview`() = runTest {
        val pages = mutableListOf<String?>()
        val api = KugouApi(client { request ->
            if (request.url.host == "m.kugou.com") {
                """{"info":{"list":{"songcount":3}},"list":{"list":{"info":[{"hash":"a"}]}}}"""
            } else {
                assertEquals("mobiles.kugou.com", request.url.host)
                assertNull(request.header("Cookie"))
                val page = request.url.queryParameter("page")
                pages += page
                if (page == "1") """{"data":{"total":3,"info":[{"hash":"a"},{"hash":"b"}]}}"""
                else """{"data":{"total":3,"info":[{"hash":"c"}]}}"""
            }
        }) { mapOf("userid" to "fixture") }
        assertEquals(listOf("a", "b", "c"), api.getPlaylistDetail(9126490).songs.map { it.hash })
        assertEquals(listOf("1", "2"), pages)
    }

    @Test fun `Kuwo ignores the repeated short placeholder and keeps account cookies off public endpoints`() = runTest {
        val placeholder = "https://kw-bj.kuwo.cn/0/1/588957081.mp3?x=1"
        assertTrue(parseKuwoMediaUrls(placeholder).isEmpty())
        assertTrue(parseKuwoMediaUrls("""{"data":{"url":"$placeholder"}}""").isEmpty())
        val hosts = mutableListOf<String>()
        val api = KuwoApi(client { request ->
            hosts += request.url.host
            if (request.url.host == "www.kuwo.cn") {
                assertEquals("csrf-fixture", request.header("csrf"))
                assertEquals("42", request.url.queryParameter("mid"))
                """{"success":false}"""
            } else {
                assertNull(request.header("Cookie"))
                placeholder
            }
        }) { mapOf("userid" to "1", "sid" to "test", "kw_token" to "csrf-fixture") }
        assertNull(api.resolvePlayUrl("42"))
        assertEquals(listOf("www.kuwo.cn", "antiserver.kuwo.cn"), hosts)
    }

    private fun client(reply: (Request) -> String) = OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(reply(chain.request()).toResponseBody()).build()
    }.build()

    @Test fun `Kugou preserves valid backups and rejects errors without stringifying arrays or JSON null`() {
        val root = JSONObject("""{"status":1,"url":[null,"https://a.test/x","bad"],"backupUrl":["https://a.test/x","//b.test/y"]}""")
        assertEquals(listOf("https://a.test/x", "https://b.test/y"), parseKugouMediaUrls(root))
        assertTrue(parseKugouMediaUrls(root.put("priv_status", 0)).isEmpty())
        assertTrue(parseKugouMediaUrls(JSONObject("""{"status":2,"url":"https://a.test/x"}""")).isEmpty())
        assertEquals(listOf("https://b.test/y"), parseKugouMediaUrls(JSONObject(
            """{"data":{"play_url":null,"play_backup_url":"https://b.test/y"}}""")))
    }

    @Test fun `Kuwo accepts plain media and JSON but not an error page or credentials in a link`() {
        assertEquals(listOf("https://cdn.test/a.mp3"), parseKuwoMediaUrls(" https://cdn.test/a.mp3\n"))
        assertEquals(listOf("https://cdn.test/a"), parseKuwoMediaUrls("""{"code":200,"data":{"url":"https://cdn.test/a"}}"""))
        listOf("<html>blocked</html>", "https://a.test/a\nsecond-line", "httpjunk", "https://user:pass@cdn.test/x",
            """{"code":403,"data":{"url":"https://cdn.test/login"}}""").forEach { assertTrue(parseKuwoMediaUrls(it).isEmpty()) }
    }

    @Test fun `QQ selects matching successful items and more than one CDN without double joining absolute URLs`() {
        val root = JSONObject("""{"code":0,"req_1":{"code":0,"data":{
          "sip":["invalid","//a.qq.com/","https://b.qqmusic.com/","https://a.qq.com/"],
          "midurlinfo":[{"result":1,"purl":"denied"},{"songmid":"other","purl":"other"},
            {"songmid":"mid","purl":"/track.m4a?v=123","wifiurl":"https://c.qq.com/track"},
            {"purl":"https://qq.com.bad.test/x"},{"purl":null}]}}}""")
        assertEquals(listOf("https://a.qq.com/track.m4a?v=123", "https://b.qqmusic.com/track.m4a?v=123",
            "https://c.qq.com/track"), parseQqMediaUrls(root, "mid"))
        assertTrue(parseQqMediaUrls(root.put("code", 403), "mid").isEmpty())
    }

    @Test fun `QQ playlist media MID is used for file names while song MID stays unchanged`() = runTest {
        var calls = 0
        val api = QQMusicApi(client { request ->
            if (request.url.host == "c.y.qq.com") {
                """{"code":0,"cdlist":[{"songlist":[{"mid":"song","name":"Title","file":{"media_mid":"file"}}]}]}"""
            } else {
                calls++
                val buffer = Buffer()
                request.body!!.writeTo(buffer)
                val params = JSONObject(buffer.readUtf8()).getJSONObject("req_1").getJSONObject("param")
                assertEquals("C400file.m4a", params.getJSONArray("filename").getString(0))
                assertEquals("song", params.getJSONArray("songmid").getString(1))
                assertEquals(2, params.getJSONArray("songtype").length())
                """{"req_1":{"data":{"midurlinfo":[{"purl":"https://a.qq.com/song"}]}}}"""
            }
        })
        val song = api.getPlaylistDetail(1).songs.single().toSongItem()
        assertEquals("file", song.subAudioId)
        assertEquals("song", song.audioId)
        assertEquals(listOf("https://a.qq.com/song"), api.resolveSongPlayUrls(song.audioId!!, song.subAudioId, false))
        assertEquals(1, calls)
    }

    @Test fun `KG and KW refresh replaces cached media and keeps native identifiers`() = runTest {
        var kg = 0
        var kw = 0
        val client = client { request ->
            if (request.url.host.endsWith("kugou.com")) {
                assertEquals("hash", request.url.queryParameter("hash"))
                """{"url":"https://kg.test/${++kg}"}"""
            } else {
                assertNull(request.header("Cookie"))
                assertEquals("123", request.url.queryParameter("rid"))
                "https://kw.test/${++kw}"
            }
        }
        val kugou = KugouApi(client)
        val kuwo = KuwoApi(client) { mapOf("sid" to "fixture") }
        repeat(2) {
            assertEquals("https://kg.test/1", kugou.resolvePlayUrl("hash"))
            assertEquals("https://kw.test/1", kuwo.resolvePlayUrl("MUSIC_123"))
        }
        assertEquals("https://kg.test/2", kugou.resolvePlayUrl("hash", true))
        assertEquals("https://kw.test/2", kuwo.resolvePlayUrl("123", true))
    }

    @Test fun `playlist tracks preserve secondary id duration album and cover`() = runTest {
        val http = client { request ->
            if (request.url.host.endsWith("kugou.com")) {
                """{"info":{"list":{}},"list":{"list":{"info":[{"hash":"abc","audio_id":77,
                    "filename":"A - Title","album_id":44,"duration":294,"imgurl":"https://a.test/{size}/1"}]}}}"""
            } else {
                """{"result":"ok","musiclist":[{"musicrid":"MUSIC_334","artist":"A&B","duration":294,
                    "albumid":55,"albumpic":"https://a.test/albumcover/120/1"}]}"""
            }
        }
        val kg = KugouApi(http).getPlaylistDetail(1).songs.single()
        assertEquals("77", kg.audioId)
        assertEquals(294000L, kg.durationMs)
        assertEquals(44L, kg.albumId)
        assertEquals("https://a.test/400/1", kg.coverUrl)
        val kw = KuwoApi(http).getPlaylistDetail(1).songs.single()
        assertEquals("334", kw.mid)
        assertEquals("A/B", kw.artist)
        assertEquals(55L, kw.albumId)
        assertEquals("https://a.test/albumcover/500/1", kw.coverUrl)
    }

    @Test fun `expired changed and mid-flight sessions never reuse previous playback addresses`() = runTest {
        var now = 0L
        val cache = PlatformMediaCache { now }
        var account = "A"
        var calls = 0
        suspend fun read() = cache.get("song", false, { mapOf("user" to account) }) { listOf("url-${++calls}") }
        assertEquals(listOf("url-1"), read())
        now += 600_000L
        assertEquals(listOf("url-2"), read())
        account = "B"
        assertEquals(listOf("url-3"), read())
        assertTrue(cache.get("song", true, { mapOf("user" to account) }) { account = "C"; listOf("bad") }.isEmpty())
        assertEquals(listOf("url-4"), read())
    }
}
