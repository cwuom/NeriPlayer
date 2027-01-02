package moe.ouom.neriplayer.core.player.lyrics.align

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.insight.PlayingAudio
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryLyricAlignerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val engine = FakeEngine()
    private val installed = MutableStateFlow<LyricAlignAssets?>(assetsOf("m1"))
    private val song = SongItem(1L, "晴天", "周杰伦", "Bilibili|BV1", 0L, 60_000L, null)
    private val longer = List(3) { LyricEntry("第${"一二三"[it]}行", it * 1_000L, (it + 1) * 1_000L) }
    private val long = listOf(LyricEntry("晴天", 0L, 1_000L), LyricEntry("花海", 1_000L, 2_000L))
    private var temporary: File? = null
    private var reachable = true

    @Test
    fun `the song is heard once and the lyrics with the most matching lines win`() = library { library ->
        val timing = library.time({ song }, listOf(long, longer)) as LibraryLyricTiming.Timed

        assertEquals(1, timing.index)
        assertEquals(3 to 3, timing.alignedLines to timing.totalLines)
        assertTrue(timing.lyrics.lyrics.all { !it.words.isNullOrEmpty() })
        assertEquals(1, engine.listened)
        assertTrue(engine.songs.single().closed)
        assertFalse(temporary!!.exists())
    }

    @Test
    fun `lyrics with their own words are only moved when one shift fits`() = library { library ->
        // 比唱的早 300 毫秒，字长和听出来的 400 毫秒不一样
        val worded = listOf("晴天", "花海", "稻香").mapIndexed { index, text ->
            val start = 700L + index * 1_000L
            LyricEntry(text, start, start + 1_000L, words = listOf(WordTiming(start, start + 350L, 1), WordTiming(start + 500L, start + 750L, 1)))
        }

        val timing = library.time({ song }, listOf(worded)) as LibraryLyricTiming.Timed

        val words = timing.lyrics.lyrics.flatMap { it.words.orEmpty() }
        assertEquals(List(6) { 1_000L + it * 500L }, words.map { it.startTimeMs })
        assertEquals(List(6) { if (it % 2 == 0) 350L else 250L }, words.map { it.endTimeMs - it.startTimeMs })
    }

    @Test
    fun `each candidate is stored for the offset it will be played with`() = library(offset = { it.userLyricOffsetMs }) { library ->
        val plain = library.time({ song }, listOf(long)) as LibraryLyricTiming.Timed
        val late = library.time({ song.copy(userLyricOffsetMs = 1_000L) }, listOf(long)) as LibraryLyricTiming.Timed

        val starts = { timing: LibraryLyricTiming.Timed -> timing.lyrics.lyrics.flatMap { it.words.orEmpty() }.map { it.startTimeMs } }
        assertEquals(starts(plain).map { it + 1_000L }, starts(late))
    }

    @Test
    fun `lyrics that are mostly inaudible belong to another song`() = library { library ->
        engine.trusted = false
        assertEquals(LibraryLyricTiming.NoMatch, library.time({ song }, listOf(long, longer)))

        assertEquals(LibraryLyricTiming.NoMatch, library.time({ song }, listOf(listOf(LyricEntry("♪", 0L, 1_000L)))))
        assertEquals(1, engine.listened)
    }

    @Test
    fun `a busy decoder is tried again and an unreadable song is skipped`() = library { library ->
        engine.busy = 2
        assertTrue(library.time({ song }, listOf(long)) is LibraryLyricTiming.Timed)

        engine.busy = LibraryLyricAligner.DECODER_ATTEMPTS
        assertEquals(LibraryLyricTiming.Unavailable, library.time({ song }, listOf(long)))

        engine.busy = 0
        engine.error = IOException("broken")
        assertEquals(LibraryLyricTiming.Unavailable, library.time({ song }, listOf(long)))
        assertFalse(temporary!!.exists())
    }

    @Test
    fun `the audio of the next songs is fetched while one is being listened to`() = library { library ->
        val arrived = CompletableDeferred<Unit>()
        beforeAudio = { arrived.await() }
        val timings = List(3) { async { library.time({ song }, listOf(long)) } }
        runCurrent()
        assertEquals("nobody waits for the others", 3, requested)
        assertEquals(0, engine.listened)

        arrived.complete(Unit)
        assertTrue(timings.awaitAll().all { it is LibraryLyricTiming.Timed })
        assertEquals(3, engine.listened)
    }

    @Test
    fun `nothing is heard without audio or without a model`() = library { library ->
        reachable = false
        assertEquals(LibraryLyricTiming.Unavailable, library.time({ song }, listOf(long)))

        reachable = true
        installed.value = null
        assertFalse(library.installed.first())
        assertEquals(LibraryLyricTiming.Unavailable, library.time({ song }, listOf(long)))
        assertEquals(0, engine.listened)
    }

    private var requested = 0
    private var beforeAudio: suspend () -> Unit = {}

    private fun library(offset: (SongItem) -> Long = { 0L }, body: suspend TestScope.(LibraryLyricAligner) -> Unit) = runTest {
        val aligner = LyricAligner(
            port = NothingPlaying(installed),
            engine = engine,
            store = LyricAlignmentStore(File(folder.root, "alignments")),
            choices = LyricChoices(MarkedLyrics(File(folder.root, "recalibrated")), MarkedLyrics(File(folder.root, "kept"))),
            scope = backgroundScope,
            dispatcher = StandardTestDispatcher(testScheduler)
        )
        val audio: suspend (SongItem) -> FetchedAudio? = {
            requested++
            beforeAudio()
            temporary = File(folder.root, "song").apply { writeText("audio") }
            FetchedAudio(TrackAudio.Local("/song"), temporary).takeIf { reachable }
        }
        body(LibraryLyricAligner(aligner, installed, { true }, audio, offset))
    }

    private class NothingPlaying(override val installedAssets: Flow<LyricAlignAssets?>) : LyricAlignPort {
        override val assets: Flow<LyricAlignAssets?> = installedAssets
        override val alwaysCalibrate = MutableStateFlow(false)
        override val media = MutableSharedFlow<Any?>()

        override fun recordingOf(song: SongItem, playing: PlayingAudio): String? = null

        override suspend fun playingAudio(song: SongItem): PlayingAudio? = null

        override suspend fun fetchAudio(song: SongItem, playing: PlayingAudio): FetchedAudio? = null
    }
}
