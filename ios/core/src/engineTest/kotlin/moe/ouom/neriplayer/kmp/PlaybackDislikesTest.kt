package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntryRevision
import moe.ouom.neriplayer.kmp.app.PlaybackDislikes
import moe.ouom.neriplayer.kmp.library.Dislike
import moe.ouom.neriplayer.kmp.library.DislikeRelease
import moe.ouom.neriplayer.kmp.library.DislikeRule
import moe.ouom.neriplayer.kmp.library.Dislikes
import moe.ouom.neriplayer.kmp.library.ShownLabels
import moe.ouom.neriplayer.kmp.library.dislikeBook
import moe.ouom.neriplayer.kmp.library.saveDislikeBook
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.AudioEngine
import moe.ouom.neriplayer.kmp.playback.EngineItem
import moe.ouom.neriplayer.kmp.playback.ListeningSession
import moe.ouom.neriplayer.kmp.playback.LocalAction
import moe.ouom.neriplayer.kmp.playback.PlaybackGate
import moe.ouom.neriplayer.kmp.playback.PlaybackJournal
import moe.ouom.neriplayer.kmp.playback.PlaybackOptions
import moe.ouom.neriplayer.kmp.playback.PlaybackRoom
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.PlayerState
import moe.ouom.neriplayer.kmp.playback.RepeatMode

