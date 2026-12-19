package moe.ouom.neriplayer.platform.playlist

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.music.PartnerMusicPlatform
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PartnerCatalogTest {
    private val kgHash = "ABCDEF0123456789ABCDEF0123456789"
    private fun client(reply: (Request) -> String) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        assertTrue(request.url.isHttps)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(reply(request).toResponseBody()).build()
    }.build()
    private fun Request.json(): JSONObject = JSONObject(Buffer().also { body!!.writeTo(it) }.readUtf8())

    @Test fun `Kugou uses cloud listid and membership fileid rather than track or public playlist id`() = runBlocking<Unit> {
        val writes = mutableListOf<String>()
        val http = client { request ->
            val body = request.json()
            assertEquals("gateway.kugou.com", request.url.host)
            assertEquals("cloudlist.service.kugou.com", request.header("x-router"))
            assertEquals(32, request.url.queryParameter("signature")!!.length)
            assertEquals(123L, body.getLong("userid"))
            when (request.url.encodedPath) {
                "/v7/get_all_list" -> """{"status":1,"data":{"info":{"self":[{"listid":7,"specialid":99,"name":"Own","count":1}],
                    "collect":[{"listid":8,"name":"Other","list_create_userid":321}],"love":[{"listid":9,"name":"Likes"}]}}}"""
                "/v4/get_list_all_file" -> {
                    assertEquals(7L, body.getLong("listid"))
                    """{"status":1,"data":{"count":1,"info":[{"hash":"$kgHash","fileid":91,"name":"Artist - Song","timelen":294000,"mixsongid":345,"audio_id":888}]}}"""
                }
                "/v6/add_song", "/v4/delete_songs" -> {
                    val row = body.getJSONArray("data").getJSONObject(0)
                    assertEquals(7L, body.getLong("listid"))
                    if (request.url.encodedPath == "/v6/add_song") {
                        assertEquals(kgHash.lowercase(), row.getString("hash"))
                        assertEquals(345L, row.getLong("mixsongid"))
                    } else {
                        assertEquals(91L, row.getLong("fileid"))
                        assertFalse(row.has("hash"))
                    }
                    writes += request.url.encodedPath
                    """{"status":1}"""
                }
                else -> error("Unexpected operation")
            }
        }
        val api = PartnerPlaylists(PartnerMusicPlatform.KUGOU, http) { mapOf("userid" to "123", "token" to "test") }
        val lists = api.lists()
        val target = lists.single { it.writable }
        assertTrue(target.cloud)
        val snapshot = api.read(target)
        assertTrue(snapshot.complete)
        assertEquals("888", snapshot.tracks.single().song.subAudioId)
        api.change(target, snapshot.tracks, true)
        api.change(target, snapshot.tracks, false)
        assertTrue(runCatching { api.change(lists.last().copy(writable = true), snapshot.tracks, true) }.isFailure)
        assertEquals(listOf("/v6/add_song", "/v4/delete_songs"), writes)
    }

    @Test fun `Kuwo own playlist uses track-only operations and blocks collections and stale sessions`() = runBlocking<Unit> {
        val operations = mutableListOf<String>()
        var cookies = mapOf("userid" to "123", "websid" to "fixture")
        val http = client { request ->
            val url = request.url
            assertEquals("nplserver.kuwo.cn", url.host)
            when (val op = url.queryParameter("op")) {
                "getlistbyuid" -> """{"result":"ok","plist":[{"id":7,"uid":123,"title":"Own","type":"GENERAL"},
                    {"id":8,"uid":321,"title":"Other","type":"GENERAL"},{"id":9,"uid":123,"title":"Likes","type":"MYFAVORITE"}]}"""
                "getlistinfo" -> """{"result":"ok","total":1,"musiclist":[{"id":"MUSIC_456","name":"Song","artist":"A&B"}]}"""
                "addsong", "delsong" -> {
                    assertEquals("456", url.queryParameter("rid"))
                    assertEquals("7", url.queryParameter("pid"))
                    operations += requireNotNull(op)
                    """{"result":"ok"}"""
                }
                else -> error("Unexpected operation")
            }
        }
        val api = PartnerPlaylists(PartnerMusicPlatform.KUWO, http) { cookies }
        val lists = api.lists()
        val target = lists.single { it.writable }
        val tracks = api.read(target).tracks
        api.change(target, tracks, true)
        api.change(target, tracks, false)
        assertTrue(runCatching { api.change(lists[1].copy(writable = true), tracks, false) }.isFailure)
        cookies = mapOf("userid" to "456", "websid" to "new")
        assertTrue(runCatching { api.change(target, tracks, true) }.isFailure)
        assertEquals(listOf("addsong", "delsong"), operations)
    }

    @Test fun `QQ resolves numeric song id validates the directory and checks nested acknowledgements`() = runBlocking<Unit> {
        val writes = mutableListOf<String>()
        var accepted = true
        val http = client { request ->
            if (request.url.host == "c.y.qq.com") {
                if (request.url.encodedPath.contains("created")) """{"code":0,"data":{"disslist":[{"tid":7,"dirid":14,"diss_name":"Own"},
                    {"tid":22,"dirid":201,"diss_name":"Likes"}]}}"""
                else """{"code":0,"data":{"cdlist":[{"dissid":55,"dissname":"Collection"}]}}"""
            } else {
                val call = request.json().getJSONObject("req_0")
                val params = call.getJSONObject("param")
                val data = when (val method = call.getString("method")) {
                    "CgiGetDiss" -> """{"total_song_num":1,"songlist":[{"mid":"testMID","title":"Title","interval":180}]}"""
                    "get_song_detail_yqq" -> {
                        assertEquals("testMID", params.getString("song_mid"))
                        """{"track_info":{"mid":"testMID","id":999,"type":1}}"""
                    }
                    "AddSonglist", "DelSonglist" -> {
                        assertEquals(14L, params.getLong("dirId"))
                        assertEquals(7L, params.getLong("tid"))
                        val song = params.getJSONArray("v_songInfo").getJSONObject(0)
                        assertEquals(999L, song.getLong("songId"))
                        assertEquals(0, song.getInt("songType"))
                        writes += method
                        if (accepted) """{"retCode":0}""" else """{"retCode":403}"""
                    }
                    else -> error("Unexpected operation")
                }
                """{"code":0,"req_0":{"code":0,"data":$data}}"""
            }
        }
        val api = PartnerPlaylists(PartnerMusicPlatform.QQ, http) { mapOf("uin" to "o123", "qm_keyst" to "fixture") }
        val lists = api.lists()
        val target = lists.single { it.writable }
        val tracks = api.read(target).tracks
        api.change(target, tracks, true)
        api.change(target, tracks, false)
        accepted = false
        assertTrue(runCatching { api.change(target, tracks, true) }.isFailure)
        assertTrue(runCatching { api.change(target.copy(directory = 15), tracks, true) }.isFailure)
        assertEquals(listOf("AddSonglist", "DelSonglist", "AddSonglist"), writes)
    }

    @Test fun `QQ reads legacy directories alongside modern rows and cannot write a collected or rejected row`() = runBlocking<Unit> {
        var rejected = false
        val http = client { request ->
            if (request.url.encodedPath.contains("created")) {
                val code = if (rejected) 403 else 0
                """{"code":0,"subcode":$code,"data":{"disslist":[{"tid":8,"dirid":201,"diss_name":"Likes"}],
                    "list":[{"tid":9,"dirId":11,"dirName":"Legacy"},{"tid":8,"dirid":201,"diss_name":"Likes"}]}}"""
            } else """{"code":0,"data":{"cdlist":[{"dissid":10,"dirid":12,"dissname":"Collected"}]}}"""
        }
        val api = PartnerPlaylists(PartnerMusicPlatform.QQ, http) { mapOf("uin" to "o123", "qm_keyst" to "fixture") }
        val lists = api.lists()
        assertEquals(listOf(8L, 9L, 10L), lists.map { it.id })
        assertEquals("Legacy", lists.single { it.writable }.title)
        rejected = true
        assertFalse(api.lists().single().writable)
    }

    @Test fun `QQ pagination advances by raw rows and never treats invalid empty pages as removals`() = runBlocking<Unit> {
        var invalid = false
        val offsets = mutableListOf<Int>()
        val http = client { request ->
            val offset = request.json().getJSONObject("req_0").getJSONObject("param").getInt("song_begin")
            offsets += offset
            val data = when {
                invalid -> """{"total_song_num":0,"songlist":[{}]}"""
                offset == 0 -> """{"total_song_num":2,"songlist":[{"mid":"a","name":"First"}]}"""
                else -> """{"total_song_num":2,"songlist":[{"track":{"mid":"b","title":"Second","file":{"media_mid":"fileB"}}}]}"""
            }
            """{"code":0,"req_0":{"code":0,"data":$data}}"""
        }
        val api = PartnerPlaylists(PartnerMusicPlatform.QQ, http) { mapOf("uin" to "o123", "qm_keyst" to "fixture") }
        val target = PartnerList(api.platform, 7, "Test")
        val page = api.read(target)
        assertTrue(page.complete)
        assertEquals(listOf(0, 1), offsets)
        assertEquals(listOf("a", "b"), page.keys)
        assertEquals("fileB", page.tracks.last().song.subAudioId)
        invalid = true
        assertFalse(api.read(target).complete)
    }

    @Test fun `Kugou handles a server page cap and rejects duplicate file ids`() = runBlocking<Unit> {
        var duplicate = false
        val http = client { request ->
            val page = request.json().getInt("page")
            val hash = if (page == 1) kgHash else kgHash.reversed()
            val fileId = if (duplicate) 1 else page
            """{"status":1,"data":{"count":2,"info":{"file":[{"FileHash":"$hash","fileid":$fileId,"SongName":"song",
                "Singers":[{"SingerName":"Artist"}],"MixSongID":333,"Duration":173,"Audioid":88}]}}}"""
        }
        val api = PartnerPlaylists(PartnerMusicPlatform.KUGOU, http) { mapOf("userid" to "123", "token" to "fixture") }
        val target = PartnerList(api.platform, 7, "Test", cloud = true)
        val snapshot = api.read(target)
        assertTrue(snapshot.complete)
        assertEquals(listOf(1L, 2L), snapshot.tracks.map { it.fileId })
        assertEquals("Artist", snapshot.tracks.first().song.artist)
        assertEquals(333L, snapshot.tracks.first().mixId)
        duplicate = true
        assertFalse(api.read(target).complete)
    }

    @Test fun `Kuwo imports alternate duration fields and refuses duplicate and truncated pages`() = runBlocking<Unit> {
        var last = "456"
        val http = client { request ->
            val first = request.url.queryParameter("pn") == "0"
            val rows = when {
                first -> """[{"musicrid":"MUSIC_123","name":"First","song_duration":121.5,"pic":"https://test.invalid/1"}]"""
                last.isEmpty() -> "[]"
                else -> """[{"rid":"$last","name":"Second","songTimeMinutes":"04:12"}]"""
            }
            """{"result":"ok","total":2,"validtotal":0,"musiclist":$rows}"""
        }
        val api = PartnerPlaylists(PartnerMusicPlatform.KUWO, http) { mapOf("userid" to "123", "sid" to "fixture") }
        val target = PartnerList(api.platform, 10, "Test")
        val snapshot = api.read(target)
        assertTrue(snapshot.complete)
        assertEquals(listOf(121500L, 252000L), snapshot.tracks.map { it.song.durationMs })
        assertEquals("https://test.invalid/1", snapshot.tracks.first().song.coverUrl)
        last = "123"
        assertFalse(api.read(target).complete)
        last = ""
        assertFalse(api.read(target).complete)
    }

    @Test fun `anonymous clients cannot read an account catalog or write a guessed target`() = runBlocking<Unit> {
        for (platform in PartnerMusicPlatform.entries) {
            val api = PartnerPlaylists(platform, client { error("No outgoing requests expected") }) { emptyMap() }
            assertFalse(api.signedIn)
            assertEquals(PlaylistIssue.LOGIN, (runCatching { api.lists() }.exceptionOrNull() as PlaylistSyncException).issue)
            val target = PartnerList(platform, 1L, "Test", writable = true)
            val track = PartnerTrack(partnerSong(platform, "42", "Title", "Artist", null, 0, 1000, null))
            assertEquals(PlaylistIssue.READ_ONLY, (runCatching { api.change(target, listOf(track), true) }.exceptionOrNull() as PlaylistSyncException).issue)
        }
    }
}
