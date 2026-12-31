package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.kmp.app.FavoritesAdded
import moe.ouom.neriplayer.kmp.app.HeartKeeper
import moe.ouom.neriplayer.kmp.app.NeteaseLikes
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.PlaylistHistory
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteaseLogin
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport

class HeartKeeperTest {
    private var clock = 1_790_000_000_000L
    private val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher())) { clock++ }
    private val store = LibraryStore(context)
    private val edits = SongEditStore(context)
    private var liked = emptyList<Int>()
    private var likeCode = 200
    /** 每次读网易云的红心之前先做这个 */
    private var beforeAnswer: () -> Unit = {}
    /** 每次改网易云的红心之前先做这个 */
    private var beforeLike: () -> Unit = {}
    /** 批量上传以后网易云的名单，为空时收下了却还没列出来 */
    private var afterUpload: List<Int>? = null
    private val http = FakeHttp { request ->
        if ("/manipulate/tracks" in request.url) liked = afterUpload ?: liked
        if ("/radio/like" in request.url) beforeLike()
        if ("/song/like/get" in request.url) beforeAnswer()
        if ("/song/like/get" in request.url) """{"code":200,"ids":$liked}""" else """{"code":$likeCode}"""
    }
    private val transport = NeteaseTransport(http)
    private var login: NeteaseLogin? = runBlocking {
        transport.setCookies(mapOf("MUSIC_U" to "account", "__csrf" to "0"))
        NeteaseLogin(7, checkNotNull(transport.pin()))
    }
    private val likes: NeteaseLikes =
        NeteaseLikes(store, NeteaseApi(transport), NeteaseLibrary(transport), login = { login }, likedPlaylist = { "99" }, target = { hearts.target }, unsettled = { hearts.unsettledIds() }) { hearts.refresh() }
    private val hearts: HeartKeeper = HeartKeeper(store, edits, { likes }, isSignedIn = { true }, account = { login?.userId })

    private fun isLit(song: Song) = hearts.shown.value.contains(song)
    private fun likeRequests() = http.requests.count { "/radio/like" in it.url }

    private suspend fun choose(target: FavoriteTarget) {
        store.ensureFavorites()
        hearts.target = target
        if (target == FavoriteTarget.NETEASE) likes.loadCloud() else hearts.refresh()
    }

    @Test
    fun episodeHeartsNeverLeaveTheDevice() = runTest {
        val renamed = edits.save(episode(4), SongEdit(artist = "我起的名字"))
        for (target in FavoriteTarget.entries) {
            choose(target)
            // 每首点两遍：第一遍取消时留下的记号，不能让第二遍以为网易云有它
            for (song in listOf(episode(3), renamed, episode(3), renamed)) {
                hearts.set(song, true)
                assertTrue(isLit(song), "$target")
                assertTrue(song.key in store.favoriteKeys(), "$target")
                hearts.refresh()
                assertTrue(isLit(song), "$target，重新读过以后")
                hearts.set(song, false)
                assertFalse(isLit(song), "$target")
                assertFalse(song.key in store.favoriteKeys(), "$target")
            }
        }
        assertEquals(0, likeRequests())
    }

    /** 以前只收藏到网易云，单集只存在账号里。不去动它，红心也不看它 */
    @Test
    fun anEpisodeInTheAccountDoesNotLightTheHeart() = runTest {
        liked = listOf(1, 2)
        choose(FavoriteTarget.NETEASE)
        assertTrue(isLit(song("1")))
        assertFalse(isLit(episode(2)))

        hearts.set(episode(2), true)
        assertTrue(isLit(episode(2)))
        assertEquals(0, likeRequests())

        hearts.set(episode(2), false)
        assertFalse(isLit(episode(2)))
        assertEquals(1, likeRequests(), "账号里那份跟着取消")
        assertTrue(isLit(song("1")))
        hearts.set(episode(2), true)
        hearts.set(episode(2), false)
        assertEquals(1, likeRequests(), "已经取消过了")
    }

    /** 改过播客名字以后样子像普通歌曲，规则还是单集的：第一下点的是点亮，不能去动账号里那份 */
    @Test
    fun aRenamedEpisodeInTheAccountIsStillAnEpisode() = runTest {
        liked = listOf(1, 2)
        choose(FavoriteTarget.NETEASE)
        val renamed = edits.save(episode(2), SongEdit(artist = "我起的名字"))
        assertFalse(renamed.isEpisode)
        assertFalse(isLit(renamed), "红心读过以后才改的名")

        hearts.set(renamed, true)
        assertEquals(setOf(episode(2).key) to 0, store.favoriteKeys() to likeRequests())
        val restored = edits.save(renamed, SongEdit())
        assertTrue(isLit(renamed) && isLit(restored), "名字改回去，红心还亮着")
        hearts.set(restored, false)
        assertFalse(isLit(renamed) || isLit(restored))
        assertEquals(emptySet<String>() to 1, store.favoriteKeys() to likeRequests())

        // 重新打开应用，改过的名字从数据库里读
        val reopened = SongEditStore(context)
        val saved = edits.save(episode(3), SongEdit(title = "新标题", artist = "我起的名字"))
        assertFalse(reopened.isEpisode(saved))
        reopened.loadRenamed()
        assertTrue(reopened.isEpisode(saved))
        assertEquals(saved, reopened.decorate(episode(3)))
    }

    /** 两边同步过的旧单集。从别的页面点进来时，歌的样子可能认不出是单集 */
    @Test
    fun removingAnOldHeartReachesTheAccount() = runTest {
        choose(FavoriteTarget.BOTH)
        store.setFavorite(episode(2), true)
        liked = listOf(2)
        likes.sync(retrySkipped = false)
        likeCode = 500
        assertFailsWith<NeriException> { hearts.set(song("2").copy(albumId = "5", album = "专辑"), false) }
        assertFalse(isLit(episode(2)), "本机已经取消，不退回去")
        assertEquals(emptySet(), store.favoriteKeys())
        likeCode = 200
        assertEquals(1, likes.sync(retrySkipped = false).removed)
        assertEquals(emptySet(), store.favoriteKeys())
    }

    /** 网很慢时连着点亮两首，都没成功就都要灭掉，成功的那首不受另一首影响 */
    @Test
    fun heartsLitTogetherAreTakenBackOneByOne() = runTest {
        choose(FavoriteTarget.NETEASE)
        likeCode = 500
        val both = listOf("1", "2").map { id -> async { runCatching { hearts.set(song(id), true) } } }
        assertTrue(both.awaitAll().all { it.isFailure })
        assertFalse(isLit(song("1")) || isLit(song("2")))

        likeCode = 200
        hearts.set(song("1"), true)
        likeCode = 500
        assertFailsWith<NeriException> { hearts.set(song("2"), true) }
        assertTrue(isLit(song("1")))
        assertFalse(isLit(song("2")))
        assertFailsWith<NeriException> { hearts.set(song("1"), false) }
        assertTrue(isLit(song("1")), "没取消成的还亮着")
    }

    /** 取消时要先查一遍收藏，点亮不用查，慢的那下不能最后才存 */
    @Test
    fun theLastOfTwoQuickTapsWins() = runTest {
        choose(FavoriteTarget.BOTH)
        hearts.set(song("1"), true)
        val before = likeRequests()
        listOf(false, true).map { async { hearts.set(song("1"), it) } }.awaitAll()
        assertEquals(setOf("netease:1"), store.favoriteKeys())
        assertTrue(isLit(song("1")))
        assertEquals(before + 1, likeRequests(), "只把最后的结果告诉网易云")
    }

    /** 只收藏到网易云时连点两下，第二下还在排队就退出了账号：不能改去动本机的红心，也不能把它显示成新的样子 */
    @Test
    fun aCloudHeartLeftWaitingDoesNotTouchTheDeviceAfterSigningOut() = runTest {
        store.ensureFavorites()
        store.setFavorite(song("1"), true)
        liked = listOf(1, 2)
        choose(FavoriteTarget.NETEASE)
        var isLitAfterSigningOut = false
        beforeLike = {
            beforeLike = {}
            login = null
            runBlocking { hearts.refresh() }
            isLitAfterSigningOut = isLit(song("1"))
        }
        val taps = listOf(false, false).map { async { runCatching { hearts.set(song("1"), it) } } }.awaitAll()
        assertTrue(isLitAfterSigningOut, "已经换回本机的红心，前一个账号里点的不算")
        assertTrue(taps.last().isFailure)
        assertEquals(setOf("netease:1"), store.favoriteKeys())
        assertTrue(isLit(song("1")))
        assertEquals(1, likeRequests())
    }

    /** 没有登录时点的红心还在排队，这时登录了另一个人：只动本机，不能记到那个人的账号里 */
    @Test
    fun aHeartTappedWhileSignedOutIsNotGivenToTheNextAccount() = runTest {
        choose(FavoriteTarget.NETEASE)
        var second: Job? = null
        beforeLike = {
            beforeLike = {}
            login = null
            hearts.target = FavoriteTarget.BOTH
            second = CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) { hearts.set(song("1"), true) }
            login = NeteaseLogin(8, checkNotNull(runBlocking { transport.pin() }))
        }
        runCatching { hearts.set(song("1"), true) }
        checkNotNull(second).join()
        assertEquals(setOf("netease:1") to 1, store.favoriteKeys() to likeRequests())
    }

    /** 点了还在排队，这时改成了只收藏到本机，就不能再改网易云 */
    @Test
    fun aWaitingHeartIsNotSentAfterSwitchingToThisDevice() = runTest {
        for (target in listOf(FavoriteTarget.BOTH, FavoriteTarget.NETEASE)) {
            choose(target)
            beforeLike = { hearts.target = FavoriteTarget.LOCAL }
            val before = likeRequests()
            listOf("1", "2").map { async { runCatching { hearts.set(song(it), true) } } }.awaitAll()
            beforeLike = {}
            assertEquals(1, likeRequests() - before, "$target")
            hearts.refresh()
            assertEquals(setOf("netease:1", "netease:2"), store.favoriteKeys(), "$target")
        }
    }

    /** 网易云那边取消了，同步正要跟着取消时用户又点亮它 */
    @Test
    fun aHeartTappedDuringASyncIsNotTakenAway() = runTest {
        choose(FavoriteTarget.BOTH)
        hearts.set(song("1"), true)
        hearts.set(song("2"), true)
        liked = listOf(1, 2)
        likes.sync(retrySkipped = false)

        liked = emptyList()
        var tapped: Job? = null
        beforeAnswer = {
            if (tapped == null) tapped = CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) { hearts.set(song("1"), true) }
        }
        val before = likeRequests()
        likes.sync(retrySkipped = false)
        checkNotNull(tapped).join()
        assertEquals(setOf("netease:1"), store.favoriteKeys(), "没再点过的那首才跟着取消")
        assertTrue(isLit(song("1")))
        assertEquals(before + 1, likeRequests())
    }

    @Test
    fun ordinarySongsFollowTheChosenPlace() = runTest {
        val video = song("BV1", platform = Platform.BILIBILI)
        choose(FavoriteTarget.LOCAL)
        hearts.set(song("1"), true)
        assertEquals(setOf("netease:1") to 0, store.favoriteKeys() to likeRequests())

        choose(FavoriteTarget.BOTH)
        hearts.set(song("5"), true)
        assertEquals(setOf("netease:1", "netease:5") to 1, store.favoriteKeys() to likeRequests())
        hearts.set(song("5"), false)
        assertEquals(setOf("netease:1") to 2, store.favoriteKeys() to likeRequests())

        choose(FavoriteTarget.NETEASE)
        assertFalse(isLit(song("1")), "只看账号里的")
        hearts.set(song("6"), true)
        hearts.set(video, true)
        assertTrue(isLit(song("6")) && isLit(video))
        assertEquals(setOf("netease:1", video.key) to 3, store.favoriteKeys() to likeRequests())
        likeCode = 500
        assertFailsWith<NeriException> { hearts.set(song("6"), false) }
        assertTrue(isLit(song("6")), "没取消成，红心退回去")
    }

    /** 歌单里存的是旧编号，从搜索点进来的是新编号，还是同一个视频 */
    @Test
    fun aVideoIsLitUnderEitherNumber() = runTest {
        val whole = song("BV1", platform = Platform.BILIBILI).copy(durationMs = 200_000)
        val part = whole.copy(partId = 8)
        for (target in FavoriteTarget.entries) for ((saved, shown) in listOf(whole to part, part to whole)) {
            choose(target)
            hearts.set(saved, true)
            assertTrue(isLit(shown), "$target")
            hearts.refresh()
            assertTrue(isLit(shown), "$target，重新读过以后")
            hearts.set(shown, false)
            assertFalse(isLit(shown) || isLit(saved), "$target")
            assertEquals(emptySet(), store.favoriteKeys())
        }
    }

    /** 开着的“我喜欢的音乐”靠它知道账号里那张变了 */
    @Test
    fun onlyChangesToTheAccountAreCounted() = runTest {
        choose(FavoriteTarget.LOCAL)
        hearts.set(song("1"), true)
        assertEquals(0, likes.cloudEdits.value)
        for (target in listOf(FavoriteTarget.BOTH, FavoriteTarget.NETEASE)) {
            choose(target)
            val before = likes.cloudEdits.value
            hearts.set(song("5"), true)
            assertEquals(before + 1, likes.cloudEdits.value, "$target")
            hearts.set(song("5"), false)
            assertEquals(before + 2, likes.cloudEdits.value, "$target")
            likeCode = 500
            runCatching { hearts.set(song("6"), true) }
            likeCode = 200
            assertEquals(before + 2, likes.cloudEdits.value, "$target，没改成的不算")
        }
    }

    private suspend fun undo(added: FavoritesAdded) = hearts.takeBack(added) { PlaylistHistory(context).undo(it, Database.FAVORITES_ID) }

    /** 一次收藏很多首，撤销只收回那一次新加的 */
    @Test
    fun manyHeartsAreTakenBackExactly() = runTest {
        choose(FavoriteTarget.LOCAL)
        hearts.set(song("2"), true)
        val added = hearts.addAll(listOf(song("1"), song("2"), song("3"), song("1")))
        assertEquals(2, added.added)
        assertEquals(listOf("1", "3", "2"), store.playlistSongs(Database.FAVORITES_ID).map { it.id })
        assertTrue(isLit(song("1")) && isLit(song("3")))
        // 提示还在时自己取消又收藏了一次，那是另一次收藏
        hearts.set(song("3"), false)
        hearts.set(song("3"), true)
        undo(added)
        assertEquals(setOf(song("2").key, song("3").key), store.favoriteKeys())
        assertFalse(isLit(song("1")))
        assertEquals(0, hearts.addAll(listOf(song("2"), song("3"))).added)
    }

    @Test
    fun manyHeartsGoToTheAccountInOneRequest() = runTest {
        liked = listOf(1)
        choose(FavoriteTarget.NETEASE)
        beforeAnswer = { if (http.requests.any { "/manipulate/tracks" in it.url }) liked = listOf(1, 2) }
        val added = hearts.addAll(listOf(song("1"), song("2"), song("3"), episode(4)))
        assertEquals(1, likes.cloudEdits.value, "开着的“我喜欢的音乐”要跟着变")
        assertEquals(1, http.requests.count { "/manipulate/tracks" in it.url })
        assertEquals(2 to 1, added.added to added.failed, "网易云没有收下 3，单集存在本机")
        assertEquals(setOf(episode(4).key), store.favoriteKeys())
        assertTrue(isLit(song("2")) && isLit(episode(4)) && !isLit(song("3")))
        beforeAnswer = {}
        undo(added)
        assertEquals(1, likeRequests(), "原来就喜欢的不动")
        assertTrue(isLit(song("1")))
        assertFalse(isLit(song("2")) || isLit(episode(4)))
    }

    /** 批量收藏也认得同一个视频的两种编号 */
    @Test
    fun manyHeartsDoNotSaveAVideoTwice() = runTest {
        val whole = song("BV1", platform = Platform.BILIBILI).copy(durationMs = 200_000)
        choose(FavoriteTarget.LOCAL)
        hearts.set(whole, true)
        assertEquals(1, hearts.addAll(listOf(whole.copy(partId = 8), song("1"))).added)
        assertEquals(setOf(whole.key, song("1").key), store.favoriteKeys())
        val other = song("BV2", platform = Platform.BILIBILI).copy(durationMs = 200_000)
        assertEquals(1, hearts.addAll(listOf(other, other.copy(partId = 9))).added)
        assertEquals(setOf(whole.key, song("1").key, other.key), store.favoriteKeys())
    }

    /** 收藏传到网易云以后撤销，下次同步不能又拉回本机。原来就在那边的，这一次没有动过它，要留着 */
    @Test
    fun onlyTheHeartsThisBatchUploadedLeaveTheAccount() = runTest {
        choose(FavoriteTarget.BOTH)
        liked = listOf(1)
        afterUpload = listOf(2, 1)
        val added = hearts.addAll(listOf(song("1"), song("2")))
        likes.sync(retrySkipped = false)
        undo(added)
        likes.sync(retrySkipped = false)
        assertEquals(emptySet<String>(), store.favoriteKeys())
        assertEquals(1, likeRequests())
    }

    /** 没联网就撤销了，这时还不知道网易云里本来有没有它们 */
    @Test
    fun heartsTakenBackBeforeASyncLeaveTheAccountAlone() = runTest {
        choose(FavoriteTarget.BOTH)
        val added = hearts.addAll(listOf(song("1"), song("2")))
        undo(added)
        liked = listOf(1, 2)
        likes.sync(retrySkipped = false)
        assertEquals(0, likeRequests())
    }

    /** 收下了、名单里还没有的，撤销以后等它出现再取消 */
    @Test
    fun anUploadListedLateIsStillTakenBack() = runTest {
        choose(FavoriteTarget.BOTH)
        liked = listOf(9)
        val added = hearts.addAll(listOf(song("1")))
        likes.sync(retrySkipped = false)
        undo(added)
        likes.sync(retrySkipped = false)
        liked = listOf(1, 9)
        likes.sync(retrySkipped = false)
        assertEquals(1, likeRequests())
        assertEquals(emptySet<String>(), store.favoriteKeys())
    }

    /** 断网时取消过一次，又跟着一批点亮了。留下的记号要去掉，不然同步会当成网易云那边取消的 */
    @Test
    fun aSongLitAgainWithABatchIsKept() = runTest {
        choose(FavoriteTarget.BOTH)
        hearts.set(song("1"), true)
        likeCode = 500
        runCatching { hearts.set(song("1"), false) }
        likeCode = 200
        hearts.addAll(listOf(song("1"), song("2")))
        liked = listOf(9)
        afterUpload = listOf(1, 2, 9)
        likes.sync(retrySkipped = false)
        assertEquals(setOf(song("1").key, song("2").key), store.favoriteKeys())
    }

    /** 断网时取消过一次，又跟着一批点亮了再撤销，回到的是已经取消、等着告诉网易云的样子 */
    @Test
    fun aPendingRemovalSurvivesABatchThatIsUndone() = runTest {
        choose(FavoriteTarget.BOTH)
        liked = listOf(1, 9)
        for (isSyncedBetween in listOf(false, true)) {
            hearts.set(song("1"), true)
            likes.sync(retrySkipped = false)
            likeCode = 500
            runCatching { hearts.set(song("1"), false) }
            likeCode = 200
            val added = hearts.addAll(listOf(song("1"), song("2")))
            if (isSyncedBetween) likes.sync(retrySkipped = false)
            undo(added)
            val before = likeRequests()
            likes.sync(retrySkipped = false)
            assertEquals(1, likeRequests() - before, "$isSyncedBetween")
            assertFalse(song("1").key in store.favoriteKeys(), "$isSyncedBetween")
        }
    }

    /** 以前读到过、后来在别的设备上取消了的，这一批重新点亮，撤销时也要取消 */
    @Test
    fun aHeartRemovedElsewhereCountsAsNewInABatch() = runTest {
        liked = listOf(1, 9)
        choose(FavoriteTarget.NETEASE)
        likes.loadCloud()
        assertTrue(isLit(song("1")))
        liked = listOf(9)
        afterUpload = listOf(1, 9)
        val added = hearts.addAll(listOf(song("1")))
        assertEquals(1, added.added)
        undo(added)
        assertFalse(isLit(song("1")))
    }

    /** 单独点亮以后已经在名单里见到了，别处再取消的一样算这一批新加的 */
    @Test
    fun aHeartSeenInTheListIsNoLongerJustLit() = runTest {
        liked = listOf(9)
        choose(FavoriteTarget.NETEASE)
        likes.loadCloud()
        hearts.set(song("1"), true)
        liked = listOf(1, 9)
        likes.loadCloud()
        liked = listOf(9)
        afterUpload = listOf(1, 9)
        val added = hearts.addAll(listOf(song("1")))
        assertEquals(1, added.added)
        undo(added)
        assertFalse(isLit(song("1")))
    }

    /** 名单更新得慢，刚单独点亮的看着像是这一批新加的 */
    @Test
    fun aHeartLitJustBeforeTheBatchIsNotTakenBack() = runTest {
        liked = listOf(9)
        choose(FavoriteTarget.NETEASE)
        hearts.set(song("1"), true)
        afterUpload = listOf(1, 2, 9)
        val added = hearts.addAll(listOf(song("1"), song("2")))
        assertEquals(1, added.added)
        undo(added)
        assertEquals(2, likeRequests())
        assertTrue(isLit(song("1")))
        assertFalse(isLit(song("2")))
    }

    /** 收藏以后又单独点过的，以后来点的为准 */
    @Test
    fun aHeartTappedAfterTheBatchIsLeftAlone() = runTest {
        liked = listOf(9)
        choose(FavoriteTarget.NETEASE)
        afterUpload = listOf(1, 2, 9)
        val added = hearts.addAll(listOf(song("1"), song("2")))
        hearts.set(song("1"), false)
        hearts.set(song("1"), true)
        undo(added)
        assertEquals(3, likeRequests())
        assertTrue(isLit(song("1")))
        assertFalse(isLit(song("2")))
    }

    /** 以前撤销留下的记号，不能把后来只点在网易云里的取消掉 */
    @Test
    fun anOldWithdrawalDoesNotUndoANewCloudHeart() = runTest {
        for (isBatch in listOf(false, true)) {
            afterUpload = listOf(1)
            choose(FavoriteTarget.BOTH)
            val added = hearts.addAll(listOf(song("1")))
            likes.sync(retrySkipped = false)
            undo(added)
            // 接口偶尔回空表，这时记号要留着
            liked = emptyList()
            choose(FavoriteTarget.NETEASE)
            if (isBatch) hearts.addAll(listOf(song("1"))) else hearts.set(song("1"), true)
            liked = listOf(1)
            val before = likeRequests()
            likes.loadCloud()
            assertEquals(before, likeRequests(), "$isBatch")
            assertTrue(isLit(song("1")))
            liked = emptyList()
        }
    }

    /** 等前一下存好的工夫换了账号，这一批不能存进新账号，也不能改存到本机 */
    @Test
    fun aBatchDoesNotFollowIntoAnotherAccount() = runTest {
        val first = checkNotNull(login)
        for (next in listOf(NeteaseLogin(8, checkNotNull(transport.pin())), null)) {
            login = first
            choose(FavoriteTarget.NETEASE)
            var batch: Deferred<Result<FavoritesAdded>>? = null
            beforeLike = {
                beforeLike = {}
                batch = CoroutineScope(Dispatchers.Default).async(start = CoroutineStart.UNDISPATCHED) { runCatching { hearts.addAll(listOf(song("1"))) } }
                login = next
            }
            runCatching { hearts.set(song("5"), true) }
            assertTrue(checkNotNull(batch).await().isFailure)
            assertEquals(0, http.requests.count { "/manipulate/tracks" in it.url })
            assertEquals(emptySet<String>(), store.favoriteKeys())
        }
    }
}
