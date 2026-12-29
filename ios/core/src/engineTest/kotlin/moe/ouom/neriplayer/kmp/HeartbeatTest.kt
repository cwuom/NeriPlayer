package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.kmp.app.HeartbeatState
import moe.ouom.neriplayer.kmp.app.HeartbeatStation
import moe.ouom.neriplayer.kmp.app.PlaybackDislikes
import moe.ouom.neriplayer.kmp.library.DislikeRelease
import moe.ouom.neriplayer.kmp.library.DislikeRule
import moe.ouom.neriplayer.kmp.library.Dislikes
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.ListeningSession
import moe.ouom.neriplayer.kmp.playback.PlaybackJournal
import moe.ouom.neriplayer.kmp.playback.PlayerController

class HeartbeatTest {
    private var time = 1_790_000_000_000L

    private object SilentJournal : PlaybackJournal {
        override suspend fun recordPlay(song: Song) = Unit
        override suspend fun recordListening(song: Song, heardMs: Long, session: ListeningSession) = Unit
        override suspend fun save(name: String, value: String?) = Unit
        override suspend fun load(name: String): String? = null
    }

    private inner class Setup(test: TestScope) {
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val dislikes = Dislikes(Device("手机") { time }.context, scope)
        val player = PlayerController({ song, _ -> ResolvedStream(url = song.id, cacheKey = song.key) }, SilentJournal, dispatcher) { 0 }.also { it.attach(SilentEngine()) }
        var pages: suspend (Song) -> List<Song> = { seed -> List(10) { recommended("${seed.id}-$it") } }
        val seeds = mutableListOf<String>()
        val station = HeartbeatStation(scope, player, dislikes) { seeds += it.id; pages(it) }
        var state = HeartbeatState()
        var releases = emptyList<DislikeRelease>()
        val queue get() = player.current.queue

        init {
            station.observe { state = it }
            dislikes.observeReleases { releases = it }
        }

        fun play(count: Int = 3) = player.play(songs(count), 0, shuffle = false)

        /** 数据库在另一条线程上，要真的等一会儿 */
        suspend fun settle(done: () -> Boolean) {
            repeat(200) {
                if (done()) return
                withContext(Dispatchers.Default) { delay(5) }
                delay(1)
            }
            assertTrue(done(), "等不到预期的状态")
        }
    }

    private fun heartbeat(block: suspend TestScope.(Setup) -> Unit) = runTest {
        val setup = Setup(this)
        block(setup)
        setup.player.close()
        setup.scope.cancel()
    }

    private fun recommended(id: String, artist: String = "新歌手") = song(id).copy(artist = artist, artists = listOf(ArtistRef("9", artist)))

    @Test
    fun thirtySongsArriveAndMoreFollowBeforeTheyRunOut() = heartbeat { setup ->
        setup.play()
        setup.station.start()
        assertEquals(30, setup.queue.recommendedAhead)
        // 每次从最近找到的歌接着找
        assertEquals("1", setup.seeds.first())
        assertEquals(3, setup.seeds.size)
        assertEquals(listOf("2", "3"), setup.queue.songs.takeLast(2).map { it.id })
        setup.player.jumpTo(28)
        setup.settle { setup.queue.recommendedAhead > 30 }
        assertEquals(setup.queue.songs.size, setup.queue.songs.distinctBy { it.key }.size)
        setup.station.stop()
        assertEquals(4, setup.queue.songs.size)
    }

    @Test
    fun withoutSuggestionsTheModeTurnsItselfOff() = heartbeat { setup ->
        setup.play()
        setup.pages = { emptyList() }
        assertFailsWith<NeriException> { setup.station.start() }
        assertFalse(setup.queue.heartbeat)
        assertFalse(setup.state.isStarting)
        assertEquals(3, setup.queue.songs.size)
    }

    @Test
    fun dislikedArtistsAndSongsAreLeftOut() = heartbeat { setup ->
        setup.dislikes.toggle(ArtistRef("9", "吵闹"), null)
        setup.dislikes.toggle(recommended("a"))
        setup.dislikes.toggle(ArtistRef("", "无编号"), null)
        val quiet = listOf(ArtistRef("8", "安静"))
        // 编号相同的歌手换了名字也认得；没有编号的按名字认
        setup.pages = {
            listOf(
                song("a").copy(artists = quiet), song("b").copy(artists = quiet + ArtistRef("9", "改过名")),
                song("d").copy(artist = "别人/无编号"), song("c").copy(artists = quiet)
            )
        }
        setup.play()
        setup.station.start()
        assertEquals(listOf("c"), setup.queue.songs.filter { it.key in setup.queue.recommended }.map { it.id })
    }

