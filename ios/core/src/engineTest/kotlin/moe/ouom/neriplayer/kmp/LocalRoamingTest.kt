package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.app.LocalRoaming
import moe.ouom.neriplayer.kmp.app.LocalRoamingState
import moe.ouom.neriplayer.kmp.app.PlaybackDislikes
import moe.ouom.neriplayer.kmp.app.RoamingOverview
import moe.ouom.neriplayer.kmp.app.RoamingPick
import moe.ouom.neriplayer.kmp.insight.SongInsights
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.DislikeRule
import moe.ouom.neriplayer.kmp.library.Dislikes
import moe.ouom.neriplayer.kmp.library.RoamingLibrary
import moe.ouom.neriplayer.kmp.library.RoamingSource
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.lyrics.LyricPreferences
import moe.ouom.neriplayer.kmp.lyrics.LyricsRepository
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.NeteaseSongFacts
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.kmp.playback.ListeningSession
import moe.ouom.neriplayer.kmp.playback.PlaybackJournal
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription

class LocalRoamingTest {
    private class Setup(private val test: TestScope) {
        private val dispatcher = StandardTestDispatcher(test.testScheduler)
        private val now = { 1_790_000_000_000L + test.testScheduler.currentTime }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val player = PlayerController({ song, _ -> ResolvedStream(url = song.id, cacheKey = song.key) }, SilentJournal, dispatcher) { 0 }
        private val device = Device("手机", now)
        val dislikes = Dislikes(device.context, scope)
        val edits = SongEditStore(device.context)
        private val insights = SongInsights(device.context, device.listening, NeteaseSongFacts(NeteaseTransport(FakeHttp { "{}" }))) { _, _ -> emptyList() }
        private val library = RoamingLibrary(scope, device.context, device.library, device.collections, device.listening, edits, insights) { it.platform != Platform.YOUTUBE }
        var stored: String? = null
        val roaming = open()
        var state = LocalRoamingState()
        var overview: RoamingOverview? = null
        var sources = emptyList<RoamingSource>()
        val queue: List<Song> get() = player.current.queue.songs

        init {
            roaming.observe { state = it }
        }

        fun open() = LocalRoaming(
            scope, player, PlaybackDislikes(dislikes, player, scope, now), library, load = { stored }, save = { stored = it }, savePlaylists = device.library::savePlaylists
        )

        fun watch() {
            roaming.observeOverview { overview = it }
            roaming.observeSources { sources = it }
        }

        suspend fun playlist(name: String, songs: List<Song>): Long {
            device.library.savePlaylist(name, songs)
            return device.library.playlists().single { it.name == name }.id
        }

        suspend fun collect(title: String, songs: List<Song>) =
            device.collections.setSaved(CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, "77", title), saved = true, songs = songs)

        suspend fun listen(song: Song) = device.listening.record(song, 60_000, ListeningSession())

        /** [moods] 和 [tags] 是存在库里的写法 */
        suspend fun analyze(songs: List<Song>, moods: String = "calm,1000", tags: String = "") {
            device.context.database.use {
                for (song in songs) execute(
                    "INSERT OR REPLACE INTO track_insights(song_key, source, chorus, moods, tags, bpm, audio_ms, revision, updated_at) VALUES (?, 'local', NULL, ?, ?, 0, 200000, 9, 0)",
                    song.key, moods, tags
                )
            }
            insights.revision.value++
        }

        suspend fun keepLyrics(song: Song, vararg lines: String, wanted: LyricPreferences = LyricPreferences(), savedAt: Long = 1) = device.context.database.use {
            val text = lines.joinToString(",") { """{"text":"$it","startMs":0,"endMs":0}""" }
            execute(
                "INSERT OR REPLACE INTO lyrics_cache(song_key, payload, saved_at) VALUES (?, ?, ?)",
                LyricsRepository.cacheKey(song, wanted), """{"lines":[$text]}""", savedAt
            )
        }

