package moe.ouom.neriplayer.kmp

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchConfidence
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricTimelineFit
import moe.ouom.neriplayer.kmp.app.CurationFiles
import moe.ouom.neriplayer.kmp.app.CurationState
import moe.ouom.neriplayer.kmp.app.EmbeddedAssets
import moe.ouom.neriplayer.kmp.app.FileTag
import moe.ouom.neriplayer.kmp.app.PreparedCover
import moe.ouom.neriplayer.kmp.app.SongCuration
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.lyrics.LyricsRepository
import moe.ouom.neriplayer.kmp.lyrics.NeteaseLyricSearch
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationCoverMode
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationItemPhase
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationLyricMode
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationLyricOrigin
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationLyricProposal
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationOptions
import moe.ouom.neriplayer.ui.screen.playlist.curation.LocalCurationStage

/** 整个歌单补歌词和封面：流程是安卓的，这里看它和 iOS 这边的文件接得对不对 */
class SongCurationTest {
    /** 旁边都有 .lrc 和 cover.jpg，歌词和封面都从本机来，不用联网 */
    private class FakeFiles : CurationFiles {
        var broken = emptySet<String>()
        /** 几首歌是同时写的，直接往 HashMap 里放会丢掉其中一首 */
        private val saved = MutableStateFlow(emptyMap<String, Pair<List<FileTag>, String?>>())
        val written get() = saved.value
        val outcomes = Channel<Pair<Int, Int>>(Channel.UNLIMITED)

        override fun inspect(song: Song, done: (EmbeddedAssets?) -> Unit) = done(if (song.id == "x.wav") null else EmbeddedAssets(0, 0, 4_000_000, "mp3"))
        override fun sidecarLyrics(song: Song, done: (String?) -> Unit) = done("[00:01.00]第一句\n[00:05.00]第二句")
        override fun folderCover(song: Song, done: (String?) -> Unit) = done("file:///music/cover.jpg")
        override fun prepareCover(reference: String, maxEdge: Int, done: (PreparedCover?) -> Unit) = done(PreparedCover("$reference#$maxEdge", 90_000, maxEdge, maxEdge))
        override fun write(song: Song, tags: List<FileTag>, cover: String?, done: (Boolean) -> Unit) {
            if (song.id !in broken) saved.update { it + (song.id to (tags to cover)) }
            done(song.id !in broken)
        }
        override fun finished(applied: Int, failed: Int) { outcomes.trySend(applied to failed) }
        override fun clear() = Unit
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val http = FakeHttp { """{"code":200}""" }
    private val device = Device("手机") { 1_790_000_000_000L }
    private val edits = SongEditStore(device.context)
    private val lyrics = LyricsRepository(device.context.database, NeteaseApi(NeteaseTransport(http)), BiliApi(http), edits)
    private val files = FakeFiles()
    private fun curation() = SongCuration(scope, device.library, lyrics, edits, device.context::notifyChanged) { null }.also { it.attach(files) }
    private val curation = curation()
    private val states = Channel<CurationState?>(Channel.UNLIMITED)
    private val options = LocalCurationOptions(lyricMode = LocalCurationLyricMode.FILL_MISSING, coverMode = LocalCurationCoverMode.FILL_MISSING, useOnlineCover = false)

    @AfterTest
    fun stop() = scope.cancel()

    private suspend fun until(condition: (CurationState) -> Boolean): CurationState = withContext(Dispatchers.Default) {
        withTimeout(20_000) {
            while (true) states.receive()?.takeIf(condition)?.let { return@withTimeout it }
            @Suppress("UNREACHABLE_CODE") error("closed")
        }
    }

    private fun local(id: String) = song(id, platform = Platform.LOCAL)

    @Test
    fun aWholePlaylistGetsLyricsAndCoversFromItsFolder() = runTest {
        curation.observe { states.trySend(it) }
        assertTrue(curation.start(listOf(local("a.mp3"), local("b.mp3"), local("x.wav")), options))
        val ready = until { it.stage == LocalCurationStage.REVIEW && it.rows.isNotEmpty() }
        assertEquals(3, ready.total)
        assertEquals(2, ready.ready)
        assertEquals(1, ready.unsupported)
        val first = ready.rows.single { it.song.id == "a.mp3" }
        assertNull(first.lyric?.source, "旁边的 .lrc 不算哪个平台的")
        assertEquals("file:///music/cover.jpg", first.cover?.reference?.substringBefore('#'))
        assertTrue(files.written.isEmpty(), "确认之前什么都不写")

        curation.setWritesCover(first.key, false)
        files.broken = setOf("b.mp3")
        assertTrue(curation.apply())
        val done = until { it.stage == LocalCurationStage.FINISHED && it.rows.isNotEmpty() }
        assertEquals(1 to 1, done.applied to done.failed)
        assertEquals(LocalCurationItemPhase.FAILED, done.rows.single { it.song.id == "b.mp3" }.phase)
        val (tags, cover) = assertNotNull(files.written["a.mp3"])
        assertNull(cover)
        assertTrue(tags.any { "第一句" in it.value }, tags.joinToString { it.name })
        assertNull(edits.edit("local:a.mp3"), "本来就在旁边的歌词不用再记一份")

        files.broken = emptySet()
        assertTrue(curation.retryFailed())
        until { it.stage == LocalCurationStage.FINISHED && it.applied == 2 }
        assertNotNull(files.written["b.mp3"]?.second)
        curation.dismiss()
    }