    /** 补进来的歌切歌时也会跳过，把它们都标成不喜欢，得马上换一批，不然放完这首就停了 */
    @Test
    fun suggestionsMarkedLaterAreReplaced() = heartbeat { setup ->
        PlaybackDislikes(setup.dislikes, setup.player, setup.scope) { time }
        setup.play(1)
        setup.station.start()
        setup.pages = { seed -> List(10) { recommended("${seed.id}-$it").copy(id = "${seed.id}-q$it", artists = listOf(ArtistRef("8", "安静"))) } }
        setup.dislikes.toggle(ArtistRef("9", "新歌手"), null)
        setup.settle { setup.player.songsAhead(1).firstOrNull()?.artists?.single()?.name == "安静" }
        assertEquals(30, setup.player.recommendedIn(setup.queue))
        // 前面插的一首也被标了，它后面的推荐还是接得上
        setup.player.playNext(listOf(song("x")))
        setup.dislikes.toggle(song("x"))
        setup.settle { setup.player.songsAhead(1).single().id != "x" }
        assertEquals(30, setup.player.recommendedIn(setup.queue))
    }

    /** 第二次去取的途中把歌手标成不喜欢，头六次给的都是这位歌手的。[then] 在标记之后做 */
    private fun Setup.markWhileFetching(then: () -> Unit = {}) {
        var asked = 0
        pages = { seed ->
            if (++asked == 2) {
                dislikes.toggle(ArtistRef("8", "安静"), null)
                then()
                delay(1)
            }
            val artist = if (asked <= 6) ArtistRef("8", "安静") else ArtistRef("7", "好听")
            List(10) { song("${seed.id}-q$it").copy(artist = artist.name, artists = listOf(artist)) }
        }
    }

    private suspend fun Setup.awaitOthers() = settle { player.songsAhead(1).firstOrNull()?.artist == "好听" }

    /** 补歌要取好几次，途中标的歌手前面已经取到了，补完还得再看够不够 */
    @Test
    fun suggestionsMarkedWhileFetchingAreReplaced() = heartbeat { setup ->
        PlaybackDislikes(setup.dislikes, setup.player, setup.scope) { time }
        setup.play(1)
        setup.station.start()
        setup.markWhileFetching()
        setup.dislikes.toggle(ArtistRef("9", "新歌手"), null)
        setup.awaitOthers()
    }

    /** 刚打开时也一样 */
    @Test
    fun suggestionsMarkedWhileStartingAreReplaced() = heartbeat { setup ->
        PlaybackDislikes(setup.dislikes, setup.player, setup.scope) { time }
        setup.play(1)
        setup.markWhileFetching()
        setup.station.start()
        setup.awaitOthers()
    }

    /** 途中按了暂停就先不联网，接着放时再补 */
    @Test
    fun nothingMoreIsFetchedWhilePaused() = heartbeat { setup ->
        PlaybackDislikes(setup.dislikes, setup.player, setup.scope) { time }
        setup.play(1)
        setup.markWhileFetching(then = setup.player::pause)
        setup.station.start()
        delay(1_000)
        assertEquals(6, setup.seeds.size)
        setup.player.resume()
        setup.awaitOthers()
    }

    @Test
    fun aCountedDislikeComesBackAfterTheLastSkipAndSaysSo() = heartbeat { setup ->
        setup.dislikes.setDefaultRule(DislikeRule(isPermanent = false, skips = 1, days = 0))
        setup.dislikes.toggle(recommended("a"))
        setup.pages = { listOf(recommended("a"), recommended("b")) }
        setup.play()
        setup.station.start()
        assertEquals(setOf("netease:b"), setup.queue.recommended)
        setup.station.stop()
        setup.station.start()
        assertEquals(setOf("netease:a", "netease:b"), setup.queue.recommended)
        testScheduler.runCurrent()
        assertEquals("a" to 1, setup.releases.single().let { it.song.id to it.skipped })
        setup.dislikes.consumeReleases()
        setup.station.stop()
        setup.station.start()
        testScheduler.runCurrent()
        assertTrue(setup.releases.isEmpty())
        // 失效两天后自动移出
        time += 3 * 24 * 3_600_000L
        setup.dislikes.load()
        assertFalse(setup.dislikes.isMarked(recommended("a")))
    }

    @Test
    fun dislikesReachTheOtherDeviceAndRemovalsStay() = runTest {
        val phone = Device("手机") { time++ }
        val tablet = Device("平板") { time++ }.also { it.library.ensureFavorites() }
        val scope = CoroutineScope(SupervisorJob())
        val mine = Dislikes(phone.context, scope)
        val theirs = Dislikes(tablet.context, scope)
        suspend fun copy(from: Device, to: Device) = from.sync.snapshot().use { assertTrue(to.sync.apply(it, true, to.sync.mutationVersion())) }
        phone.library.ensureFavorites()
        mine.toggle(song("5"))
        copy(phone, tablet)
        theirs.load()
        assertTrue(theirs.isMarked(song("5")))
        theirs.remove(listOf("SONG|netease:5"))
        // 手机上的旧记录不能把它带回来
        copy(phone, tablet)
        theirs.load()
        assertFalse(theirs.isMarked(song("5")))
        copy(tablet, phone)
        mine.load()
        assertFalse(mine.isMarked(song("5")))
        assertTrue(mine.toggle(song("5")))
        copy(phone, tablet)
        theirs.load()
        assertTrue(theirs.isMarked(song("5")))
        scope.cancel()
    }
}
