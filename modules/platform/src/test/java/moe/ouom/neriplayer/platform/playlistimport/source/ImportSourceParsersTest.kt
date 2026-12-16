package moe.ouom.neriplayer.platform.playlistimport.source

import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceItem
import moe.ouom.neriplayer.platform.playlistimport.link.PlaylistImportLink
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportSourceParsersTest {
    @Test
    fun `netease playlist keeps every track id and remembers known names`() {
        val raw = """
            {"code":200,"playlist":{"name":"深夜循环","trackCount":3,
              "trackIds":[{"id":1},{"id":2},{"id":3}],
              "tracks":[{"id":1,"name":"晴天","ar":[{"name":"周杰伦"}],"al":{"name":"叶惠美"},"dt":269000}]}}
        """.trimIndent()
        val playlist = parseNeteaseImportPlaylist(raw)!!

        assertEquals("深夜循环", playlist.name)
        assertEquals(listOf(1L, 2L, 3L), playlist.entries.map { it.neteaseSongId })
        assertEquals("晴天", playlist.entries[0].title)
        assertEquals("周杰伦", playlist.entries[0].artist)
        assertEquals(269_000L, playlist.entries[0].durationMs)
        assertEquals("", playlist.entries[1].title)
        assertEquals(0, playlist.missingCount)
    }

    @Test
    fun `netease playlist reports failure for private or broken responses`() {
        assertNull(parseNeteaseImportPlaylist("""{"code":401}"""))
        assertNull(parseNeteaseImportPlaylist("not json"))
    }

    @Test
    fun `netease album songs are ready to import and inherit the album cover`() {
        val raw = """
            {"code":200,"album":{"name":"叶惠美","picUrl":"https://p1.music.126.net/album.jpg"},
             "songs":[{"id":186016,"name":"晴天","ar":[{"id":6452,"name":"周杰伦"}],
                       "al":{"id":18905,"name":"叶惠美"},"dt":269000}]}
        """.trimIndent()
        val playlist = parseNeteaseImportAlbum(raw)!!
        val entry = playlist.entries.single()

        assertEquals("叶惠美", playlist.name)
        assertEquals(186016L, entry.resolvedSong?.id)
        assertEquals("晴天", entry.title)
        assertTrue(entry.hasDirectSource)
        assertTrue(!entry.resolvedSong?.coverUrl.isNullOrBlank())
    }

    @Test
    fun `qq playlist maps singers album cover and duration`() {
        val raw = """
            {"code":0,"cdlist":[{"dissname":"华语&#38;经典","songnum":3,"songlist":[
              {"mid":"0039MnYb0qxYhV","name":"晴天","interval":269,
               "singer":[{"name":"周杰伦"},{"name":"杨瑞代"}],"album":{"name":"叶惠美","mid":"000MkMni19ClKG"}},
              {"mid":"x","title":"无专辑","interval":0,"singer":[],"album":{"name":"","mid":""}},
              {"mid":"y","name":"","singer":[]}
            ]}]}
        """.trimIndent()
        val playlist = parseQQImportPlaylist(raw)!!

        assertEquals("华语&经典", playlist.name)
        assertEquals(2, playlist.entries.size)
        assertEquals(1, playlist.missingCount)
        assertEquals("周杰伦/杨瑞代", playlist.entries[0].artist)
        assertEquals("叶惠美", playlist.entries[0].album)
        assertEquals(269_000L, playlist.entries[0].durationMs)
        assertEquals(
            "https://y.qq.com/music/photo_new/T002R800x800M000000MkMni19ClKG.jpg",
            playlist.entries[0].coverUrl
        )
        assertNull(playlist.entries[1].coverUrl)
        // 歌曲信息已经齐了，不需要再按 mid 查一遍
        assertNull(playlist.entries[0].qqSongMid)
        assertNull(parseQQImportPlaylist("""{"code":-1}"""))
    }

    @Test
    fun `kuwo page decodes entities and enlarges covers`() {
        val root = JSONObject(
            """
            {"title":"每日推荐","total":687,"musiclist":[
              {"name":"你的眼神&nbsp;(Live)","artist":"蔡琴&amp;费玉清","album":"经典","duration":"152",
               "albumpic":"http://img1.kuwo.cn/star/albumcover/120/s4s61/68/1090484841.jpg"},
              {"name":"","artist":"无名"}
            ]}
            """.trimIndent()
        )
        val page = parseKuwoImportPage(root)

        assertEquals(687, page.total)
        assertEquals("你的眼神 (Live)", page.entries.single().title)
        assertEquals("蔡琴/费玉清", page.entries.single().artist)
        assertEquals(152_000L, page.entries.single().durationMs)
        assertEquals(
            "http://img1.kuwo.cn/star/albumcover/500/s4s61/68/1090484841.jpg",
            page.entries.single().coverUrl
        )
    }

    @Test
    fun `kugou special splits file names into artist and title`() {
        val raw = """
            {"status":1,"data":{"total":99,"info":[
              {"filename":"洪嘉豪、陈颖欣 - 穷小子 (Studio Live)","duration":234,"hash":"A"},
              {"filename":"纯音乐标题","duration":100}
            ]}}
        """.trimIndent()
        val page = parseKugouSpecialSongs(raw)!!

        assertEquals(99, page.total)
        assertEquals("穷小子 (Studio Live)", page.entries[0].title)
        assertEquals("洪嘉豪/陈颖欣", page.entries[0].artist)
        assertEquals(234_000L, page.entries[0].durationMs)
        assertEquals("纯音乐标题", page.entries[1].title)
        assertEquals("", page.entries[1].artist)
    }

    @Test
    fun `kugou collection prefers structured singer names`() {
        val raw = """
            {"status":1,"data":{"count":12,"info":[
              {"name":"周杰伦 - 晴天","timelen":269000,"singerinfo":[{"name":"周杰伦"}],"albuminfo":{"name":"叶惠美"}},
              {"name":"林俊杰、蔡卓妍 - 小酒窝","timelen":218000}
            ]}}
        """.trimIndent()
        val page = parseKugouCollectionSongs(raw)!!

        assertEquals(12, page.total)
        assertEquals("晴天", page.entries[0].title)
        assertEquals("周杰伦", page.entries[0].artist)
        assertEquals("叶惠美", page.entries[0].album)
        assertEquals(269_000L, page.entries[0].durationMs)
        assertEquals("林俊杰/蔡卓妍", page.entries[1].artist)
    }

    @Test
    fun `kugou helper responses are parsed`() {
        assertEquals(
            "collection_3_606105881_4_0",
            parseKugouDecodedCollectionId("""{"data":{"list":[{"global_collection_id":"collection_3_606105881_4_0"}]}}""")
        )
        assertNull(parseKugouDecodedCollectionId("""{"data":{"list":[]}}"""))
        assertEquals("每周推荐歌曲", parseKugouSpecialName("""{"data":{"specialname":"每周推荐歌曲"}}"""))
        assertNull(parseKugouSpecialName("signature error"))
    }

    @Test
    fun `kugou signature matches the reference implementation`() {
        // 参考值来自落雪音乐的签名算法：盐 + 排序后的参数 + 请求体 + 盐
        assertEquals(
            "b97698f1a4fbf02b349ca851b5dce224",
            signKugouParams("b=2&a=1", KugouSignPlatform.ANDROID)
        )
        assertEquals(
            signKugouParams("a=1&b=2", KugouSignPlatform.ANDROID),
            signKugouParams("b=2&a=1", KugouSignPlatform.ANDROID)
        )
        assertTrue(signKugouParams("a=1", KugouSignPlatform.WEB) != signKugouParams("a=1", KugouSignPlatform.ANDROID))
        assertTrue(signKugouParams("a=1", body = "{}") != signKugouParams("a=1"))
        assertTrue(signedKugouUrl("http://h/p", "a=1").startsWith("http://h/p?a=1&signature="))
    }

    @Test
    fun `short link target is read from the landing url or page body`() {
        assertEquals(
            PlaylistImportLink.NeteasePlaylist(24381616L),
            resolveShortLinkTarget("https://y.music.163.com/m/playlist?id=24381616&userid=1", "")
        )
        assertEquals(
            PlaylistImportLink.KugouGlobalCollection("collection_3_606105881_4_0"),
            resolveShortLinkTarget(
                "https://t.kugou.com/song.html?id=abc",
                """<script>var data={"global_collection_id":"collection_3_606105881_4_0"}</script>"""
            )
        )
        assertNull(resolveShortLinkTarget("https://b23.tv/still-short", "<html></html>"))
    }

    @Test
    fun `bili favourites become ready songs and skip dead entries`() {
        fun item(title: String, bvid: String?, durationSec: Int, type: Int = 2) = FavResourceItem(
            type = type,
            id = 170001L,
            bvid = bvid,
            title = title,
            coverUrl = "https://i0.hdslb.com/c.jpg",
            intro = "",
            durationSec = durationSec,
            upperMid = 1L,
            upperName = "UP 主",
            play = 1L,
            danmaku = 0L,
            favTime = 0L
        )
        val entry = item("【周杰伦】晴天", "BV1xx411c7mD", 269).toImportEntry()!!

        assertEquals("bilibili", entry.resolvedSong?.channelId)
        assertEquals(170001L, entry.resolvedSong?.id)
        assertEquals(269_000L, entry.resolvedSong?.durationMs)
        assertEquals("BV1xx411c7mD", entry.biliBvid)
        assertNull(item("已失效视频", "BV1xx411c7mD", 10).toImportEntry())
        assertNull(item("音频", null, 100, type = 12).toImportEntry())
        assertNull(item("零时长", "BV1xx411c7mD", 0).toImportEntry())
    }

    @Test
    fun `html entities are decoded`() {
        assertEquals("A & B 'C' é", decodeImportHtmlEntities("A &amp; B &apos;C&apos; &#233;"))
        assertEquals("晴", decodeImportHtmlEntities("&#x6674;"))
        assertEquals("no entity", decodeImportHtmlEntities("no entity"))
    }
}