    /** 分析完还没确认的时候，用户自己给其中一首存了歌词，不能再拿找来的盖掉 */
    @Test
    fun lyricsSavedDuringTheReviewWin() = runTest {
        curation.observe { states.trySend(it) }
        assertTrue(curation.start(listOf(local("a.mp3"), local("b.mp3")), options))
        until { it.stage == LocalCurationStage.REVIEW && it.rows.isNotEmpty() }
        edits.save(local("a.mp3"), SongEdit(lyric = "[00:01.00]我自己写的"))
        assertTrue(curation.apply())
        val done = until { it.stage == LocalCurationStage.FINISHED && it.applied == 2 }
        assertEquals(1 to 2, done.kept to done.written, "封面写了，歌词留着用户的，两样都要说清楚")
        val (tags, cover) = assertNotNull(files.written["a.mp3"])
        assertTrue(tags.isEmpty(), tags.joinToString { it.name })
        assertNotNull(cover)
        assertTrue(assertNotNull(files.written["b.mp3"]).first.any { "第一句" in it.value })
        assertEquals("[00:01.00]我自己写的", edits.edit("local:a.mp3")?.lyric)
        curation.dismiss()
    }

    /** 写文件的工夫，别的设备上改的歌词同步过来了，不能再拿网上找来的盖掉 */
    @Test
    fun lyricsThatArriveDuringTheWriteWin() = runTest {
        val found = LocalCurationLyricProposal(
            "[00:01.00]网上找来的", null, null, LocalCurationLyricOrigin.ONLINE, source = null, matchedTitle = "", matchedArtist = "",
            EditableLyricMatchConfidence.HIGH, EditableLyricTimelineFit.UNKNOWN, hasWordTiming = false
        )
        curation.remember(local("a.mp3"), found, revision = 0)
        assertEquals("[00:01.00]网上找来的", edits.edit("local:a.mp3")?.lyric)
        val analysed = edits.lyricRevision("local:a.mp3")
        edits.save(local("a.mp3"), SongEdit(lyric = "[00:01.00]别的设备上写的"))
        curation.remember(local("a.mp3"), found, analysed)
        assertEquals("[00:01.00]别的设备上写的", edits.edit("local:a.mp3")?.lyric)
    }

    /** 只补歌词，又被用户自己改过了：什么也没写，不能算写好了 */
    @Test
    fun aSongThatNothingWasWrittenToIsNotCountedAsDone() = runTest {
        curation.observe { states.trySend(it) }
        assertTrue(curation.start(listOf(local("a.mp3"), local("b.mp3")), options.copy(coverMode = LocalCurationCoverMode.SKIP)))
        until { it.stage == LocalCurationStage.REVIEW && it.rows.isNotEmpty() }
        edits.save(local("a.mp3"), SongEdit(lyric = "[00:01.00]我自己写的"))
        assertTrue(curation.apply())
        val done = until { it.stage == LocalCurationStage.FINISHED && it.applied == 2 }
        assertEquals(1 to 1, done.kept to done.written)
        assertEquals(setOf("b.mp3"), files.written.keys)
        assertEquals(1 to 0, withContext(Dispatchers.Default) { withTimeout(20_000) { files.outcomes.receive() } })
        curation.dismiss()
    }

    @Test
    fun theLastChoicesAreRemembered() = runTest {
        assertFalse(curation.start(listOf(local("a.mp3")), options.copy(lyricMode = LocalCurationLyricMode.SKIP, coverMode = LocalCurationCoverMode.SKIP)))
        curation.observe { states.trySend(it) }
        val chosen = options.copy(lyricMode = LocalCurationLyricMode.SKIP, useFolderCover = false, writeParallelism = 1)
        assertTrue(curation.start(listOf(local("a.mp3")), chosen))
        until { it.stage != LocalCurationStage.ANALYZING }
        withContext(Dispatchers.Default) {
            withTimeout(20_000) { while (curation().options() != chosen) kotlinx.coroutines.delay(20) }
        }
    }

    /** 一次改几百首时，界面等全部改完再刷新一次，改过的歌名马上就认 */
    @Test
    fun quietSavesDoNotRefreshThePages() = runTest {
        val before = device.context.revision.value
        edits.save(song("1"), SongEdit(title = "改过的"), isQuiet = true)
        assertEquals(before, device.context.revision.value)
        assertEquals("改过的", edits.decorate(song("1")).title)
        assertEquals("改过的", edits.edit("netease:1")?.title)
        edits.save(song("1"), SongEdit())
        assertEquals(song("1").title, edits.decorate(song("1")).title)
        assertTrue(device.context.revision.value > before)
    }

    /** 歌词接口不带歌名。十首歌同时在搜，早先搜到的可能已经忘了，要再问一次，不然对不上名字会被丢掉 */
    @Test
    fun lyricsKeepTheirSongNames() = runTest {
        val http = FakeHttp { request ->
            if ("/song/detail" in request.url) """{"code":200,"songs":[{"id":5,"name":"晴天","ar":[{"id":1,"name":"周杰伦"}],"al":{}}]}"""
            else """{"code":200,"lrc":{"lyric":"[00:01.00]故事的小黄花"}}"""
        }
        val found = NeteaseLyricSearch(NeteaseApi(NeteaseTransport(http))).getSongInfo("5")
        assertEquals("晴天" to "周杰伦", found.songName to found.singer)
    }
}
