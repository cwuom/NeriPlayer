package moe.ouom.neriplayer.core.player.lyrics.align

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.insight.PlayingAudio
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.core.player.lyrics.align.engine.AlignableSong
import moe.ouom.neriplayer.core.player.lyrics.align.engine.LyricAlignEngine
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.lyrics.align.LyricAlignPlan
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import moe.ouom.neriplayer.lyrics.align.planLyricAlignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LyricAlignerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val port = FakePort()
    private val engine = FakeEngine()
    private val song = SongItem(1L, "song", "artist", "album", 1L, 60_000L, null)
    private val entries = listOf(LyricEntry("晴天", 1_000L, 2_000L), LyricEntry("花海", 2_000L, 3_000L))

    @Test
    fun `a cached song is listened to once and its words get their own times`() = alignerTest { aligner ->
        val updates = aligner.align(song, entries) { 0L }.toListUntilDone()

        assertEquals(
            listOf(LyricAlignUpdate.Listening(0f), LyricAlignUpdate.Listening(0.5f), LyricAlignUpdate.Listening(1f)),
            updates.dropLast(1)
        )
        val aligned = updates.last() as LyricAlignUpdate.Aligned
        assertEquals(2, aligned.alignedLines)
        assertEquals(2, aligned.totalLines)
        assertEquals(listOf(1, 1), aligned.lyrics.lyrics.first().words?.map { it.charCount })
    }

    @Test
    fun `lyrics that already have words and empty lyrics are left alone`() = alignerTest { aligner ->
        val timed = entries.map { it.copy(words = listOf(WordTiming(it.startTimeMs, it.endTimeMs, 2))) }

        assertEquals(LyricAlignUpdate.Idle, aligner.align(song, timed) { 0L }.first())
        assertEquals(LyricAlignUpdate.Idle, aligner.align(song, emptyList()) { 0L }.first())
        assertEquals(0, engine.listened)
    }

    @Test
    fun `nothing happens until the feature is on and the files are installed`() = alignerTest { aligner ->
        port.assets.value = null
        val updates = collect(aligner)
        runCurrent()
        assertEquals(listOf(LyricAlignUpdate.Idle), updates)

        port.assets.value = assets("m1")
        runCurrent()

        assertTrue(updates.last() is LyricAlignUpdate.Aligned)
    }

    @Test
    fun `turning the feature off brings the original lyrics back`() = alignerTest { aligner ->
        val updates = collect(aligner)
        runCurrent()

        port.assets.value = null
        runCurrent()

        assertEquals(LyricAlignUpdate.Idle, updates.last())
    }

    @Test
    fun `a song that is not cached is listened to from a separate copy`() = alignerTest { aligner ->
        port.playing = PlayingAudio("a", ready = null)
        val updates = collect(aligner)
        runCurrent()
        assertEquals(listOf(LyricAlignUpdate.WaitingForAudio), updates)
        assertEquals(0, port.fetches)

        advanceTimeBy(LyricAligner.AUDIO_POLL_MS + 1)

        assertEquals(LyricAlignUpdate.Listening(0f), updates[1])
        assertTrue(updates.last() is LyricAlignUpdate.Aligned)
        assertEquals(listOf("/fetched"), engine.heardAudio.map { it.identity })
        assertFalse(port.copy.exists())
    }

    @Test
    fun `nothing is fetched when the song is cached by the second look`() = alignerTest { aligner ->
        port.playing = PlayingAudio("a", ready = null)
        val updates = collect(aligner)
        runCurrent()

        port.playing = cached("a")
        advanceTimeBy(LyricAligner.AUDIO_POLL_MS + 1)

        assertTrue(updates.last() is LyricAlignUpdate.Aligned)
        assertEquals(0, port.fetches)
    }

    @Test
    fun `a song that cannot be fetched is asked for once and then waits for its cache`() = alignerTest { aligner ->
        port.playing = PlayingAudio("a", ready = null)
        port.fetchable = false
        val updates = collect(aligner)
        advanceTimeBy(LyricAligner.AUDIO_POLL_MS * 20)
        assertEquals(LyricAlignUpdate.WaitingForAudio, updates.last())
        assertEquals(1, port.fetches)

        port.playing = cached("a")
        advanceTimeBy(LyricAligner.AUDIO_POLL_MS + 1)

        assertTrue(updates.last() is LyricAlignUpdate.Aligned)
    }

    @Test
    fun `a fetched copy that cannot be read does not give up on the cached one`() = alignerTest { aligner ->
        port.playing = PlayingAudio("a", ready = null)
        engine.error = IOException("not audio")
        val updates = collect(aligner)
        advanceTimeBy(LyricAligner.AUDIO_POLL_MS * 3)
        assertEquals(LyricAlignUpdate.WaitingForAudio, updates.last())
        assertFalse(port.copy.exists())

        engine.error = null
        port.playing = cached("a")
        advanceTimeBy(LyricAligner.AUDIO_POLL_MS + 1)

        assertTrue(updates.last() is LyricAlignUpdate.Aligned)
    }

    @Test
    fun `a busy decoder is not mistaken for a song that cannot be fetched`() = alignerTest { aligner ->
        port.playing = PlayingAudio("a", ready = null)
        engine.busy = 1
        val updates = collect(aligner)
        advanceTimeBy(LyricAligner.AUDIO_POLL_MS + 1)
        assertEquals(LyricAlignUpdate.Listening(0f), updates.last())

        advanceTimeBy(LyricAligner.DECODER_RETRY_MS + 1)

        assertTrue(updates.last() is LyricAlignUpdate.Aligned)
        assertEquals(2, port.fetches)
    }

    @Test
    fun `leaving the page while the copy is being read deletes it`() = alignerTest { aligner ->
        port.playing = PlayingAudio("a", ready = null)
        engine.gate = CompletableDeferred()
        val page = launch { aligner.align(song, entries) { 0L }.collect {} }
        advanceTimeBy(LyricAligner.AUDIO_POLL_MS + 1)
        assertTrue(port.copy.exists())

        page.cancel()
        runCurrent()

        assertFalse(port.copy.exists())
    }

    @Test
    fun `it waits until the player reaches the song`() = alignerTest { aligner ->
        port.playing = null
        val updates = collect(aligner)
        runCurrent()
        assertEquals(listOf(LyricAlignUpdate.WaitingForAudio), updates)

        port.playing = cached("a")
        advanceTimeBy(LyricAligner.AUDIO_POLL_MS + 1)

        assertTrue(updates.last() is LyricAlignUpdate.Aligned)
    }

    @Test
    fun `a stored result is shown before the song is cached and without listening`() = alignerTest { aligner ->
        aligner.await(song, entries) { 0L }
        port.playing = PlayingAudio("a", ready = null)

        val updates = aligner.align(song, entries) { 0L }.toListUntilDone()

        assertTrue(updates.single() is LyricAlignUpdate.Aligned)
        assertEquals(1, engine.listened)
    }

    @Test
    fun `other lyrics for the same song are aligned without listening again`() = alignerTest { aligner ->
        aligner.await(song, entries) { 0L }

        val other = aligner.await(song, entries.map { it.copy(startTimeMs = it.startTimeMs + 500L) }) { 0L }

        assertTrue(other != null)
        assertEquals(1, engine.listened)
    }

    @Test
    fun `what was heard is released after a while or when another song is heard`() = alignerTest { aligner ->
        aligner.await(song, entries) { 0L }
        assertFalse(engine.songs[0].closed)
        advanceTimeBy(LyricAligner.KEEP_HEARD_MS + 1)
        assertTrue(engine.songs[0].closed)

        port.playing = cached("b")
        aligner.await(song, entries) { 0L }
        port.playing = cached("c")
        aligner.await(song, entries) { 0L }

        assertTrue(engine.songs[1].closed)
        assertFalse(engine.songs[2].closed)
    }

    @Test
    fun `a new recording of the same song is aligned again`() = alignerTest { aligner ->
        val updates = collect(aligner)
        runCurrent()

        port.playing = cached("b")
        port.media.emit("b")
        runCurrent()

        assertEquals(2, engine.listened)
        assertTrue(updates.last() is LyricAlignUpdate.Aligned)
    }

    @Test
    fun `two pages asking for the same lyrics share one calculation`() = alignerTest { aligner ->
        engine.gate = CompletableDeferred()
        val first = async { aligner.await(song, entries) { 0L } }
        val second = async { aligner.await(song, entries) { 0L } }
        runCurrent()
        engine.gate.complete(Unit)

        assertEquals(first.await(), second.await())
        assertEquals(1, engine.listened)
    }

    @Test
    fun `leaving the page stops the work and lets the next one start`() = alignerTest { aligner ->
        engine.gate = CompletableDeferred()
        val page = launch { aligner.align(song, entries) { 0L }.collect {} }
        runCurrent()
        page.cancel()
        runCurrent()
        engine.gate = CompletableDeferred(Unit)

        assertTrue(aligner.await(song, entries) { 0L } != null)
        assertEquals(1, engine.songs.size)
    }

    @Test
    fun `a busy decoder is tried again later`() = alignerTest { aligner ->
        engine.busy = 1
        val updates = collect(aligner)
        runCurrent()
        assertEquals(LyricAlignUpdate.Listening(0f), updates.last())

        advanceTimeBy(LyricAligner.DECODER_RETRY_MS + 1)

        assertTrue(updates.last() is LyricAlignUpdate.Aligned)
    }

    @Test
    fun `audio that cannot be read is not tried again with the same model`() = alignerTest { aligner ->
        engine.error = IOException("broken")
        assertEquals(LyricAlignUpdate.Failed, aligner.align(song, entries) { 0L }.toListUntilDone().last())
        engine.error = null

        assertNull(aligner.await(song, entries) { 0L })
        assertEquals(1, engine.listened)

        port.assets.value = assets("m2")
        assertTrue(aligner.await(song, entries) { 0L } != null)
    }

    @Test
    fun `errors from the native side are reported instead of crashing the player`() = alignerTest { aligner ->
        listOf(IllegalStateException("state"), UnsatisfiedLinkError("link")).forEachIndexed { index, error ->
            engine.error = error
            port.playing = cached("broken$index")
            assertNull(aligner.await(song, entries) { 0L })
        }
    }

    @Test
    fun `lyrics the model cannot read are told apart from lyrics that do not match`() = alignerTest { aligner ->
        val unreadable = entries.map { it.copy(text = "♪") }
        assertEquals(LyricAlignUpdate.UnsupportedLyrics, aligner.align(song, unreadable) { 0L }.toListUntilDone().last())
        assertEquals(0, engine.listened)

        engine.trusted = false
        assertEquals(LyricAlignUpdate.NoMatch, aligner.align(song, entries) { 0L }.toListUntilDone().last())
        // 结果已经存下，同一份歌词不会每次打开都重算
        assertEquals(LyricAlignUpdate.NoMatch, aligner.align(song, entries) { 0L }.toListUntilDone().single())
    }

    @Test
    fun `a song that cannot be aligned at all has no match`() = alignerTest { aligner ->
        engine.alignable = false

        assertEquals(LyricAlignUpdate.NoMatch, aligner.align(song, entries) { 0L }.toListUntilDone().last())
    }

    @Test
    fun `the lyric offset is read when the result is ready and kept with it`() = alignerTest { aligner ->
        var offset = 0L
        engine.gate = CompletableDeferred()
        val first = async { aligner.await(song, entries) { offset } }
        runCurrent()
        offset = 400L
        engine.gate.complete(Unit)

        val aligned = checkNotNull(first.await())
        assertEquals(1_400L, aligned.lyrics.first().words?.first()?.startTimeMs)

        // 之后再调的偏移由界面整体移动，不能重复算进歌词
        offset = 900L
        assertEquals(aligned, aligner.await(song, entries) { offset })
    }

    private fun alignerTest(body: suspend TestScope.(LyricAligner) -> Unit) = runTest {
        val store = LyricAlignmentStore(File(folder.root, "alignments"))
        body(LyricAligner(port, engine, store, backgroundScope, StandardTestDispatcher(testScheduler)))
    }

    private fun TestScope.collect(aligner: LyricAligner): List<LyricAlignUpdate> {
        val updates = ArrayList<LyricAlignUpdate>()
        backgroundScope.launch { aligner.align(song, entries) { 0L }.toList(updates) }
        return updates
    }

    /** 音频地址的流不会结束，收到最终结果就停下 */
    private suspend fun Flow<LyricAlignUpdate>.toListUntilDone(): List<LyricAlignUpdate> {
        val updates = ArrayList<LyricAlignUpdate>()
        first {
            updates += it
            it != LyricAlignUpdate.WaitingForAudio && it !is LyricAlignUpdate.Listening
        }
        return updates
    }

    private fun cached(identity: String) = PlayingAudio(identity, TrackAudio.Local("file:///$identity"))

    private fun assets(model: String) = assetsOf(model)

    private inner class FakePort : LyricAlignPort {
        override val assets = MutableStateFlow<LyricAlignAssets?>(assetsOf("m1"))
        override val media = MutableSharedFlow<Any?>(replay = 1).apply { tryEmit("a") }
        var playing: PlayingAudio? = PlayingAudio("a", TrackAudio.Local("file:///a"))

        val copy by lazy { File(folder.root, "copy") }
        var fetchable = true
        var fetches = 0

        override suspend fun playingAudio(song: SongItem): PlayingAudio? = playing

        override suspend fun fetchAudio(song: SongItem, playing: PlayingAudio): FetchedAudio? {
            fetches++
            if (!fetchable) return null
            copy.writeText("audio")
            return FetchedAudio(TrackAudio.Local("/fetched"), copy)
        }
    }

    private class FakeEngine : LyricAlignEngine {
        val songs = ArrayList<FakeSong>()
        val heardAudio = ArrayList<TrackAudio>()
        var listened = 0
        var busy = 0
        var gate = CompletableDeferred(Unit)
        var error: Throwable? = null
        var trusted = true
        var alignable = true

        override fun plan(entries: List<LyricEntry>, assets: LyricAlignAssets): LyricAlignPlan? =
            planLyricAlignment(entries) { _, ends, _ -> List(ends.size) { intArrayOf(1) } }
                .takeUnless { entries.all { entry -> entry.text == "♪" } }

        override suspend fun hear(
            audio: TrackAudio,
            assets: LyricAlignAssets,
            onProgress: suspend (Float) -> Unit
        ): AlignableSong? {
            if (busy > 0) return null.also { busy-- }
            listened++
            heardAudio += audio
            error?.let { throw it }
            onProgress(0.5f)
            gate.await()
            onProgress(1f)
            return FakeSong(this).also(songs::add)
        }
    }

    private class FakeSong(private val engine: FakeEngine) : AlignableSong {
        var closed = false

        override fun align(plan: LyricAlignPlan): LyricAlignment? {
            check(!closed)
            if (!engine.alignable) return null
            val units = plan.unitEnds.size
            val times = IntArray(units * 2) { if (it < units) 1_000 + it * 500 else 1_400 + (it - units) * 500 }
            return plan.toAlignment(times, BooleanArray(plan.lineEnds.size) { engine.trusted }, 0)
        }

        override fun close() {
            closed = true
        }
    }

    private companion object {
        fun assetsOf(model: String) = LyricAlignAssets(File("/$model.pte"), File("/pron.bin"), 127, File("/rt"), "arm64-v8a")
    }
}
