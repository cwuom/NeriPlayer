package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.kmp.app.BiliQrSource
import moe.ouom.neriplayer.kmp.app.Catalog
import moe.ouom.neriplayer.kmp.app.NeteaseQrSource
import moe.ouom.neriplayer.kmp.app.QrAnswer
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.FeedPage
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.createPlatformHttpTransport
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteasePodcasts
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.kmp.subsonic.SubsonicApi
import moe.ouom.neriplayer.kmp.youtube.YouTubeApi
import moe.ouom.neriplayer.kmp.youtube.YouTubeCatalog
import org.junit.Assume.assumeTrue

/** 歌手、频道、榜单和链接，同样要设 NERI_LIVE=1 */
class LiveCatalogTest {
    private val http = createPlatformHttpTransport()
    private val netease = NeteaseTransport(http)
    private val catalog = Catalog(
        http, NeteaseApi(netease), NeteaseLibrary(netease), NeteasePodcasts(netease), BiliApi(http), YouTubeCatalog(YouTubeApi(http)), SubsonicApi(http),
        LibraryStore(LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher()))), neteaseLogin = { null }, firstServer = { null }
    )

    private fun live(name: String, block: suspend () -> Unit) {
        assumeTrue("没有设置 NERI_LIVE=1", System.getenv("NERI_LIVE") == "1")
        runBlocking { block() }
        println("live ok: $name")
    }

    private fun show(label: String, detail: CollectionDetail) {
        println("$label ${detail.ref.title} | ${detail.ref.subtitle} | cover=${detail.ref.coverUrl?.take(60)} songs=${detail.songs.size}/${detail.ref.trackCount} next=${detail.next != null} all=${detail.allSongs?.id}")
        println("  first=${detail.songs.firstOrNull()?.run { "$title - $artist - $album $durationMs" }} about=${detail.description.take(40)}")
        detail.sections.forEach { section ->
            println("  [${section.kind}] ${section.title} songs=${section.songs.size} pages=${section.collections.size} more=${section.more?.run { "$kind $id" }} ${section.collections.take(2).map { it.title }}")
        }
    }

    private suspend fun checkPaging(ref: CollectionRef, detail: CollectionDetail) {
        val more = catalog.more(ref, assertNotNull(detail.next))
        val repeated = more.songs.count { next -> detail.songs.any { it.key == next.key } }
        println("  page 2: ${more.songs.size} songs, $repeated repeated, more=${more.hasMore}")
        assertTrue(more.songs.isNotEmpty() && repeated < more.songs.size / 2)
    }

    @Test
    fun neteaseArtist() = live("netease artist") {
        val ref = CollectionRef(Platform.NETEASE, CollectionKind.ARTIST, "6452", "周杰伦")
        val detail = catalog.detail(ref)
        show("netease", detail)
        checkPaging(ref, detail)
        val albums = catalog.more(assertNotNull(detail.sections.single().more), null)
        println("  albums ${albums.collections.size} more=${albums.hasMore} next=${albums.cursor}")
    }

    @Test
    fun biliCreator() = live("bili creator") {
        // 没登录时 B 站可能要求人机验证，这时应当提示登录而不是说没有结果
        runCatching { catalog.search(Platform.BILIBILI, "老番茄", SearchKind.ARTISTS, 0, null, null) }
            .onSuccess { found -> println("uploaders ${found.collections.size} ${found.collections.take(3).map { it.title + " " + it.id }}") }
            .onFailure { assertEquals(ErrorKind.LOGIN_REQUIRED, (it as NeriException).kind) }
        val detail = catalog.detail(CollectionRef(Platform.BILIBILI, CollectionKind.ARTIST, "546195", "老番茄"))
        show("uploader", detail)
        checkPaging(detail.ref, detail)
        detail.sections.firstOrNull()?.collections?.firstOrNull()?.let { show("season", catalog.detail(it)) }
    }

    @Test
    fun biliCharts() = live("bili charts") {
        catalog.biliCharts().forEach { println("chart ${it.title} issue=${it.subtitle} ${it.trackCount} ${it.highlights}") }
    }

    @Test
    fun youtube() = live("youtube") {
        for (kind in SearchKind.entries) {
            val page = catalog.search(Platform.YOUTUBE, "Coldplay", kind, 0, null, null)
            println("$kind songs=${page.songs.size} pages=${page.collections.size} more=${page.hasMore} ${page.collections.take(3).map { "${it.kind} ${it.title} | ${it.subtitle} | ${it.id}" }} ${page.songs.firstOrNull()?.run { "$title - $artist" }}")
            page.cursor?.let { cursor -> catalog.search(Platform.YOUTUBE, "Coldplay", kind, 1, cursor, null).let { println("  page 2 songs=${it.songs.size} pages=${it.collections.size}") } }
            page.collections.firstOrNull()?.let { ref ->
                val detail = catalog.detail(ref)
                show("  $kind", detail)
                detail.next?.let { checkPaging(detail.ref, detail) }
                detail.allSongs?.let { show("  all songs", catalog.detail(it)) }
                detail.sections.mapNotNull { it.more }.firstOrNull { it.kind == CollectionKind.CREATOR_ITEMS }?.let { more ->
                    val items = catalog.more(more, null)
                    println("  items of ${more.title}: songs=${items.songs.size} pages=${items.collections.size} more=${items.hasMore}")
                }
            }
        }
    }

    @Test
    fun links() = live("links") {
        for (
            link in listOf(
                "https://music.163.com/song?id=186016&userid=1", "https://music.163.com/#/artist?id=6452", "https://music.163.com/album?id=18905",
                "https://www.bilibili.com/video/BV17x411w7KC", "https://space.bilibili.com/546195", "https://space.bilibili.com/546195/dynamic",
                "https://youtu.be/yKNxeF4KMsY", "https://music.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI",
                "看这个 https://www.youtube.com/channel/UCDPM_n1atn2ijUwHd0NNRQw 不错"
            )
        ) {
            val content = catalog.openLink(link)
            println("$link -> ${content?.song?.run { "$title - $artist" } ?: content?.collection?.key}")
            assertNotNull(content, link)
        }
        assertEquals(null, catalog.openLink("随便一段话 https://example.com"))
    }

    @Test
    fun qrCodesAreIssuedAndWaitForAScan() = live("qr") {
        for (source in listOf(NeteaseQrSource(http), BiliQrSource(http))) {
            val code = source.create()
            val answer = source.check(code)
            println("${source::class.simpleName}: content=${code.content.length} chars ${code.content.take(40)} answer=$answer")
            assertEquals(QrAnswer.Waiting, answer)
        }
    }

    @Test
    fun youtubeHomeHasShelves() = live("youtube home") {
        val first = catalog.youtubeHome(null)
        fun show(page: FeedPage) = page.sections.forEach { shelf ->
            println("  ${shelf.title}: songs=${shelf.songs.size} ${shelf.songs.firstOrNull()?.run { "$title - $artist" }} pages=${shelf.collections.size} ${shelf.collections.take(2).map { "${it.kind} ${it.title}" }}")
        }
        show(first)
        println("  notice: ${first.notice}")
        assertTrue(first.sections.isNotEmpty() || first.notice != null)
        first.next?.let { show(catalog.youtubeHome(it)) }
    }
}
