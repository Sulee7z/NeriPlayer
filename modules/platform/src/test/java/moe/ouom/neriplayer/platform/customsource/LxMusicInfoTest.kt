package moe.ouom.neriplayer.platform.customsource

import moe.ouom.neriplayer.data.model.SongItem
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxMusicInfoTest {
    private val song = SongItem(123L, "Song", "Artist", "Original album", 999L, 183000L, null,
        channelId = "netease", audioId = "456")

    @Test fun `QQ signing matches the LX SHA1 selection and scramble vector`() {
        assertEquals("zzcf8e26805gyafigxmxjehoe02mvsjjgtwzw6f1a05f9", lxTencentSearchSign("{}"))
    }

    @Test fun `Migu keeps copyright ID separate from song ID and retains available qualities`() {
        val match = requireNotNull(miguLxMatch(JSONObject("""{
            "songId":"3790007","copyrightId":"60054701923","albumId":"8592",
            "lrcUrl":"https://example.test/lyrics.lrc",
            "audioFormats":[{"formatType":"PQ","asize":"4317311"},{"formatType":"SQ","asize":"31529675"}]
        }""")))
        val info = buildLxMusicInfo(song, "mg", match.songmid, match)
        assertEquals("3790007", info.getString("songmid"))
        assertEquals("60054701923", info.getString("copyrightId"))
        assertEquals("8592", info.getString("albumId"))
        assertEquals("https://example.test/lyrics.lrc", info.getString("lrcUrl"))
        assertTrue(info.getJSONObject("_types").has("flac"))
        assertFalse(info.getJSONObject("_types").has("flac24bit"))
    }

    @Test fun `netease uses the native audio ID and LX duration`() {
        val info = buildLxMusicInfo(song)
        assertEquals("456", info.getString("songmid"))
        assertEquals("3:03", info.getString("interval"))
        assertEquals("999", info.getString("albumId"))
    }

    @Test fun `kugou keeps Audioid separate from every quality hash`() {
        val match = requireNotNull(kugouLxMatch(JSONObject("""{
            "Audioid":726,"AlbumID":84,"FileHash":"base","FileSize":3145728,
            "HQFileHash":"high","HQFileSize":8388608,"SQFileHash":"lossless","SQFileSize":16777216,
            "ResFileHash":"","ResFileSize":0
        }""")))
        val info = buildLxMusicInfo(song, "kg", match.songmid, match)
        assertEquals("726", info.getString("songmid"))
        assertEquals("base", info.getString("hash"))
        assertEquals("84", info.getString("albumId"))
        assertEquals("high", info.getJSONObject("_types").getJSONObject("320k").getString("hash"))
        assertEquals("lossless", info.getJSONArray("types").getJSONObject(2).getString("hash"))
        assertFalse(info.getJSONObject("_types").has("flac24bit"))
    }

    @Test fun `QQ distinguishes song mid media mid and numeric song ID`() {
        val match = requireNotNull(tencentLxMatch(JSONObject("""{
            "mid":"song-mid","id":321,"album":{"mid":"album-mid"},
            "file":{"media_mid":"media-mid","size_128mp3":1024,"size_flac":4096}
        }""")))
        val info = buildLxMusicInfo(song, "tx", match.songmid, match)
        assertEquals("song-mid", info.getString("songmid"))
        assertEquals("media-mid", info.getString("strMediaMid"))
        assertEquals("321", info.getString("songId"))
        assertEquals("album-mid", info.getString("albumMid"))
        assertEquals("album-mid", info.getString("albumId"))
        assertFalse(info.getJSONObject("_types").has("320k"))
    }

    @Test fun `legacy platform songs still supply the mandatory script fields`() {
        val info = buildLxMusicInfo(song, "kg", "native-hash")
        assertEquals("native-hash", info.getString("hash"))
        assertEquals("", info.getString("albumId"))
        assertEquals("copyright", buildLxMusicInfo(song, "mg", "copyright").getString("copyrightId"))
    }

    @Test fun `secondary platform ids are not copied to a different provider`() {
        val kg = song.copy(channelId = "kg", audioId = "file-hash", subAudioId = "777", album = "KugouAlbum")
        val info = buildLxMusicInfo(kg, "kg", "file-hash")
        assertEquals("777", info.getString("songmid"))
        assertEquals("file-hash", info.getString("hash"))
        assertEquals("999", info.getString("albumId"))
        assertEquals("Album", info.getString("albumName"))
        assertEquals("qq-mid", buildLxMusicInfo(kg, "tx", "qq-mid").getString("strMediaMid"))
        val wy = buildLxMusicInfo(kg, "wy", "123", PlatformMatch("123"))
        assertEquals("123", wy.getString("songmid"))
        assertEquals("", wy.getString("albumId"))
        assertFalse(wy.has("hash"))
        val qq = song.copy(channelId = "qq", subAudioId = "media-mid")
        assertEquals("media-mid", buildLxMusicInfo(qq, "tx", "qq-mid").getString("strMediaMid"))
    }

    @Test fun `matching splits artist separators before normalization and rejects different recordings`() {
        fun score(artist: String, duration: Long) = PlatformSongMatcher.scoreMatch(
            "Title", "A, B", "<em>Title</em>", artist, 294000L, duration)
        assertTrue(score("B", 295000L) > 0.55)
        assertEquals(0.0, score("AB", 294000L), 0.0)
        assertEquals(0.0, score("A", 240000L), 0.0)
    }
}
