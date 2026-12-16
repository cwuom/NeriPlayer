package moe.ouom.neriplayer.platform.playlistimport.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistImportLinkTest {
    @Test
    fun `urls are extracted without trailing punctuation`() {
        val urls = extractPlaylistImportUrls("看这个 https://music.163.com/playlist?id=1, 还有（https://b23.tv/abc）。")

        assertEquals(listOf("https://music.163.com/playlist?id=1", "https://b23.tv/abc"), urls)
    }

    @Test
    fun `netease links cover query path and hash routes`() {
        assertEquals(
            PlaylistImportLink.NeteasePlaylist(24381616L),
            recognizePlaylistImportLink("https://music.163.com/#/playlist?id=24381616&userid=1")
        )
        assertEquals(
            PlaylistImportLink.NeteasePlaylist(24381616L),
            recognizePlaylistImportLink("https://y.music.163.com/m/playlist?id=24381616")
        )
        assertEquals(
            PlaylistImportLink.NeteaseAlbum(18905L),
            recognizePlaylistImportLink("https://music.163.com/album?id=18905")
        )
        assertEquals(
            PlaylistImportLink.NeteaseSong(186016L),
            recognizePlaylistImportLink("https://music.163.com/song/186016/")
        )
    }

    @Test
    fun `qq links cover playlist share and song pages`() {
        assertEquals(
            PlaylistImportLink.QQPlaylist(7256912512L),
            recognizePlaylistImportLink("https://y.qq.com/n/ryqq/playlist/7256912512")
        )
        assertEquals(
            PlaylistImportLink.QQPlaylist(7256912512L),
            recognizePlaylistImportLink("https://i.y.qq.com/n2/m/share/details/taoge.html?hosteuin=x&id=7256912512")
        )
        assertEquals(
            PlaylistImportLink.QQSong("0039MnYb0qxYhV"),
            recognizePlaylistImportLink("https://y.qq.com/n/ryqq/songDetail/0039MnYb0qxYhV")
        )
        assertTrue(
            recognizePlaylistImportLink("https://c.y.qq.com/base/fcgi-bin/u?__=abc") is PlaylistImportLink.Short
        )
    }

    @Test
    fun `kugou links cover gcid global collection and special`() {
        assertEquals(
            PlaylistImportLink.KugouCollection("gcid_3zbivkavz4z072"),
            recognizePlaylistImportLink("https://m.kugou.com/songlist/gcid_3zbivkavz4z072/?src_cid=x")
        )
        assertEquals(
            PlaylistImportLink.KugouGlobalCollection("collection_3_606105881_4_0"),
            recognizePlaylistImportLink(
                "https://m.kugou.com/share/zlist.html?global_collection_id=collection_3_606105881_4_0&uid=1"
            )
        )
        assertEquals(
            PlaylistImportLink.KugouSpecial(547134L),
            recognizePlaylistImportLink("https://www.kugou.com/yy/special/single/547134.html")
        )
    }

    @Test
    fun `kuwo and bilibili links are recognised`() {
        assertEquals(
            PlaylistImportLink.KuwoPlaylist(1082685104L),
            recognizePlaylistImportLink("https://www.kuwo.cn/playlist_detail/1082685104")
        )
        assertEquals(
            PlaylistImportLink.BiliVideo("BV1xx411c7mD"),
            recognizePlaylistImportLink("https://www.bilibili.com/video/BV1xx411c7mD?p=1")
        )
        assertEquals(
            PlaylistImportLink.BiliFavorite(123456789L),
            recognizePlaylistImportLink("https://www.bilibili.com/medialist/detail/ml123456789")
        )
        assertEquals(
            PlaylistImportLink.BiliFavorite(123456789L),
            recognizePlaylistImportLink("https://space.bilibili.com/1/favlist?fid=123456789&ftype=create")
        )
    }

    @Test
    fun `short hosts need a redirect and unknown hosts are ignored`() {
        assertTrue(recognizePlaylistImportLink("http://163cn.tv/abc123") is PlaylistImportLink.Short)
        assertTrue(recognizePlaylistImportLink("https://b23.tv/xyz") is PlaylistImportLink.Short)
        assertNull(recognizePlaylistImportLink("https://example.com/playlist?id=1"))
        assertNull(recognizePlaylistImportLink("https://music.163.com/user/home?id=1"))
    }

    @Test
    fun `kugou collection ids are found inside page text`() {
        assertEquals(
            PlaylistImportLink.KugouGlobalCollection("collection_3_606105881_4_0"),
            findKugouCollectionLink("""{"global_collection_id":"collection_3_606105881_4_0"}""")
        )
        assertEquals(
            PlaylistImportLink.KugouCollection("gcid_3zbivkavz4z072"),
            findKugouCollectionLink("location.href='/songlist/gcid_3zbivkavz4z072/'")
        )
        assertNull(findKugouCollectionLink("nothing here"))
    }

    @Test
    fun `kugou codes are read with or without a colon`() {
        assertEquals(
            listOf(PlaylistImportLink.KugouCode("40725013"), PlaylistImportLink.KugouCode("123456")),
            extractKugouCodes("酷狗码：40725013 另一个酷狗码 123456")
        )
    }

    @Test
    fun `look-alike domains are not the platforms`() {
        listOf(
            "https://notkugou.com/special/single/123.html",
            "https://evilbilibili.com/video/BV1xx411c7mD",
            "https://fakekuwo.cn/playlist_detail/1",
            "https://y.qq.com.evil.example/n/ryqq/playlist/1",
            "https://evilmusic.163.com.example/playlist?id=1",
            "ftp://music.163.com/playlist?id=1"
        ).forEach { assertNull(it, recognizePlaylistImportLink(it)) }

        assertEquals(PlaylistImportLink.KugouSpecial(123L), recognizePlaylistImportLink("https://m.kugou.com/special/single/123.html"))
        assertEquals(PlaylistImportLink.NeteasePlaylist(1L), recognizePlaylistImportLink("https://y.music.163.com/m/playlist?id=1"))
    }

    @Test
    fun `only platform hosts may be requested and only their image hosts may serve covers`() {
        assertTrue(isPlaylistImportLinkHost("b23.tv"))
        assertTrue(isPlaylistImportLinkHost("www.bilibili.com"))
        assertTrue(isPlaylistImportLinkHost("C6.Y.QQ.COM"))
        assertFalse(isPlaylistImportLinkHost("bilibili.com.evil.example"))
        assertFalse(isPlaylistImportLinkHost("127.0.0.1"))

        assertTrue(isTrustedImportCoverUrl("https://y.gtimg.cn/music/photo_new/T002R300x300M000abc.jpg"))
        assertTrue(isTrustedImportCoverUrl("http://i0.hdslb.com/bfs/archive/a.jpg"))
        assertFalse(isTrustedImportCoverUrl("https://my-navidrome.example/rest/getCoverArt?id=al-1"))
        assertFalse(isTrustedImportCoverUrl("https://user@music.126.net/a.jpg"))
        assertFalse(isTrustedImportCoverUrl("content://media/external/images/1"))
    }

    @Test
    fun `the shared part of a multi part video is kept`() {
        assertEquals(
            PlaylistImportLink.BiliVideo("BV1xx411c7mD", page = 2),
            recognizePlaylistImportLink("https://www.bilibili.com/video/BV1xx411c7mD?p=2&vd_source=abc")
        )
        // 第一 P 和不带 p 是同一个东西
        assertEquals(
            PlaylistImportLink.BiliVideo("BV1xx411c7mD"),
            recognizePlaylistImportLink("https://www.bilibili.com/video/BV1xx411c7mD/?p=1")
        )
    }
}