        /** 数据库在另一条线程上，要真的等一会儿 */
        suspend fun settle(done: () -> Boolean) {
            repeat(600) {
                test.runCurrent()
                if (done()) return
                withContext(Dispatchers.Default) { delay(5) }
            }
            assertTrue(done(), "等不到预期的状态：$overview ${sources.map { "${it.name} ${it.analyzed}/${it.total}" }}")
        }
    }

    private object SilentJournal : PlaybackJournal {
        override suspend fun recordPlay(song: Song) = Unit
        override suspend fun recordListening(song: Song, heardMs: Long, session: ListeningSession) = Unit
        override suspend fun save(name: String, value: String?) = Unit
        override suspend fun load(name: String): String? = null
    }

    private fun roaming(block: suspend TestScope.(Setup) -> Unit) = runTest {
        val setup = Setup(this)
        try {
            block(setup)
        } finally {
            setup.scope.cancel()
        }
    }

    private fun songs(name: String, count: Int) = List(count) { song("$name$it") }

    /** 一次放十首，快听完时再补，直到没有新的；重复的一首也没有 */
    @Test
    fun tenSongsAreQueuedAtATimeUntilTheLibraryRunsOut() = roaming { setup ->
        val all = songs("a", 34)
        setup.playlist("常听", all)
        setup.analyze(all)
        setup.roaming.start()
        runCurrent()
        assertEquals(10, setup.queue.size)
        assertEquals(RoamingPick() to false, setup.state.running to setup.state.isStarting)
        for (expected in listOf(20, 30, 34)) {
            while (setup.player.remainingIn(setup.player.current.queue) > 2) setup.player.next()
            setup.settle { setup.queue.size == expected }
        }
        assertEquals(all.map { it.key }.toSet(), setup.queue.map { it.key }.toSet())
        assertEquals(setup.queue.size, setup.queue.distinctBy { it.key }.size)
    }

    @Test
    fun theOverviewSaysHowManySongsAreStillMissing() = roaming { setup ->
        val all = songs("a", 40)
        setup.playlist("常听", all)
        setup.analyze(all.take(12))
        setup.watch()
        setup.settle { setup.overview?.analyzed == 12 && setup.sources.isNotEmpty() }
        val locked = setup.overview!!
        assertEquals(listOf(40, 30, 0), listOf(locked.total, locked.required, locked.matches))
        assertFalse(locked.isReady || locked.isTooSmall)
        assertTrue(locked.albums.isEmpty())
        val source = setup.sources.single()
        assertEquals(listOf(12, 40, 28), listOf(source.analyzed, source.total, source.remaining.size))

        setup.analyze(all.take(30))
        setup.settle { setup.overview?.isReady == true }
        val open = setup.overview!!
        assertEquals(30, open.matches)
        assertEquals(setup.roaming.feelings.single { it.mood == "calm" }.name, open.albums.first().pick.feeling)
        assertEquals(30, open.albums.first().songCount)
    }

    /** 收藏的歌单、听过的歌都算；选了范围就只看选的。关掉的平台和电台不算 */
    @Test
    fun songsComeFromPlaylistsCollectionsAndTheListeningHistory() = roaming { setup ->
        val own = songs("own", 12)
        // 收藏按安卓的格式存，网易云的编号只能是数字
        val saved = List(11) { song("${900 + it}") }
        val heard = song("heard")
        val id = setup.playlist("常听", own + song("y", platform = Platform.YOUTUBE))
        setup.collect("云端", saved)
        setup.listen(heard)
        setup.analyze(own + saved + heard + song("y", platform = Platform.YOUTUBE))
        setup.watch()
        setup.settle { setup.overview?.total == 24 && setup.sources.size == 2 }
        assertEquals(listOf("常听" to id, "云端" to 0L), setup.sources.map { it.name to it.playlistId })
        assertEquals(listOf(12, 11), setup.sources.map { it.total })

        setup.roaming.choose(RoamingPick(sources = setOf(setup.sources[1].key)))
        setup.settle { setup.overview?.total == 11 }
        assertEquals(10, setup.overview?.required, "歌单不大时按八成算，最少十首")
        setup.roaming.start()
        assertTrue(setup.queue.isNotEmpty() && setup.queue.all { it in saved })
    }

    /** 语种看歌词，纯音乐单独一类；改过的歌词比存下来的准 */
    @Test
    fun kindsComeFromTheStoredLyrics() = roaming { setup ->
        val chinese = songs("zh", 8)
        val japanese = songs("ja", 8)
        val pure = songs("pure", 8)
        val edited = songs("en", 8)
        setup.playlist("常听", chinese + japanese + pure + edited)
        for (song in chinese + edited) setup.keepLyrics(song, "纸船漂过清晨的河", "灯塔照着夜里的海")
        for (song in japanese) setup.keepLyrics(song, "夜の海に灯がともる", "ひとりで歩いてゆく")
        for (song in pure) setup.keepLyrics(song, "纯音乐，请欣赏")
        // 换偏好以前存的那一份还在，以新的为准；没取到歌词的那份不算
        setup.keepLyrics(chinese[0], "Paper boats are floating by", wanted = LyricPreferences(usesAmll = true), savedAt = 0)
        setup.keepLyrics(chinese[1], wanted = LyricPreferences(usesAmll = true), savedAt = 2)
        for (song in edited) setup.edits.save(song, SongEdit(lyric = "[00:01.00]Paper boats are floating by\n[00:05.00]Down the river in the morning"))
        setup.analyze(chinese + japanese + pure + edited)
        setup.watch()
        setup.settle { setup.overview?.isReady == true && setup.overview?.kinds?.size == 4 }
        assertEquals(listOf("instrumental", "language:CHINESE", "language:JAPANESE", "language:WESTERN"), setup.overview?.kinds)

        setup.roaming.choose(RoamingPick(kinds = setOf("instrumental", "language:JAPANESE")))
        setup.settle { setup.overview?.matches == 16 }
        setup.roaming.start()
        assertTrue(setup.queue.all { it in japanese + pure })
    }

    /** 连着点几个类型只换一次歌，换心情马上换；没有合适的歌时原来的接着放 */
    @Test
    fun changingTheChoiceWhileRoamingChangesTheSongs() = roaming { setup ->
        val calm = songs("calm", 20)
        val sad = songs("sad", 20)
        setup.playlist("常听", calm + sad)
        setup.analyze(calm, tags = "民谣")
        setup.analyze(sad, moods = "sad,1000")
        val calmPick = RoamingPick(feeling = setup.roaming.feelings.single { it.mood == "calm" }.name)
        setup.roaming.choose(calmPick)
        assertTrue(setup.queue.isEmpty(), "没在漫游时只是记下来")
        setup.roaming.start()
        assertTrue(setup.queue.all { it in calm })

        val first = setup.scope.async { setup.roaming.choose(calmPick.copy(kinds = setOf("genre:民谣"))) }
        advanceTimeBy(500)
        val second = setup.scope.async { setup.roaming.choose(calmPick.copy(kinds = setOf("genre:民谣", "genre:流行"))) }
        runCurrent()
        val before = setup.queue
        advanceTimeBy(600)
        runCurrent()
        assertEquals(before, setup.queue, "还在点的时候不换歌")
        first.await()
        second.await()
        assertEquals(setOf("genre:民谣", "genre:流行"), setup.state.running?.kinds)

        val sadPick = RoamingPick(feeling = setup.roaming.feelings.single { it.mood == "sad" }.name)
        setup.roaming.choose(sadPick)
        assertTrue(setup.queue.all { it in sad })

        val kept = setup.queue
        val error = assertFailsWith<NeriException> { setup.roaming.choose(RoamingPick(kinds = setOf("genre:爵士"), feeling = sadPick.feeling, scene = "WORKOUT")) }
        assertEquals(ErrorKind.UNAVAILABLE, error.kind)
        runCurrent()
        assertEquals(kept, setup.queue)
        assertEquals(sadPick, setup.state.running)
        setup.roaming.stop()
        runCurrent()
        assertNull(setup.state.running)
        assertEquals(kept, setup.queue, "结束漫游不停歌")
    }

    @Test
    fun theLastChoiceIsRemembered() = roaming { setup ->
        val pick = RoamingPick("SAD", "STUDY", setOf("instrumental", "genre:民谣"), setOf("local:5"))
        setup.roaming.choose(pick)
        setup.settle { setup.stored != null }
        var reopened = LocalRoamingState()
        val subscription: Subscription = setup.open().observe { reopened = it }
        runCurrent()
        assertEquals(pick, reopened.pick)
        subscription.cancel()

        setup.stored = """{"feeling":"GONE","scene":"STUDY","kinds":["language:KLINGON","instrumental"],"later":1}"""
        setup.open().observe { reopened = it }
        runCurrent()
        assertEquals(RoamingPick(scene = "STUDY", kinds = setOf("instrumental")), reopened.pick, "不认得的当作没选")
    }

    /** 名单拦下的只有轮到的才算跳过，不能每补一次就把整个曲库都算一遍 */
    @Test
    fun dislikedSongsThatWereNotReachedAreNotCountedAsSkipped() = roaming { setup ->
        val all = songs("a", 60)
        setup.playlist("常听", all)
        setup.analyze(all)
        val disliked = all.take(30)
        for (song in disliked) setup.dislikes.toggle(song)
        // 说了跳过几次的才计数
        setup.dislikes.apply(DislikeRule(isPermanent = false, skips = 20, days = 0), disliked.map { "SONG|${it.key}" })
        var skipped = -1
        setup.dislikes.observe { list -> skipped = list.count { it.skipped > 0 } }
        runCurrent()
        setup.roaming.start()
        assertEquals(10, setup.queue.size)
        assertTrue(setup.queue.none { it in disliked })
        setup.settle { skipped > 0 }
        assertNotEquals(disliked.size, skipped)
    }

    /** 歌多的自动歌单排前面；选几张一起用时，几张里都有的歌只有一份，存的时候各是各的 */
    @Test
    fun severalAutomaticPlaylistsAreUsedTogether() = roaming { setup ->
        val calm = songs("calm", 9)
        val sad = songs("sad", 12)
        val energetic = songs("energetic", 11)
        setup.playlist("常听", calm + sad + energetic)
        setup.analyze(calm, tags = "民谣")
        setup.analyze(sad, moods = "sad,1000", tags = "民谣")
        setup.analyze(energetic, moods = "energetic,1000")
        setup.watch()
        setup.settle { setup.overview?.isReady == true }
        val albums = setup.overview!!.albums
        assertEquals(albums.map { it.songCount }.sortedDescending(), albums.map { it.songCount })
        fun album(mood: String) = RoamingPick(feeling = setup.roaming.feelings.single { it.mood == mood }.name)
        val folk = RoamingPick(kinds = setOf("genre:民谣"))
        assertTrue(albums.map { it.pick }.containsAll(listOf(album("sad"), album("calm"), folk)))

        val together = setup.roaming.songsIn(listOf(album("sad"), folk))
        assertEquals(21, together.size)
        assertEquals((sad + calm).toSet(), together.toSet())
        assertTrue(setup.roaming.songsIn(emptyList()).isEmpty())

        assertEquals(listOf("伤感", "常听 2"), setup.roaming.saveAlbums(listOf(album("sad"), folk), listOf("伤感", "常听")))
        setup.settle { setup.sources.size == 3 }
        assertEquals(mapOf("常听" to 32, "伤感" to 12, "常听 2" to 21), setup.sources.associate { it.name to it.total })
    }

    /** 从自动歌单里开始的只放那一张，卡片上选着的不变 */
    @Test
    fun anAutomaticPlaylistCanBeRoamedOnItsOwn() = roaming { setup ->
        val calm = songs("calm", 20)
        val sad = songs("sad", 20)
        setup.playlist("常听", calm + sad)
        setup.analyze(calm)
        setup.analyze(sad, moods = "sad,1000")
        val album = RoamingPick(feeling = setup.roaming.feelings.single { it.mood == "sad" }.name)
        assertEquals(sad.toSet(), setup.roaming.albumSongs(album).toSet())
        setup.roaming.start(album)
        runCurrent()
        assertTrue(setup.queue.isNotEmpty() && setup.queue.all { it in sad })
        assertEquals(RoamingPick() to album, setup.state.pick to setup.state.running)
    }
}
