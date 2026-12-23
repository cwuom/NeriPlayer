package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.app.NeteaseLikes
import moe.ouom.neriplayer.kmp.app.planLikes
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport

class NeteaseLikesTest {
    private var clock = 1_790_000_000_000L
    private val store = LibraryStore(LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())) { clock++ })

    /** 网易云那边的红心；请求内容是加密的，写入后变成什么样由测试给出 */
    private var liked = listOf<Int>()
    private var afterUpload: List<Int>? = null
    /** 接下来几次读红心都回空表 */
    private var emptyAnswers = 0
    private var addCode = 200
    private var known = 1..100
    private val http = FakeHttp { request ->
        when {
            "/song/like/get" in request.url -> """{"code":200,"ids":${if (emptyAnswers-- > 0) emptyList() else liked}}"""
            "/song/detail" in request.url -> known.joinToString(",", """{"code":200,"songs":[""", "]}") { """{"id":$it,"name":"歌$it","ar":[],"al":{}}""" }
            "/manipulate/tracks" in request.url -> {
                if (addCode == 200) liked = afterUpload ?: liked
                """{"code":$addCode,"message":"不行"}"""
            }
            "/radio/like" in request.url -> """{"code":200}"""
            "/playlist/detail" in request.url -> """{"code":200,"playlist":{"trackIds":[{"id":1},{"id":2}]}}"""
            else -> """{"code":200}"""
        }
    }
    private val transport = NeteaseTransport(http)
    private val likes = NeteaseLikes(store, NeteaseApi(transport), NeteaseLibrary(transport), userId = { 7L }, likedPlaylist = { "99" }) {}

    private suspend fun local() = store.favoriteKeys().map { it.substringAfter(':').toInt() }.toSet()
    private suspend fun like(vararg ids: Int) = ids.forEach { store.setFavorite(song(it.toString()), true) }
    private fun sent(path: String) = http.requests.count { path in it.url }

    @Test
    fun onlySongsSeenOnBothSidesCountAsRemoved() {
        val plan = planLikes(local = setOf(1, 2, 3), remote = setOf(3, 4, 5), shared = setOf(2, 3, 4))
        assertEquals(setOf(5L), plan.addLocal)
        assertEquals(setOf(2L), plan.removeLocal)
        assertEquals(setOf(1L), plan.addRemote)
        assertEquals(setOf(4L), plan.removeRemote)
    }

    @Test
    fun theFirstSyncMergesAndLaterOnesFollowRemovals() = runTest {
        store.ensureFavorites()
        known = 3..4
        like(1, 2)
        liked = listOf(4, 3, 2)
        afterUpload = listOf(1, 4, 3, 2)
        val first = likes.sync(retrySkipped = false)
        assertEquals(setOf(1, 2, 3, 4), local())
        assertEquals(3 to 0, first.added to first.skipped)
        liked = listOf(1, 4, 2)
        likes.sync(retrySkipped = false)
        assertEquals(setOf(1, 2, 4), local(), "网易云取消的，本机跟着取消")
        store.setFavorite(song("4"), false)
        assertEquals(1, likes.sync(retrySkipped = false).removed)
        assertEquals(1, sent("/radio/like"))
    }

    @Test
    fun rejectedSongsStayLocalAndAreNotRetriedEveryTime() = runTest {
        store.ensureFavorites()
        like(1)
        liked = listOf(2)
        known = 2..2
        addCode = 502
        val report = likes.sync(retrySkipped = false)
        assertEquals(setOf(1, 2), local())
        assertEquals(1 to "不行", report.skipped to report.reason)
        val before = sent("/manipulate/tracks")
        likes.sync(retrySkipped = false)
        assertEquals(before, sent("/manipulate/tracks"))
        likes.sync(retrySkipped = true)
        assertTrue(sent("/manipulate/tracks") > before)
        assertEquals(setOf(1, 2), local())
    }

    @Test
    fun anEmptyAnswerDoesNotWipeTheLibrary() = runTest {
        store.ensureFavorites()
        like(*(1..30).toList().toIntArray())
        liked = (1..30).toList()
        likes.sync(retrySkipped = false)
        liked = emptyList()
        assertEquals(ErrorKind.BAD_RESPONSE, assertFailsWith<NeriException> { likes.sync(retrySkipped = false) }.kind)
        assertEquals(30, local().size)
    }

    @Test
    fun aShortListIsAskedTwiceBeforeItCountsAsEmptied() = runTest {
        store.ensureFavorites()
        like(1, 2, 3)
        liked = listOf(1, 2, 3)
        likes.sync(retrySkipped = false)
        emptyAnswers = 1
        likes.sync(retrySkipped = false)
        assertEquals(setOf(1, 2, 3), local(), "偶尔回一次空表不算")
        emptyAnswers = 2
        likes.sync(retrySkipped = false)
        assertEquals(emptySet(), local(), "两次都是空的，就是真的取消完了")
    }

    @Test
    fun copyingSkipsWhatIsAlreadyThere() = runTest {
        val report = likes.addSongs(songs(4) + song("1").copy(platform = moe.ouom.neriplayer.kmp.model.Platform.BILIBILI), playlistId = "55")
        assertEquals(listOf(5, 2, 2, 1, 0), listOf(report.total, report.added, report.existing, report.unsupported, report.failed))
        addCode = 502
        assertEquals(2 to "不行", likes.addSongs(songs(4), "").let { it.failed to it.reason })
    }

    /** 只收藏到网易云时，红心看账号里的，本机的收藏不动 */
    @Test
    fun cloudOnlyHeartsLeaveTheDeviceAlone() = runTest {
        store.ensureFavorites()
        like(1)
        liked = listOf(2, 3)
        likes.loadCloud()
        assertEquals(setOf("netease:2", "netease:3"), likes.cloudKeys())
        likes.setCloudOnly(5, true)
        likes.setCloudOnly(2, false)
        assertEquals(setOf("netease:3", "netease:5"), likes.cloudKeys())
        assertEquals(2, sent("/radio/like"))
        assertEquals(setOf(1), local())
    }

    /** 启动时断着网没读到账号里的收藏，之后点一首也不能把别的红心灭掉 */
    @Test
    fun cloudOnlyHeartsAreReadBeforeTheFirstChange() = runTest {
        store.ensureFavorites()
        liked = listOf(2, 3)
        likes.setCloudOnly(5, true)
        assertEquals(setOf("netease:2", "netease:3", "netease:5"), likes.cloudKeys())
    }
}
