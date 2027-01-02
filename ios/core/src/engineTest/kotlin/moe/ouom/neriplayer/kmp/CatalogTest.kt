package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.kmp.app.Catalog
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.CollectionStore
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.LocalFile
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.library.unpack
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.Song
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

    /** 只有一 P 的视频 */
    private val onePart = """{"code":0,"data":{"bvid":"BV1xx","title":"一首歌","owner":{"mid":1,"name":"UP"},"pages":[{"cid":11,"page":1,"duration":60}],
        "wbi_img":{"img_url":"https://i0.hdslb.com/${"a".repeat(32)}.png","sub_url":"https://i0.hdslb.com/${"b".repeat(32)}.png"}}}"""

    /** 以前从视频页收藏的单 P 视频带着那一 P 的编号，再打开时还是那一首 */
    @Test
    fun aVideoSavedByAnOlderVersionIsStillTheSameSong() = runTest {
        answer = onePart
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

    /** 模组收藏的和安卓同步来的歌单带着歌。取消以后再撤销，歌也要回来 */
    @Test
    fun savingAPageAgainBringsItsSongsBack() = runTest {
        val store = CollectionStore(context)
        val list = CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, "12", "歌单", trackCount = 1)
        val songs = listOf(Song(platform = Platform.NETEASE, id = "7", title = "歌", artist = "歌手", album = "", durationMs = 1_000))
        store.setSaved(list, true, songs)
        store.setSaved(list, false)
        assertEquals(emptyList(), store.songs(list), "取消收藏的记录里不留歌")
        store.setSaved(list, true)
        assertEquals(songs.map { it.key }, store.songs(list).map { it.key })
        store.setSaved(list, true, emptyList())
        store.setSaved(list, false)
        store.setSaved(list, true)
        assertEquals(emptyList(), store.songs(list), "收藏时就没有歌的不能冒出以前的")
    }

    /** 撤销到一半存储满了，不能有的回来有的没回来 */
    @Test
    fun savingSeveralCollectionsIsAllOrNothing() = runTest {
        val store = CollectionStore(context)
        val lists = listOf("1", "2", "3").map { CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, it, "歌单") }
        store.setSaved(lists, true, order = listOf(lists[1], lists[0], lists[2]).map { it.key })
        val before = listOf("2", "1", "3")
        assertEquals(before, store.saved().map { it.id })
        context.database.transaction { execute("CREATE TRIGGER full BEFORE INSERT ON saved_collections WHEN NEW.id = 3 BEGIN SELECT RAISE(ABORT, 'full'); END") }
        assertTrue(runCatching { store.setSaved(lists, false) }.isFailure)
        assertEquals(before, store.saved().map { it.id })
        context.database.transaction { execute("DROP TRIGGER full") }
        store.setSaved(lists, false)
        assertEquals(emptyList(), store.saved())
        store.setSaved(lists, true, order = listOf(lists[1], lists[0], lists[2]).map { it.key })
        assertEquals(before, store.saved().map { it.id })
    }

    /** 撤销只动拿掉的那张。别的也写一遍的话，会比别的设备刚取消的还新，同步时又把它们收藏回来 */
    @Test
    fun undoingARemovalLeavesTheOthersAlone() = runTest {
        var time = 1_790_000_000_000L
        val library = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())) { time }
        val store = CollectionStore(library)
        val lists = listOf("1", "2", "3").map { CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, it, "歌单") }
        for (list in lists) { store.setSaved(list, true); time += 1_000 }
        suspend fun changed() = library.database.use { query("SELECT payload FROM saved_collections ORDER BY id") { SyncFavoritePlaylist.serializer().unpack(it.getBlob(0))!!.modifiedAt } }
        val before = store.saved().map { it.key }
        val times = changed()
        store.setSaved(listOf(lists[1]), false)
        time += 1_000
        store.setSaved(listOf(lists[1]), true, order = before)
        assertEquals(before, store.saved().map { it.key })
        assertEquals(listOf(times[0], time, times[2]), changed())
    }

    /** 取消收藏的歌只留一阵子。整理很多张带歌词的收藏，不能一直占着内存 */
    @Test
    fun songsOfOldRemovalsAreLetGo() = runTest {
        var time = 1_790_000_000_000L
        val store = CollectionStore(LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())) { time })
        val lists = listOf("1", "2").map { CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, it, "歌单", trackCount = 1) }
        for (list in lists) store.setSaved(list, true, listOf(Song(platform = Platform.NETEASE, id = "7", title = "歌", artist = "歌手", album = "", durationMs = 1_000)))
        store.setSaved(lists[0], false)
        time += 11 * 60_000
        store.setSaved(lists[1], false)
        for (list in lists) store.setSaved(list, true)
        assertEquals(listOf(0, 1), lists.map { store.songs(it).size })
    }

    /** 存储满了没撤销成，腾出地方再点一次，歌还要回得来 */
    @Test
    fun songsSurviveAnUndoThatCouldNotBeStored() = runTest {
        val store = CollectionStore(context)
        val list = CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, "12", "歌单", trackCount = 1)
        store.setSaved(list, true, listOf(Song(platform = Platform.NETEASE, id = "7", title = "歌", artist = "歌手", album = "", durationMs = 1_000)))
        store.setSaved(list, false)
        context.database.transaction { execute("CREATE TRIGGER full BEFORE INSERT ON saved_collections BEGIN SELECT RAISE(ABORT, 'full'); END") }
        assertTrue(runCatching { store.setSaved(list, true) }.isFailure)
        assertFalse(store.isSaved(list))
        context.database.transaction { execute("DROP TRIGGER full") }
        store.setSaved(list, true)
        assertEquals(listOf("netease:7"), store.songs(list).map { it.key })
    }

    /** 和安卓一样：对得上的排到前面，平台多给的仍然留着 */
    @Test
    fun theSongAskedForComesBeforeWhatIsPopular() = runTest {
        fun item(id: Int, name: String, artist: String) = """{"id":$id,"name":"$name","ar":[{"id":$id,"name":"$artist"}],"al":{"id":1,"name":"专辑"},"dt":200000}"""
        answer = """{"code":200,"result":{"songCount":3,"songs":[${item(1, "热门", "别人")},${item(2, "晴天 (Live)", "某人")},${item(3, "晴天", "周杰伦")}]}}"""
        assertEquals(listOf("3", "2", "1"), catalog.find(Platform.NETEASE, "晴天", SearchKind.SONGS, 0, null, null).songs.map { it.id })
    }

    @Test
    fun songsOnThisDeviceAreFoundLooselyAndRanked() = runTest {
        fun file(id: String, title: String, artist: String) =
            LocalFile(Song(Platform.LOCAL, id, title, artist, durationMs = 1_000, relativePath = "$id.mp3"), "$id.mp3", sizeBytes = 1, modifiedAt = 1)
        val files = listOf(file("a", "Intro", "Lofi Girl"), file("b", "Lofi Dream", "Somebody"), file("c", "Quiet", "Nobody"))
        LibraryStore(context).syncLocalFiles(files, files.map { it.relativePath }.toSet())
        suspend fun found(query: String) = catalog.find(Platform.LOCAL, query, SearchKind.SONGS, 0, null, null).songs.map { it.id }
        assertEquals(listOf("b", "a"), found("lofi"))
        assertEquals(listOf("b"), found("lofi drem"))
        assertEquals(emptyList(), found("nothing"))
    }
}
