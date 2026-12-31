package moe.ouom.neriplayer.kmp

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.kmp.app.NeteaseLikes
import moe.ouom.neriplayer.kmp.app.planLikes
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteaseLogin
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport

class NeteaseLikesTest {
    private var clock = 1_790_000_000_000L
    private val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())) { clock++ }
    private val store = LibraryStore(context)

    /** 网易云那边的红心；请求内容是加密的，写入后变成什么样由测试给出 */
    private var liked = listOf<Int>()
    private var afterUpload: List<Int>? = null
    /** 接下来几次读红心都回空表 */
    private var emptyAnswers = 0
    private var damaged: String? = null
    private var addCode = 200
    private var likeCode = 200
    private var known = 1..100
    /** 每收到一个请求先做这个 */
    private var onRequest: (String) -> Unit = {}
    private val http = FakeHttp { request ->
        onRequest(request.url)
        when {
            "/song/like/get" in request.url -> """{"code":200,"ids":${damaged ?: if (emptyAnswers-- > 0) emptyList() else liked}}"""
            "/song/detail" in request.url -> known.joinToString(",", """{"code":200,"songs":[""", "]}") { """{"id":$it,"name":"歌$it","ar":[],"al":{}}""" }
            "/manipulate/tracks" in request.url -> {
                if (addCode == 200) liked = afterUpload ?: liked
                """{"code":$addCode,"message":"不行"}"""
            }
            "/radio/like" in request.url -> """{"code":$likeCode}"""
            "/playlist/detail" in request.url -> """{"code":200,"playlist":{"trackIds":[{"id":1},{"id":2}]}}"""
            else -> """{"code":200}"""
        }
    }
    private val transport = NeteaseTransport(http)
    private var login: NeteaseLogin? = runBlocking { signIn(7) }
    private var target = FavoriteTarget.BOTH
    private val likes = open()

    private fun open() = NeteaseLikes(store, NeteaseApi(transport), NeteaseLibrary(transport), login = { login }, likedPlaylist = { "99" }, target = { target }) {}

    private suspend fun signIn(user: Long): NeteaseLogin {
        transport.setCookies(mapOf("MUSIC_U" to "account-$user", "__csrf" to "0"))
        return NeteaseLogin(user, checkNotNull(transport.pin()))
    }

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
        val afterRetry = sent("/manipulate/tracks")
        assertTrue(afterRetry > before)
        assertEquals(setOf(1, 2), local())
        login = signIn(8)
        likes.sync(retrySkipped = false)
        assertTrue(sent("/manipulate/tracks") > afterRetry, "上一个账号不收的，换了人要重新试")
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

    /** 换账号时登录凭据先换，账号信息要等问过平台才换，这一小段里两边对不上 */
    @Test
    fun switchingAccountsStopsTheSyncOfTheOldOne() = runTest {
        store.ensureFavorites()
        known = 1..3
        like(1, 2, 3)
        liked = listOf(1, 2, 3)
        likes.sync(retrySkipped = false)
        for (id in 1..3) store.setFavorite(song("$id"), false)
        var next: NeteaseLogin? = null
        onRequest = { url -> if ("/radio/like" in url && next == null) next = runBlocking { signIn(8) } }
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { likes.sync(retrySkipped = false) }.kind)
        assertEquals(1, sent("/radio/like"), "后面两首不能在新账号里取消")

        // 凭据已经是新账号的，账号信息还是旧的：什么都不读也不改
        val before = http.requests.size
        like(5)
        assertFailsWith<NeriException> { likes.sync(retrySkipped = false) }
        assertFailsWith<NeriException> { likes.setLiked(5, true) }
        assertFailsWith<NeriException> { likes.setCloudOnly(5, true) }
        assertFailsWith<NeriException> { likes.loadCloud() }
        assertEquals(before, http.requests.size)
        assertEquals(setOf(5), local())

        // 新账号从头开始，旧账号没做完的不算到它头上
        store.setFavorite(song("5"), false)
        login = next
        likes.sync(retrySkipped = false)
        assertEquals(1, sent("/radio/like"))
        assertEquals(setOf(1, 2, 3), local())

        // 换回来以后接着做完
        for (id in 1..3) store.setFavorite(song("$id"), false)
        liked = listOf(2, 3)
        login = signIn(7)
        assertEquals(2, likes.sync(retrySkipped = false).removed)
        assertEquals(3, sent("/radio/like"))
    }

    /** 正在等歌曲信息时退出了，或者关掉了同步：本机的收藏不能再跟着变 */
    @Test
    fun leavingDuringTheSyncLeavesTheDeviceAlone() = runTest {
        store.ensureFavorites()
        known = 3..3
        like(1, 2)
        liked = listOf(1, 2)
        likes.sync(retrySkipped = false)
        liked = listOf(1, 3)
        val signedIn = login
        onRequest = { if ("/song/detail" in it) login = null }
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { likes.sync(retrySkipped = false) }.kind)
        assertEquals(setOf(1, 2), local())
        login = signedIn
        onRequest = { if ("/song/detail" in it) target = FavoriteTarget.LOCAL }
        assertFailsWith<CancellationException> { likes.sync(retrySkipped = false) }
        assertEquals(setOf(1, 2), local())
        onRequest = {}
        target = FavoriteTarget.BOTH
        likes.sync(retrySkipped = false)
        assertEquals(setOf(1, 3), local(), "再打开以后接着做")
    }

    /** 断着网取消又点亮，最后是亮着的，联网以后要带到网易云，不能反过来把本机的灭掉 */
    @Test
    fun aHeartLitAgainOfflineIsKept() = runTest {
        store.ensureFavorites()
        known = 1..1
        liked = listOf(1)
        likes.sync(retrySkipped = false)
        likeCode = 500
        for (isLiked in listOf(true, false, true)) {
            store.setFavorite(song("5"), isLiked)
            assertFailsWith<NeriException> { likes.setLiked(5, isLiked) }
        }
        likeCode = 200
        afterUpload = listOf(5, 1)
        likes.sync(retrySkipped = false)
        assertEquals(setOf(1, 5) to listOf(5, 1), local() to liked)
    }

    /** 名单里有一项读不出来时宁可不同步，少读的那首会被当成用户取消了 */
    @Test
    fun aDamagedListIsNotTakenForRemovals() = runTest {
        store.ensureFavorites()
        known = 1..9
        like(1, 2, 3)
        liked = listOf(1, 2, 3)
        likes.sync(retrySkipped = false)
        damaged = "[1,null,3]"
        assertEquals(ErrorKind.BAD_RESPONSE, assertFailsWith<NeriException> { likes.sync(retrySkipped = false) }.kind)
        assertEquals(setOf(1, 2, 3), local())
    }

    /** 登录失效时整批一起停，不拆成一首首去试 */
    @Test
    fun anExpiredLoginIsNotTriedSongBySong() = runTest {
        for (code in listOf(301, 302, 50000005)) {
            addCode = code
            val before = sent("/manipulate/tracks")
            assertEquals(20, likes.addSongs((11..30).map { song("$it") }, "99").failed)
            assertEquals(1, sent("/manipulate/tracks") - before, "$code")
        }
    }

    @Test
    fun copyingSkipsWhatIsAlreadyThere() = runTest {
        val report = likes.addSongs(songs(4) + song("1").copy(platform = moe.ouom.neriplayer.kmp.model.Platform.BILIBILI), playlistId = "55")
        assertEquals(listOf(5, 2, 2, 1, 0), listOf(report.total, report.added, report.existing, report.unsupported, report.failed))
        addCode = 502
        assertEquals(2 to "不行", likes.addSongs(songs(4), "").let { it.failed to it.reason })
    }

    /** 播客的一期不是曲库里的歌，放不进歌单 */
    @Test
    fun copyingLeavesEpisodesOut() = runTest {
        val report = likes.addSongs(songs(3) + episode(9), playlistId = "55")
        assertEquals(listOf(4, 1, 2, 1), listOf(report.total, report.added, report.existing, report.unsupported))
        assertEquals(1, likes.addSongs(listOf(episode(9)), playlistId = "55").unsupported)
        assertEquals(1, sent("/manipulate/tracks"))
    }

    /** 用户改过播客名字的，也不能当成歌放进去 */
    @Test
    fun copyingLeavesRenamedEpisodesOut() = runTest {
        val renamed = SongEditStore(context).save(episode(9), SongEdit(artist = "我起的名字"))
        assertFalse(renamed.isEpisode)
        assertEquals(1, likes.addSongs(listOf(renamed), playlistId = "55").unsupported)
        assertEquals(0, sent("/manipulate/tracks"))
    }

    @Test
    fun episodesAreNeverUploaded() = runTest {
        store.ensureFavorites()
        like(1)
        store.setFavorite(episode(8), true)
        store.setFavorite(SongEditStore(context).save(episode(9), SongEdit(artist = "我起的名字")), true)
        afterUpload = listOf(1)
        val report = likes.sync(retrySkipped = false)
        assertEquals(listOf(1, 0, 0), listOf(report.added, report.skipped, report.pending), "只传了普通歌曲")
        assertEquals(setOf(1, 8, 9), local())
        likes.sync(retrySkipped = true)
        assertEquals(1, sent("/manipulate/tracks"))
    }

    @Test
    fun episodesStayWhenNeteaseDropsThem() = runTest {
        store.ensureFavorites()
        for (id in 1..30) store.setFavorite(episode(id), true)
        like(40, 41)
        liked = (1..30) + listOf(40, 41)
        likes.sync(retrySkipped = false)
        liked = listOf(41)
        assertEquals(1, likes.sync(retrySkipped = false).removed)
        assertEquals((1..30).toSet() + 41, local(), "普通歌曲照旧跟着取消")
        // 网易云那边只剩过一首歌，单集不能让它被当成出错的空表
        liked = emptyList()
        likes.sync(retrySkipped = false)
        assertEquals((1..30).toSet(), local())
        assertEquals(0, sent("/manipulate/tracks") + sent("/radio/like"))
    }

    /** 以前的版本把单集发到过网易云：不去动它，直到用户在本机取消红心 */
    @Test
    fun anOldCopyGoesAwayWithTheHeart() = runTest {
        store.ensureFavorites()
        store.setFavorite(episode(2), true)
        known = 1..1
        liked = listOf(1, 2)
        likes.sync(retrySkipped = false)
        likes.sync(retrySkipped = false)
        assertEquals(setOf(1, 2), local())
        assertEquals(0, sent("/radio/like"))

        store.setFavorite(episode(2), false)
        assertEquals(1, likes.sync(retrySkipped = false).removed)
        assertEquals(1, sent("/radio/like"))
        assertEquals(setOf(1), local(), "不能又拉回来")
    }

    /** 还没对齐过就取消了，或者当时没取消成 */
    @Test
    fun anUnfinishedWithdrawalIsPickedUpByTheNextSync() = runTest {
        store.ensureFavorites()
        known = 1..1
        liked = listOf(1, 2)
        likes.withdraw(2)
        assertEquals(0, http.requests.size, "没见过网易云有它，不用联网")
        assertEquals(1, likes.sync(retrySkipped = false).removed)
        assertEquals(1, sent("/radio/like"))
        assertEquals(setOf(1), local())

        store.setFavorite(episode(3), true)
        liked = listOf(1, 3)
        likes.sync(retrySkipped = false)
        store.setFavorite(episode(3), false)
        likeCode = 500
        assertFailsWith<NeriException> { likes.withdraw(3) }
        likeCode = 200
        assertEquals(1, likes.sync(retrySkipped = false).removed)
        assertEquals(setOf(1), local())

        login = null
        likes.withdraw(4)
    }

    /** 从没发到网易云的单集，点亮又取消多少次都不能挡住别的歌同步 */
    @Test
    fun withdrawalsDoNotBlockAnEmptyAccount() = runTest {
        store.ensureFavorites()
        for (id in 11..40) likes.withdraw(id.toLong())
        like(1)
        afterUpload = listOf(1)
        assertEquals(1, likes.sync(retrySkipped = false).added)
        assertEquals(0, sent("/radio/like"))
        // 上次的空表要是读错了，单集其实还在，也不能拉回来
        liked = listOf(1, 11)
        assertEquals(1, likes.sync(retrySkipped = false).removed)
        assertEquals(setOf(1), local())
        // 确认网易云没有的不再记着，以后在网页上收藏的照常拉回来
        known = 12..12
        liked = listOf(1, 12)
        likes.sync(retrySkipped = false)
        assertEquals(setOf(1, 12), local())
    }

    /** 两边都有过的单集，断网时一口气取消，后来补上了或者在网页上清空了，都不能挡住同步 */
    @Test
    fun oldCopiesThatAreGoneDoNotBlockTheSync() = runTest {
        store.ensureFavorites()
        for (isFinishedInCloudOnly in listOf(true, false)) {
            val ids = (11..40).toList()
            ids.forEach { store.setFavorite(episode(it), true) }
            liked = ids
            likes.sync(retrySkipped = false)
            likeCode = 500
            for (id in ids) {
                store.setFavorite(episode(id), false)
                assertFailsWith<NeriException> { likes.withdraw(id.toLong()) }
            }
            likeCode = 200
            if (isFinishedInCloudOnly) {
                likes.loadCloud()
                assertEquals(emptySet(), likes.cloudKeys())
            }
            liked = emptyList()
            afterUpload = listOf(1)
            like(1)
            assertEquals(1, likes.sync(retrySkipped = false).added, "补上了：$isFinishedInCloudOnly")
            assertEquals(setOf(1), local())
        }
    }

    /** 只收藏到网易云时没有两边的同步，没取消成的在重新读账号时补上 */
    @Test
    fun cloudOnlyFinishesTheWithdrawalsToo() = runTest {
        store.ensureFavorites()
        liked = listOf(1, 2, 3, 4)
        likes.withdraw(2)
        likes.withdraw(3)
        likes.withdraw(9)
        store.setFavorite(episode(3), true)
        likeCode = 500
        likes.loadCloud()
        assertEquals((1..4).map { "netease:$it" }.toSet(), likes.cloudKeys(), "没取消成，红心照样要读出来")
        likeCode = 200
        likes.loadCloud()
        assertEquals(setOf("netease:1", "netease:3", "netease:4"), likes.cloudKeys(), "又点亮了的不取消")
        val requests = sent("/radio/like")
        likes.loadCloud()
        assertEquals(requests, sent("/radio/like"), "做完就不再记着")
    }

    /** 同步要传一批歌，传的时候用户又点亮了刚取消的那首 */
    @Test
    fun aHeartLitAgainDuringTheSyncIsKept() = runTest {
        store.ensureFavorites()
        like(1, 2)
        liked = listOf(1, 2)
        likes.sync(retrySkipped = false)
        store.setFavorite(song("2"), false)
        like(5)
        afterUpload = listOf(1, 2, 5)
        onRequest = { url -> if ("/manipulate/tracks" in url) runBlocking { store.setFavorite(song("2"), true) } }
        val report = likes.sync(retrySkipped = false)
        assertEquals(listOf(1, 0, 0, 0), listOf(report.added, report.removed, report.skipped, report.pending))
        assertEquals(0, sent("/radio/like"))
        assertEquals(setOf(1, 2, 5), local())
    }

    /** 一首首取消到一半，用户改成了只收藏到本机 */
    @Test
    fun removalsStopWhenHeartsAreNoLongerMirrored() = runTest {
        store.ensureFavorites()
        like(1, 2, 3)
        liked = listOf(1, 2, 3)
        likes.sync(retrySkipped = false)
        for (id in 1..3) store.setFavorite(song("$id"), false)
        onRequest = { if ("/radio/like" in it) target = FavoriteTarget.LOCAL }
        assertFailsWith<CancellationException> { likes.sync(retrySkipped = false) }
        assertEquals(1, sent("/radio/like"))
    }

    /** 点了红心还没轮到它，这时换了账号 */
    @Test
    fun aTapIsNotCarriedIntoAnotherAccount() = runTest {
        store.ensureFavorites()
        assertFailsWith<CancellationException> { likes.setLiked(1, liked = false, owner = 8) }
        assertFailsWith<CancellationException> { likes.setCloudOnly(1, liked = false, owner = 8) }
        likes.withdraw(1, owner = 8)
        assertEquals(0, http.requests.size)
        likes.setLiked(1, liked = false, owner = 7)
        assertEquals(1, sent("/radio/like"))
    }

    @Test
    fun anExpiredLoginIsNotAskedForEveryBatch() = runTest {
        store.ensureFavorites()
        like(*(1..120).toList().toIntArray())
        addCode = 302
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { likes.sync(retrySkipped = false) }.kind)
        assertEquals(1, sent("/manipulate/tracks"))
        assertEquals(120, local().size)

        // 不是网易云不收这些歌，同一个人重新登录以后要接着传
        addCode = 200
        afterUpload = (1..120).toList()
        assertEquals(120, likes.sync(retrySkipped = false).added)
    }

    /** 上一版记下的照样算数：见过的少了是在网易云取消的，没取消成的接着取消 */
    @Test
    fun recordsOfTheLastReleaseStillCount() = runTest {
        store.ensureFavorites()
        known = 1..4
        like(1, 2)
        store.setValue("netease_shared_likes_7", "1,2,4")
        store.setValue("netease_withdrawn_likes_7", "4")
        liked = listOf(2, 4)
        likes.sync(retrySkipped = false)
        assertEquals(setOf(2), local())
        assertEquals(1, sent("/radio/like"))
        assertEquals(0, sent("/manipulate/tracks"))
    }

    /** 点赞的回答先到，名单晚一点才有它。没在名单里见过就记成两边都有的话，下次会当成在网易云取消了 */
    @Test
    fun aLikeThatIsNotListedYetIsKept() = runTest {
        store.ensureFavorites()
        known = 1..1
        like(1)
        liked = listOf(1)
        likes.sync(retrySkipped = false)
        for (code in listOf(200, 502)) {
            likeCode = code
            like(2)
            likes.setLiked(2, true)
            likes.sync(retrySkipped = false)
            assertEquals(setOf(1, 2), local(), "$code")
        }
        liked = listOf(2, 1)
        likes.sync(retrySkipped = false)
        liked = listOf(1)
        likes.sync(retrySkipped = false)
        assertEquals(setOf(1), local(), "在名单里见过以后，少了就是取消了")
    }

    /** 名单里还没有它的时候本机又取消了，等它出现了要接着去网易云取消 */
    @Test
    fun aLikeListedLateIsStillTakenBack() = runTest {
        store.ensureFavorites()
        known = 1..2
        liked = listOf(1)
        likes.sync(retrySkipped = false)
        like(2)
        likes.setLiked(2, true)
        store.setFavorite(song("2"), false)
        liked = listOf(2, 1)
        assertEquals(1, likes.sync(retrySkipped = false).removed)
        assertEquals(setOf(1), local())
    }

    /** 断着网在本机取消过，之后又直接在网易云点亮：单首、整批、同步到“我喜欢的音乐”都算又要了，不能再去取消 */
    @Test
    fun aHeartLitInNeteaseOverridesAnOldRemoval() = runTest {
        store.ensureFavorites()
        known = 1..2
        val lightings = listOf<suspend () -> Unit>(
            { likes.setCloudOnly(2, true) }, { likes.likeAllCloudOnly(listOf(2L), null) }, { likes.addSongs(listOf(song("2")), "") }
        )
        for ((index, light) in lightings.withIndex()) {
            liked = listOf(1, 2)
            likes.sync(retrySkipped = false)
            store.setFavorite(song("2"), false)
            likeCode = 500
            assertFailsWith<NeriException> { likes.setLiked(2, false) }
            likeCode = 200
            light()
            assertEquals(0, likes.sync(retrySkipped = false).removed, "$index")
            assertEquals(setOf(1, 2), local(), "$index")
        }
    }

    /** 想再点亮却没点成的，以前的取消还作数，下次同步要接着去取消，不能又拉回本机 */
    @Test
    fun aFailedCopyLeavesAnOldRemovalInPlace() = runTest {
        store.ensureFavorites()
        like(1)
        known = 3..3
        val failures = listOf<suspend () -> Unit>(
            {
                onRequest = { if ("/playlist/detail" in it) throw NeriException(ErrorKind.OFFLINE, "no network") }
                assertFailsWith<NeriException> { likes.addSongs(listOf(song("3")), "") }
                onRequest = {}
            },
            { assertEquals(1, likes.addSongs(listOf(song("3")), "").failed) },
            { likes.likeAllCloudOnly(listOf(3), 7) }
        )
        for ((index, fail) in failures.withIndex()) {
            addCode = 200
            liked = listOf(1, 3)
            likes.sync(retrySkipped = true)
            assertEquals(setOf(1, 3), local(), "$index")
            store.setFavorite(song("3"), false)
            likeCode = 500
            assertFailsWith<NeriException> { likes.setLiked(3, false) }
            likeCode = 200
            addCode = 502
            liked = listOf(1)
            fail()
            liked = listOf(1, 3)
            assertEquals(1, likes.sync(retrySkipped = false).removed, "$index")
            assertEquals(setOf(1), local(), "$index")
            // 网易云那边真的没有了
            liked = listOf(1)
            likes.sync(retrySkipped = false)
        }
    }

    /** 批量收藏传到一半被打断，已经收下的那一批撤销时也要取消，不能等同步又加回本机 */
    @Test
    fun whatAnInterruptedUploadSentIsStillTakenBack() = runTest {
        store.ensureFavorites()
        known = 121..121
        liked = listOf(121)
        likes.sync(retrySkipped = false)
        val batch = (1L..120L).toSet()
        likes.prepareBatch(batch, 7)
        like(*(1..120).toList().toIntArray())
        onRequest = { if ("/manipulate/tracks" in it) target = FavoriteTarget.LOCAL }
        assertFailsWith<CancellationException> { likes.sync(retrySkipped = false) }
        onRequest = {}
        target = FavoriteTarget.BOTH
        for (id in batch) store.setFavorite(song("$id"), false)
        likes.withdrawLater(batch, 7)
        liked = (1..121).toList()
        // 没传到的那些本来就不在网易云，读不到信息，不会加回来
        known = IntRange.EMPTY
        assertEquals(50, likes.sync(retrySkipped = false).removed, "只传成了第一批的五十首")
    }

    /** 那边其实收下了，只是回答说忙或者没等到。撤销时也要取消，不能当成别处点亮的又加回本机 */
    @Test
    fun anUploadWithoutAClearAnswerIsStillTakenBack() = runTest {
        store.ensureFavorites()
        known = 3..3
        liked = listOf(3)
        likes.sync(retrySkipped = false)
        likes.prepareBatch(setOf(1L), 7)
        like(1)
        addCode = 503
        onRequest = { if ("/manipulate/tracks" in it) liked = listOf(1, 3) }
        likes.sync(retrySkipped = false)
        onRequest = {}
        known = 1..1
        store.setFavorite(song("1"), false)
        likes.withdrawLater(setOf(1L), 7)
        assertEquals(1, likes.sync(retrySkipped = false).removed)
        assertEquals(setOf(3), local())
    }

    /** 名单更新之前应用重开过，本机取消了的一样要接着去网易云取消 */
    @Test
    fun aLikeListedAfterARestartIsStillTakenBack() = runTest {
        store.ensureFavorites()
        known = 1..2
        liked = listOf(1)
        likes.sync(retrySkipped = false)
        like(2)
        likes.setLiked(2, true)
        store.setFavorite(song("2"), false)
        liked = listOf(2, 1)
        val reopened = open()
        assertEquals(1, reopened.sync(retrySkipped = false).removed)
        assertEquals(setOf(1), local())
        // 记号用完就清掉，以后在网易云重新点亮的照常拉回本机
        liked = listOf(1)
        reopened.sync(retrySkipped = false)
        liked = listOf(2, 1)
        reopened.sync(retrySkipped = false)
        assertEquals(setOf(1, 2), local())
    }

    /** 传别的歌时它才出现在名单里，这时还没去取消，记号要留到下次 */
    @Test
    fun aLikeListedDuringAnUploadIsStillTakenBack() = runTest {
        store.ensureFavorites()
        known = 1..3
        liked = listOf(1)
        likes.sync(retrySkipped = false)
        like(2)
        likes.setLiked(2, true)
        store.setFavorite(song("2"), false)
        like(3)
        afterUpload = listOf(3, 2, 1)
        likes.sync(retrySkipped = false)
        assertEquals(1, likes.sync(retrySkipped = false).removed)
        assertEquals(setOf(1, 3), local())
    }

    /** 改成只收藏到网易云以后取消过、又点亮了的，换回两边一致时不能照以前的记号去取消 */
    @Test
    fun anOldLikeDoesNotCancelANewOne() = runTest {
        store.ensureFavorites()
        known = 1..2
        val relight = listOf<suspend () -> Unit>(
            { likes.setCloudOnly(2, true) }, { likes.likeAllCloudOnly(listOf(2), 7) },
            // 先补上没取消成的，再在别的设备上点亮
            { likes.withdraw(2); liked = listOf(1, 2); likes.loadCloud() }
        )
        for ((index, act) in relight.withIndex()) {
            target = FavoriteTarget.BOTH
            liked = listOf(1)
            likes.sync(retrySkipped = false)
            like(2)
            likes.setLiked(2, true)
            store.setFavorite(song("2"), false)
            target = FavoriteTarget.NETEASE
            afterUpload = listOf(2, 1)
            act()
            liked = listOf(2, 1)
            target = FavoriteTarget.BOTH
            likes.sync(retrySkipped = false)
            assertEquals(setOf(1, 2), local(), "$index")
        }
    }

    /** 传到一半改成了只收藏到本机：剩下的几批、重试和单首补救都不能再发 */
    @Test
    fun switchingOffStopsTheRestOfTheUpload() = runTest {
        store.ensureFavorites()
        like(*(1..120).toList().toIntArray())
        onRequest = { if ("/manipulate/tracks" in it) target = FavoriteTarget.LOCAL }
        for (code in listOf(200, 405, 524)) {
            target = FavoriteTarget.BOTH
            addCode = code
            if (code == 524) for (id in 2..120) store.setFavorite(song("$id"), false)
            val before = sent("/manipulate/tracks")
            assertFailsWith<CancellationException>("$code") { likes.sync(retrySkipped = false) }
            assertEquals(1, sent("/manipulate/tracks") - before, "$code")
        }
        assertEquals(0, sent("/radio/like"))
        assertEquals(setOf(1), local())
    }

    /** 不带到网易云以后取消的单集，等哪天又带了再去取消 */
    @Test
    fun aWithdrawalWaitsWhileHeartsStayOnThisDevice() = runTest {
        store.ensureFavorites()
        store.setFavorite(episode(2), true)
        known = 1..1
        liked = listOf(1, 2)
        likes.sync(retrySkipped = false)
        target = FavoriteTarget.LOCAL
        store.setFavorite(episode(2), false)
        likes.withdraw(2)
        assertEquals(0, sent("/radio/like"))
        target = FavoriteTarget.BOTH
        assertEquals(1, likes.sync(retrySkipped = false).removed)
        assertEquals(setOf(1), local())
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
