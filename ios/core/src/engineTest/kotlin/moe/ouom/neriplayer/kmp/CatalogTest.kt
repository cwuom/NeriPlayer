package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.app.Catalog
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.CollectionStore
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteasePodcasts
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.kmp.subsonic.SubsonicApi
import moe.ouom.neriplayer.kmp.youtube.YouTubeApi
import moe.ouom.neriplayer.kmp.youtube.YouTubeCatalog

class CatalogTest {
    private val requests = mutableListOf<String>()
    private var answer = ""
    private val http = object : HttpTransport {
        override suspend fun execute(request: HttpRequest): HttpResponse {
            requests += request.url
            return HttpResponse(200, emptyMap(), emptyMap(), answer.encodeToByteArray(), "https://y.music.163.com/m/playlist?id=24381616")
        }
    }
    private val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher()))
    private val netease = NeteaseTransport(http)
    private val catalog = Catalog(
        http, NeteaseApi(netease), NeteaseLibrary(netease), NeteasePodcasts(netease), BiliApi(http), YouTubeCatalog(YouTubeApi(http)), SubsonicApi(http),
        LibraryStore(context), neteaseLogin = { null }, firstServer = { null }
    )

    private suspend fun target(text: String) = catalog.openLink(text)?.collection?.key

    @Test
    fun linksPointAtTheRightPage() = runTest {
        assertEquals("NETEASE:PLAYLIST:24381616", target("分享歌单 https://music.163.com/#/playlist?id=24381616 (来自@网易云音乐)"))
        assertEquals("NETEASE:ARTIST:6452", target("https://music.163.com/artist?id=6452"))
        assertEquals("NETEASE:ALBUM:18905", target("https://music.163.com/album?id=18905"))
        assertEquals("BILIBILI:ARTIST:546195", target("https://space.bilibili.com/546195?spm_id_from=1"))
        assertEquals("BILIBILI:ARTIST:546195", target("https://m.bilibili.com/space/546195"))
        assertEquals("YOUTUBE:PLAYLIST:VLPLabc_123-x", target("https://music.youtube.com/playlist?list=PLabc_123-x&si=q"))
        assertEquals("YOUTUBE:ARTIST:UCDPM_n1atn2ijUwHd0NNRQw", target("https://music.youtube.com/channel/UCDPM_n1atn2ijUwHd0NNRQw"))
        assertNull(target("https://example.com/playlist?id=1"))
        assertNull(target("周杰伦"))
        assertEquals(emptyList(), requests, "看网址就能认出来的不用联网")
    }

    @Test
    fun shortLinksAreFollowedOnce() = runTest {
        assertEquals("NETEASE:PLAYLIST:24381616", target("https://163cn.tv/abcDEF"))
        assertEquals(1, requests.size)
    }

    /** 以前从视频页收藏的单 P 视频带着那一 P 的编号，再打开时还是那一首 */
    @Test
    fun aVideoSavedByAnOlderVersionIsStillTheSameSong() = runTest {
        answer = """{"code":0,"data":{"bvid":"BV1xx","title":"一首歌","owner":{"mid":1,"name":"UP"},"pages":[{"cid":11,"page":1,"duration":60}],
            "wbi_img":{"img_url":"https://i0.hdslb.com/${"a".repeat(32)}.png","sub_url":"https://i0.hdslb.com/${"b".repeat(32)}.png"}}}"""
        val page = CollectionRef(Platform.BILIBILI, CollectionKind.VIDEO, "BV1xx", "一首歌")
        val song = catalog.detail(page).songs.single()
        assertEquals("bili:BV1xx", song.key)
        val store = LibraryStore(context)
        store.ensureFavorites()
        store.setFavorite(song.copy(partId = 11), true)
        assertEquals("bili:BV1xx:11", catalog.detail(page).songs.single().key)
    }

    /** 别的平台的歌手和歌单存下后再读出来，编号要原样回来，安卓那边才认得是同一个 */
    @Test
    fun savedPagesComeBackUnchanged() = runTest {
        val store = CollectionStore(context)
        val pages = listOf(
            CollectionRef(Platform.YOUTUBE, CollectionKind.PLAYLIST, "VLPLabc", "歌单", ownerId = "PLabc"),
            CollectionRef(Platform.YOUTUBE, CollectionKind.ALBUM, "MPREb_x", "专辑", "某人", ownerId = "OLAK5uy_x"),
            CollectionRef(Platform.YOUTUBE, CollectionKind.ARTIST, "UCabc", "歌手"),
            CollectionRef(Platform.BILIBILI, CollectionKind.ARTIST, "546195", "UP 主"),
            CollectionRef(Platform.BILIBILI, CollectionKind.SEASON, "12", "合集", ownerId = "546195")
        )
        pages.forEach { store.setSaved(it, true) }
        assertEquals(pages.toSet(), store.saved().toSet())
        pages.forEach { store.setSaved(it, false) }
        assertEquals(emptyList(), store.saved())
    }
}