/** 「不喜欢」名单在普通队列里的作用，用真的名单和真的播放器 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackDislikesTest {
    private object SilentJournal : PlaybackJournal {
        override suspend fun recordPlay(song: Song) = Unit
        override suspend fun recordListening(song: Song, heardMs: Long, session: ListeningSession) = Unit
        override suspend fun save(name: String, value: String?) = Unit
        override suspend fun load(name: String): String? = null
    }

    private class RecordingEngine : AudioEngine {
        val loaded = mutableListOf<EngineItem>()
        var queued: EngineItem? = null
        override fun prepareForLoad() = Unit
        override fun load(item: EngineItem, startMs: Long, autoplay: Boolean) { loaded += item; queued = null }
        override fun enqueueNext(item: EngineItem?) { queued = item }
        override fun skipToEnqueued() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun stop() = Unit
        override fun seek(positionMs: Long) = Unit
        override fun setRate(rate: Float) = Unit
        override fun positionMs(): Long = 0
    }

    private inner class Setup(private val test: TestScope) {
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        private val now = { 1_790_000_000_000L + test.testScheduler.currentTime }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val context = Device("手机", now).context
        val dislikes = Dislikes(context, scope)
        var failing = emptySet<String>()
        val engine = RecordingEngine()
        val player = PlayerController(
            { song, _ -> if (song.id in failing) throw NeriException(ErrorKind.UNAVAILABLE, "test") else ResolvedStream(url = song.id, cacheKey = song.key) },
            SilentJournal, dispatcher, now = now
        ).also { it.attach(engine) }
        val playback = PlaybackDislikes(dislikes, player, scope, now)
        var list = emptyList<Dislike>()
        var releases = emptyList<DislikeRelease>()
        val playing: String? get() = player.current.song?.id

        init {
            dislikes.observe { list = it }
            dislikes.observeReleases { releases = it }
        }

        fun used(song: Song): Int = list.first { it.id == "SONG|${song.key}" }.skipped

        suspend fun dislike(vararg songs: Song, skips: Int = 0) {
            for (song in songs) {
                dislikes.toggle(song)
                if (skips > 0) dislikes.apply(DislikeRule(isPermanent = false, skips = skips, days = 0), listOf("SONG|${song.key}"))
            }
            test.runCurrent()
        }

        fun play(count: Int = 5, index: Int = 0, shuffle: Boolean = false) = play(songs(count), index, shuffle)

        fun play(songs: List<Song>, index: Int = 0, shuffle: Boolean = false) {
            step { player.play(songs, index, shuffle) }
        }

        fun next(): String? = step { player.next() }

        /** 真的换了一首时，它也就响起来了 */
        fun step(action: () -> Unit): String? {
            val before = engine.loaded.size
            action()
            test.runCurrent()
            if (engine.loaded.size > before) player.onPlaybackChanged(engine.loaded.last().token, playing = true, buffering = false)
            return playing
        }

        fun finishSong(): String? = step { player.onEnded(engine.loaded.last().token) }

        /** 数据库在另一条线程上，要真的等一会儿 */
        suspend fun settle(done: () -> Boolean) {
            repeat(200) {
                test.runCurrent()
                if (done()) return
                withContext(Dispatchers.Default) { delay(5) }
            }
            assertTrue(done(), "等不到预期的状态")
        }

        /** 等一等，确认没有再记 */
        suspend fun settle() {
            repeat(10) {
                test.runCurrent()
                withContext(Dispatchers.Default) { delay(5) }
            }
            test.runCurrent()
        }
    }

    private fun setup(block: suspend TestScope.(Setup) -> Unit) = runTest {
        val setup = Setup(this)
        try {
            block(setup)
        } finally {
            setup.player.close()
            setup.scope.cancel()
        }
    }

    @Test
    fun dislikedSongsAreSkippedOnTheirTurnAndTheQueueStaysAsItIs() = setup { setup ->
        setup.dislike(song("2"), song("4"))
        setup.play()
        assertEquals("3", setup.player.songBeside(1)?.id)
        assertEquals("5", setup.player.songBeside(-1)?.id)
        assertEquals("3", setup.finishSong())
        assertEquals("5", setup.next())
        assertEquals("3", setup.step { setup.player.stepBack() })
        assertEquals("5", setup.step { setup.player.slide(1) })
        assertEquals("1", setup.next(), "手动下一首绕回开头")
        assertEquals(listOf("1", "2", "3", "4", "5"), setup.player.current.queue.songs.map { it.id })
        // 自己点的照常放，正在放的标记以后也不打断
        assertEquals("4", setup.step { setup.player.jumpTo(3) })
        setup.dislike(song("5"))
        assertEquals("4", setup.playing)
        setup.player.setRepeat(RepeatMode.ONE)
        assertEquals("4", setup.finishSong(), "单曲循环不受影响")
    }

    @Test
    fun aQueueEndsWhenOnlyDislikedSongsAreLeft() = setup { setup ->
        setup.dislike(song("4"), song("5"))
        setup.play(index = 2)
        assertNull(setup.player.songAhead(setup.player.current.queue))
        setup.finishSong()
        assertEquals(PlaybackStatus.PAUSED, setup.player.current.status)
        setup.player.setRepeat(RepeatMode.ALL)
        setup.play(index = 2)
        assertEquals("1", setup.finishSong())
    }

    @Test
    fun aQueueOfDislikedSongsPlaysAsUsualAndCountsNothing() = setup { setup ->
        setup.dislike(song("1"), song("2"), song("3"), skips = 3)
        setup.play(count = 3)
        assertEquals("2", setup.finishSong())
        assertEquals("3", setup.next())
        setup.settle()
        assertEquals(listOf(0, 0, 0), songs(3).map(setup::used))
    }

    @Test
    fun playingAWholeListDoesNotStartWithADislikedSong() = setup { setup ->
        setup.dislike(song("1"), song("2"), skips = 2)
        setup.play(index = -1)
        assertEquals("3", setup.playing)
        setup.settle { setup.used(song("1")) == 1 && setup.used(song("2")) == 1 }
        repeat(20) {
            setup.play(index = -1, shuffle = true)
            assertTrue(setup.playing in setOf("3", "4", "5"))
        }
        setup.play(index = 0)
        assertEquals("1", setup.playing, "点了这首就从它开始")
        setup.settle()
        assertEquals(1, setup.used(song("1")), "随机开始和自己点的都没有跳过谁")
    }

    @Test
    fun oneStepCountsEachEntryOnceAndGoingBackCountsNothing() = setup { setup ->
        val loud = listOf(ArtistRef("7", "吵闹"))
        setup.dislikes.toggle(loud.single(), null)
        setup.dislikes.apply(DislikeRule(isPermanent = false, skips = 5, days = 0), listOf("ARTIST|netease-artist:7"))
        val queue = songs(5).map { if (it.id in setOf("2", "3")) it.copy(artists = loud) else it }
        setup.settle { setup.list.size == 1 }
        fun used() = setup.list.single().skipped
        setup.play(queue)
        assertEquals("4", setup.next())
        setup.settle { used() == 1 }
        setup.step { setup.player.stepBack() }
        assertEquals("1", setup.playing)
        setup.settle()
        assertEquals(1, used())
        assertEquals("4", setup.finishSong())
        setup.settle { used() == 2 }
    }

    @Test
    fun aSongWhoseSkipsAreUsedUpPlaysAndSaysSo() = setup { setup ->
        setup.dislike(song("2"), skips = 1)
        setup.play()
        setup.finishSong()
        setup.settle { setup.used(song("2")) == 1 }
        setup.play()
        assertEquals("2", setup.finishSong())
        setup.settle { setup.releases.isNotEmpty() }
        assertEquals("2" to 1, setup.releases.single().let { it.song.id to it.skipped })
        setup.dislikes.consumeReleases()
        setup.play()
        setup.finishSong()
        setup.settle()
        assertTrue(setup.releases.isEmpty(), "只说一次")
    }

    @Test
    fun songsRightBehindTheLastOneHadTheirTurnWhenPlaybackStops() = setup { setup ->
        setup.dislike(song("4"), song("5"), skips = 3)
        setup.play(index = 2)
        setup.finishSong()
        setup.settle { setup.used(song("4")) == 1 && setup.used(song("5")) == 1 }
        // 放完这首就停的定时没有往下走
        setup.play(index = 2)
        setup.player.sleepAtTrackEnd()
        setup.finishSong()
        setup.settle()
        assertEquals(1, setup.used(song("4")))
        // 列表循环绕一圈又是它自己，也一样
        setup.play(listOf(song("3"), song("4")))
        setup.player.setRepeat(RepeatMode.ALL)
        setup.player.sleepAtTrackEnd()
        setup.finishSong()
        setup.settle()
        assertEquals("3", setup.player.current.song?.id)
        assertEquals(1, setup.used(song("4")))
        // 后面还有能放的，会停到那一首上，中间的就算跳过了
        setup.play(count = 6, index = 2)
        setup.player.sleepAtTrackEnd()
        setup.finishSong()
        assertEquals("6", setup.player.current.song?.id)
        setup.settle { setup.used(song("4")) == 2 && setup.used(song("5")) == 2 }
    }

    @Test
    fun theSwitchTurnsSkippingOff() = setup { setup ->
        setup.dislike(song("2"), skips = 2)
        setup.play()
        setup.player.changeOptions(PlaybackOptions(skipsDisliked = false), reloadCurrent = false)
        runCurrent()
        assertFalse(setup.playback.blocks(song("2")))
        assertEquals("2", setup.player.songBeside(1)?.id)
        assertEquals("2", setup.finishSong())
        setup.settle()
        assertEquals(0, setup.used(song("2")))
        setup.player.changeOptions(PlaybackOptions(), reloadCurrent = false)
        setup.play()
        assertEquals("3", setup.finishSong())
    }

    @Test
    fun nothingIsSkippedWhileTheQueueIsShared() = setup { setup ->
        setup.dislike(song("2"), skips = 2)
        setup.play()
        var isActive = true
        setup.player.room = object : PlaybackRoom {
            override val isActive get() = isActive
            override val isController = true
            override fun allows(song: Song?) = true
            override fun onAction(action: LocalAction, state: PlayerState, positionMs: Long) = Unit
            override fun onFinished(nextIndex: Int, continues: Boolean, positionMs: Long) = Unit
            override fun onSafetyPause() = Unit
            override fun resumesFromSafetyPause() = false
        }
        setup.player.onRoomChanged()
        assertEquals("2", setup.player.songBeside(1)?.id)
        assertEquals("2", setup.next())
        setup.settle()
        assertEquals(0, setup.used(song("2")))
        isActive = false
        setup.player.onRoomChanged()
        setup.play()
        assertEquals("3", setup.next())
    }

    @Test
    fun theNextSongIsPreparedAgainWhenTheListChanges() = setup { setup ->
        setup.play()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("2", setup.engine.queued?.song?.id)
        val changes = setup.player.current.filterChanges
        setup.dislike(song("2"))
        assertTrue(setup.player.current.filterChanges > changes)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("3", setup.engine.queued?.song?.id)
        // 接好的响起来了，就是它，不管名单刚刚又变了
        val token = setup.engine.queued!!.token
        setup.player.onAdvanced(token)
        assertEquals("3", setup.playing)
    }

    @Test
    fun anEntryThatRunsOutByItselfFreesItsSong() = setup { setup ->
        setup.dislikes.toggle(song("2"))
        setup.dislikes.apply(DislikeRule(isPermanent = false, skips = 0, days = 1), listOf("SONG|netease:2"))
        setup.play()
        assertEquals("3", setup.player.songBeside(1)?.id)
        advanceTimeBy(24 * 3_600_000L + 1)
        runCurrent()
        assertTrue(setup.playback.blocked.value.isEmpty())
        assertEquals("2", setup.player.songBeside(1)?.id)
    }

    @Test
    fun removingOrFailingLandsOnASongThatMayPlay() = setup { setup ->
        setup.dislike(song("3"), skips = 5)
        setup.play(index = 1)
        assertEquals("4", setup.step { setup.player.removeItem("netease:2") })
        setup.settle { setup.used(song("3")) == 1 }
        setup.failing = setOf("2")
        setup.play(index = 1)
        advanceTimeBy(1_000)
        assertEquals("4", setup.playing)
        setup.settle { setup.used(song("3")) == 2 }
        // 别的都不喜欢，这首又放不了：停下，不一直重来
        setup.dislike(song("1"), song("4"), song("5"))
        setup.player.setRepeat(RepeatMode.ALL)
        setup.play(index = 1)
        advanceTimeBy(5_000)
        assertEquals("2", setup.playing)
        assertEquals(PlaybackStatus.FAILED, setup.player.current.status)
    }

    @Test
    fun songsAModRefusesAreNotTriedTwiceBecauseTheRestIsDisliked() = setup { setup ->
        setup.dislike(song("2"), skips = 5)
        val asked = mutableListOf<String>()
        var refusals = 0
        setup.player.gate = object : PlaybackGate {
            override val asks = true
            override suspend fun mayPlay(song: Song): Boolean { asked += song.id; return false }
            override fun onAllRefused() { refusals++ }
        }
        setup.player.setRepeat(RepeatMode.ALL)
        setup.play(count = 3)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf("1", "3"), asked)
        assertEquals(1, refusals)
    }

    /** 恢复的队列和播放历史只存了歌手名 */
    @Test
    fun songsWithoutArtistNumbersAreRecognisedByName() = setup { setup ->
        setup.dislikes.toggle(ArtistRef("7", "吵闹"), null)
        setup.dislikes.toggle(ArtistRef("8", "AC/DC"), null)
        runCurrent()
        fun blocks(artist: String, platform: Platform = Platform.NETEASE, artists: List<ArtistRef> = emptyList()) =
            setup.playback.blocks(song("1", platform = platform).copy(artist = artist, artists = artists))
        assertTrue(blocks("别人 / 吵闹"))
        assertTrue(blocks("别人 / AC/DC"))
        assertTrue(blocks("AC/DC"))
        assertTrue(blocks("吵闹", artists = listOf(ArtistRef("", "吵闹"))))
        assertFalse(blocks("吵闹", artists = listOf(ArtistRef("9", "吵闹"))), "编号不同是另一个人")
        assertFalse(blocks("吵闹", platform = Platform.YOUTUBE), "别的平台没有这个编号")
        assertFalse(blocks("别人", platform = Platform.BILIBILI, artists = listOf(ArtistRef("7", "别人"))), "UP 主的编号只是碰巧一样")
        assertFalse(blocks("不吵闹"))
        // 模组改了显示的名字，认的还是原来的
        val original = song("1").copy(artist = "吵闹")
        assertTrue(setup.playback.blocks(ShownLabels.remember(original, original.copy(artist = "Loud"))))
    }

    @Test
    fun aNameWithASlashIsNotTakenApart() = setup { setup ->
        fun blocks(artist: String) = setup.playback.blocks(song("1").copy(artist = artist, artists = emptyList()))
        setup.dislikes.toggle(ArtistRef("7", "DC"), null)
        runCurrent()
        assertFalse(blocks("AC/DC"), "DC 是另一位")
        assertTrue(blocks("Queen / DC"))
    }

    /** 同步来的歌手改了名字，拦着的歌就变了，接好的下一首要重新挑 */
    @Test
    fun aNewArtistNameFromTheCloudChangesTheNextSong() = setup { setup ->
        suspend fun rename(name: String) {
            setup.context.edit { saveDislikeBook(dislikeBook().run { copy(entries = entries.map { it.copy(title = name) }) }) }
            setup.dislikes.load()
            advanceTimeBy(60_000)
            runCurrent()
        }
        setup.dislikes.toggle(ArtistRef("7", "Old"), null)
        runCurrent()
        setup.play(listOf(song("1"), song("2").copy(artist = "New", artists = emptyList()), song("3")))
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("2", setup.engine.queued?.song?.id)
        rename("New")
        assertEquals("3", setup.engine.queued?.song?.id)
        val changes = setup.player.current.filterChanges
        rename("NEW")
        assertEquals(changes, setup.player.current.filterChanges, "大小写不同还是同一个名字")
    }

    /** 已经按编号记了一位 DC，再直接按名字记一次，拦的就多了：另一位有编号的 DC 也算 */
    @Test
    fun markingTheSameNameWithoutANumberChangesTheNextSong() = setup { setup ->
        suspend fun mark(artist: ArtistRef) {
            setup.dislikes.toggle(artist, null)
            advanceTimeBy(60_000)
            runCurrent()
        }
        mark(ArtistRef("7", "DC"))
        setup.play(listOf(song("1"), song("2").copy(artist = "DC", artists = listOf(ArtistRef("9", "DC"))), song("3")))
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("2", setup.engine.queued?.song?.id)
        mark(ArtistRef("", "DC"))
        assertEquals("3", setup.engine.queued?.song?.id)
    }

    /** 模组在同一首歌后面问几次，每个条目都只算一次，后来才出现的也要算 */
    @Test
    fun everyEntryCountsOnceForTheSameSong() = setup { setup ->
        val (first, second) = songs(2)
        setup.dislike(first, second, skips = 3)
        val counted = HashSet<DislikeEntryRevision>()
        suspend fun answer(vararg songs: Song) {
            val screening = setup.playback.screen()
            songs.forEach(screening::allows)
            screening.countOnce(counted)
            screening.accept(emptyList())
            runCurrent()
        }
        answer(first)
        answer(first, second)
        answer(first, second)
        assertEquals(1, setup.used(first))
        assertEquals(1, setup.used(second))
    }

    /** 歌和歌手都按次数屏蔽时，算在排前面的歌手那条上，和安卓一样 */
    @Test
    fun aSongBlockedTwiceCountsForTheArtistFirst() = setup { setup ->
        val disliked = song("2").copy(artists = listOf(ArtistRef("7", "吵闹")))
        setup.dislike(disliked, skips = 3)
        setup.dislikes.toggle(ArtistRef("7", "吵闹"), null)
        setup.settle { setup.list.size == 2 }
        setup.dislikes.apply(DislikeRule(isPermanent = false, skips = 3, days = 0), setup.list.filter { it.isArtist }.map { it.id })
        setup.settle { setup.list.all { !it.rule.isPermanent } }
        setup.play(listOf(song("1"), disliked, song("3")))
        assertEquals("3", setup.finishSong())
        setup.settle { setup.list.single { it.isArtist }.skipped == 1 }
        assertEquals(0, setup.used(disliked))
    }

    /** 同时命中永久的和按次数的，不用掉那条的次数 */
    @Test
    fun aPermanentEntrySparesTheCountOfAnother() = setup { setup ->
        val disliked = song("2").copy(artists = listOf(ArtistRef("7", "吵闹")))
        setup.dislike(disliked, skips = 3)
        setup.dislikes.toggle(ArtistRef("7", "吵闹"), null)
        setup.settle { setup.list.size == 2 }
        setup.play(listOf(song("1"), disliked, song("3")))
        assertEquals("3", setup.finishSong())
        setup.settle()
        assertEquals(0, setup.used(disliked))
    }
}
