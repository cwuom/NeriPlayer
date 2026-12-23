package moe.ouom.neriplayer.kmp

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchCandidate
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricTimelineFit
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.data.sync.engine.BiliVideoIds
import moe.ouom.neriplayer.kmp.app.CompletionState
import moe.ouom.neriplayer.kmp.app.SongCompleter
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.platform.completion.SongCompletionSources
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionFilter
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionOptions
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPart
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionPhase
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionScope
import moe.ouom.neriplayer.ui.screen.playlist.completion.SongCompletionStage

/** 批量补全歌曲信息：找歌和核对是安卓的，这里看结果有没有正确写进 iOS 的曲库 */
class SongCompleterTest {
    /** 只认得《晴天》，歌词前面带着制作信息 */
    private class FakeSources : SongCompletionSources {
        /** 不为空时，搜索停在这里 */
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun search(keyword: String): List<SongSearchInfo> {
            gate?.await()
            if ("晴天" !in keyword) return emptyList()
            return listOf(SongSearchInfo("7", "晴天", "周杰伦", "4:29", MusicPlatform.QQ_MUSIC, "叶惠美", "https://qq/cover.jpg"))
        }

        override suspend fun matchLyrics(request: EditableLyricMatchRequest): List<RankedEditableLyricMatch> {
            if (request.trackName != "晴天" && request.trackName != "歌 1") return emptyList()
            val found = EditableLyricMatchCandidate(
                "qq7", EditableLyricMatchSource.QQ_MUSIC, "晴天", "周杰伦", lyrics = "[00:00.00]作词：周杰伦\n[00:02.00]作曲：周杰伦\n[00:29.00]故事的小黄花\n[00:32.00]从出生那年就飘着",
                translatedLyrics = "[00:29.00]the little yellow flower"
            )
            return listOf(RankedEditableLyricMatch(found, 100, 0, EditableLyricMatchConfidence.HIGH, timelineFit = EditableLyricTimelineFit.FITS))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val device = Device("手机") { 1_790_000_000_000L }
    private val edits = SongEditStore(device.context)
    private val sources = FakeSources()
    private val playing = Channel<List<Song>>(Channel.UNLIMITED)
    private fun completer() = SongCompleter(scope, device.library, edits, sources, prefersWordTimed = { true }) { playing.trySend(it) }
    private val completer = completer()
    private val states = Channel<CompletionState?>(Channel.UNLIMITED)
    private val rewritten = Channel<Set<String>>(Channel.UNLIMITED)

    init {
        completer.attach(onLyrics = { rewritten.trySend(it) }, onFinish = { _, _ -> })
        completer.observe { states.trySend(it) }
    }

    @AfterTest
    fun stop() = scope.cancel()

    private suspend fun until(condition: (CompletionState?) -> Boolean): CompletionState? = withContext(Dispatchers.Default) {
        withTimeout(20_000) {
            var state = states.receive()
            while (!condition(state)) state = states.receive()
            state
        }
    }

    private suspend fun until(stage: SongCompletionStage): CompletionState = assertNotNull(until { it?.stage == stage })

    private fun video(index: Int, title: String = "周杰伦《晴天》MV 官方完整版 4K") = Song(
        platform = Platform.BILIBILI, id = checkNotNull(BiliVideoIds.toBvid(170_000L + index)), title = title, artist = "搬运工", durationMs = 269_000,
        coverUrl = "https://bili/$index.jpg"
    )

    private suspend fun playlist(songs: List<Song>): Long {
        device.library.ensureFavorites()
        return device.library.createPlaylist("跑步").also { device.library.addToPlaylist(it, songs) }
    }

    private fun start(songs: List<Song>, options: SongCompletionOptions = SongCompletionOptions()): Boolean = completer.start(completer.sort(songs), options)

    @Test
    fun aVideoGetsItsRealNameCoverAndLyrics() = runTest {
        val id = playlist(listOf(video(1), song("2")))
        device.library.recordPlay(video(1))
        assertTrue(start(device.library.playlistSongs(id)))
        val review = until(SongCompletionStage.REVIEW)
        val row = review.rows.single()
        assertEquals("晴天" to "周杰伦", row.newTitle to row.newArtist)
        assertTrue(row.hasSelection && row.isAllSelected && !row.needsCheck)
        assertNull(edits.edit(video(1).key), "确认之前什么都不写")

        assertTrue(completer.save())
        val finished = until(SongCompletionStage.FINISHED)
        assertEquals(1 to listOf("https://qq/cover.jpg"), finished.saved to finished.covers)
        assertEquals(setOf(video(1).key), rewritten.receive())
        val shown = device.library.playlistSongs(id).first()
        assertEquals(listOf("晴天", "周杰伦", "https://qq/cover.jpg"), listOf(shown.title, shown.artist, shown.coverUrl))
        assertEquals("晴天", device.library.recentlyPlayed(1).single().song.title)
        assertEquals(video(1), edits.original(shown), "原来的标题和封面还能恢复")
        assertEquals(listOf(shown, song("2")), edits.decorate(listOf(video(1), song("2"))), "平台列表里也换成新的")
        assertEquals(listOf(shown), playing.receive(), "队列里的也要换")
        val edit = assertNotNull(edits.edit(shown.key))
        assertFalse("作词" in edit.lyric.orEmpty(), "制作信息不算歌词")
        assertTrue("故事的小黄花" in edit.lyric.orEmpty())
        assertEquals(listOf("QQ_MUSIC", "qq7"), listOf(edit.lyricSource, edit.lyricSongId))
        assertEquals("", edit.romanization)

        // 同步出去的和安卓写的一样
        device.sync.snapshot().use { data ->
            val sent = data.data.playlists.single { it.name == "跑步" }.songs.single { it.channelId == "bilibili" }
            assertEquals(listOf(video(1).title, "晴天", "周杰伦"), listOf(sent.name, sent.customName, sent.customArtist))
            assertEquals(edit.lyric, sent.matchedLyric)
            assertEquals(true, sent.lyricSyncEdited)
            assertTrue(sent.lyricSyncRevision > 0)
            assertEquals("晴天", data.data.recentPlays.single().song.customName)
        }
    }

    @Test
    fun songsAreSavedInBatches() = runTest {
        val videos = (1..30).map { video(it) }
        val id = playlist(videos)
        assertTrue(start(videos))
        until(SongCompletionStage.REVIEW)
        val before = device.context.revision.value to device.context.mutationVersion
        assertTrue(completer.save())
        assertEquals(30, until(SongCompletionStage.FINISHED).saved)
        // 每批 25 首写一次、刷新一次
        assertEquals(before.first + 2 to before.second + 2, device.context.revision.value to device.context.mutationVersion)
        assertEquals(setOf("晴天"), device.library.playlistSongs(id).map { it.title }.toSet())
        assertEquals(listOf(25, 5), List(2) { playing.receive().size })
    }

    @Test
    fun nothingIsWrittenWithoutConfirming() = runTest {
        val gate = CompletableDeferred<Unit>()
        sources.gate = gate
        assertTrue(start(listOf(video(1), video(2))))
        until(SongCompletionStage.ANALYZING)
        assertFalse(completer.start(completer.sort(listOf(video(3))), SongCompletionOptions()), "一次只做一批")
        completer.stop()
        assertTrue(until(SongCompletionStage.REVIEW).wasStopped)
        assertFalse(completer.save())
        completer.dismiss()
        until { it == null }

        sources.gate = null
        assertTrue(start(listOf(video(1))))
        val row = until(SongCompletionStage.REVIEW).rows.single()
        completer.select(row.key, false)
        assertEquals(0, assertNotNull(until { it?.selected == 0 }).selected)
        assertFalse(completer.save())
        completer.dismiss()
        until { it == null }
        assertTrue(edits.stored(listOf(video(1).key, video(2).key)).isEmpty())
    }

    @Test
    fun ownEditsAreKept() = runTest {
        val edited = SongEdit(title = "我起的名字", lyric = "[00:01.00]自己写的", lyricOffsetMs = 300)
        val id = playlist(listOf(video(1)))
        edits.save(video(1), edited)
        assertTrue(start(device.library.playlistSongs(id)))
        val row = until(SongCompletionStage.REVIEW).rows.single()
        assertEquals("我起的名字", row.title)
        assertFalse(row.wants(SongCompletionPart.NAMES) || row.wants(SongCompletionPart.LYRICS))
        completer.dismiss()
        until { it == null }

        // 重新找时照原来的标题找；只保存封面，别的一个字都不动
        assertTrue(start(device.library.playlistSongs(id), SongCompletionOptions(redo = true)))
        val again = until(SongCompletionStage.REVIEW).rows.single()
        assertEquals("晴天", again.newTitle)
        completer.select(again.key, SongCompletionPart.NAMES, false)
        completer.select(again.key, SongCompletionPart.LYRICS, false)
        until { it?.rows?.single()?.let { row -> row.saves(SongCompletionPart.COVER) && !row.isAllSelected && !row.saves(SongCompletionPart.LYRICS) } == true }
        assertTrue(completer.save())
        until(SongCompletionStage.FINISHED)
        assertEquals(edited.copy(coverUrl = "https://qq/cover.jpg"), edits.edit(video(1).key))
    }

    @Test
    fun onlyOnlineSongsAreTouched() = runTest {
        val songs = listOf(song("1"), song("a.mp3", platform = Platform.LOCAL), song("p/9", platform = Platform.SUBSONIC), song("v1:com.example.demo:MQ", platform = Platform.MOD), video(1, "日常 vlog"))
        val sorted = completer.sort(songs)
        assertEquals(2 to 1, sorted.total to sorted.videos)
        assertEquals(SongCompletionScope.ALL_ONLINE, completer.sort(songs.take(4)).fitting(SongCompletionOptions()).scope)
        assertFalse(completer.sort(songs.subList(1, 4)).canStart(SongCompletionOptions(scope = SongCompletionScope.ALL_ONLINE)))

        assertTrue(start(songs, SongCompletionOptions(scope = SongCompletionScope.ALL_ONLINE)))
        val review = until(SongCompletionStage.REVIEW)
        assertEquals(2, review.total)
        assertEquals(1 to 1, review.count(SongCompletionFilter.READY) to review.count(SongCompletionFilter.REST))
        val row = review.rows.single { it.phase == SongCompletionPhase.READY }
        assertEquals("netease:1", row.song.key)
        assertFalse(row.offers(SongCompletionPart.NAMES), "平台自己的歌名是准的")
        completer.show(SongCompletionFilter.REST)
        assertEquals("日常 vlog", assertNotNull(until { it?.filter == SongCompletionFilter.REST }).rows.single().title)
    }

    @Test
    fun theLastChoicesAreRememberedExceptLookingAgain() = runTest {
        assertTrue(start(listOf(video(1)), SongCompletionOptions(parts = setOf(SongCompletionPart.COVER), redo = true, parallelism = 3)))
        until(SongCompletionStage.REVIEW)
        val expected = SongCompletionOptions(parts = setOf(SongCompletionPart.COVER), parallelism = 3)
        assertEquals(expected, completer.options())
        withContext(Dispatchers.Default) { withTimeout(20_000) { while (completer().options() != expected) delay(20) } }
    }
}
