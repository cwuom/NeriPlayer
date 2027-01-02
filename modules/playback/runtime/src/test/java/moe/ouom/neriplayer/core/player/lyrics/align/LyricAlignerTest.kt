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
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.lyrics.align.lyricFingerprint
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
    fun `what both models heard serves every version of the lyrics`() = alignerTest { aligner ->
        port.assets.value = assetsOf("m1", second = "m2")
        // 间隔完全均匀的会被当成没有时间戳
        val timed = listOf(LyricEntry("晴天", 1_000L, 2_300L), LyricEntry("花海", 2_300L, 3_000L))
        val untimed = timed.map { it.copy(startTimeMs = 0L, endTimeMs = 0L) }

        assertTrue(aligner.align(song, timed) { 0L }.toListUntilDone().last() is LyricAlignUpdate.Aligned)
        assertTrue(aligner.align(song, untimed) { 0L }.toListUntilDone().last() is LyricAlignUpdate.Aligned)
        assertEquals(1, engine.listened)

        // 少了一个模型，两个一起听出来的就不能再用
        port.assets.value = assetsOf("m1")
        aligner.await(song, timed) { 0L }
        assertEquals(listOf("m2.pte", null), engine.seconds)
        assertTrue(engine.songs.first().closed)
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
    fun `a song prepared ahead shows its words without being listened to`() = alignerTest { aligner ->
        val prepared = recordingIdentity("netease|1")
        assertEquals(LyricPreparation.READY, preparer(aligner).prepare(prepared, entries) { TrackAudio.Local("/lowest") })
        port.recording = prepared

        val updates = aligner.align(song, entries) { 0L }.toListUntilDone()

        assertTrue(updates.single() is LyricAlignUpdate.Aligned)
        assertEquals(listOf("/lowest"), engine.heardAudio.map { it.identity })
    }

    @Test
    fun `lyrics that do not match are done but a calculation that failed is tried again later`() = alignerTest { aligner ->
        engine.trusted = false
        assertEquals(LyricPreparation.NOT_NEEDED, preparer(aligner).prepare("other song", entries) { TrackAudio.Local("/other") })
        assertEquals("known after a restart", LyricPreparation.NOT_NEEDED, preparer(aligner).prepare("other song", entries) { null })

        engine.trusted = true
        engine.alignable = false
        val busy = preparer(aligner)
        assertEquals(LyricPreparation.UNAVAILABLE, busy.prepare("a", entries) { TrackAudio.Local("/a") })
        assertEquals("not listened to again right away", LyricPreparation.UNAVAILABLE, busy.prepare("a", entries) { TrackAudio.Local("/a") })
        assertEquals(listOf("/other", "/a"), engine.heardAudio.map { it.identity })

        engine.alignable = true
        assertEquals(LyricPreparation.READY, preparer(aligner).prepare("a", entries) { TrackAudio.Local("/a") })
    }

    @Test
    fun `a result prepared for another recording is not used`() = alignerTest { aligner ->
        preparer(aligner).prepare(recordingIdentity("netease|2"), entries) { TrackAudio.Local("/lowest") }
        port.recording = recordingIdentity("netease|1")

        aligner.align(song, entries) { 0L }.toListUntilDone()

        assertEquals(listOf("/lowest", "file:///a"), engine.heardAudio.map { it.identity })
    }

    @Test
    fun `preparing keeps the offset that playback stored in the meantime`() = alignerTest { aligner ->
        val prepared = preparer(aligner).prepare("a", entries) {
            aligner.align(song, entries) { 250L }.toListUntilDone()
            TrackAudio.Local("/lowest")
        }

        assertEquals(LyricPreparation.READY, prepared)
        val stored = LyricAlignmentStore(File(folder.root, "alignments")).read(alignmentKey("a", lyricFingerprint(entries), assets("m1").version))
        assertEquals(250L, stored?.lyricOffsetMs)
    }

    @Test
    fun `lyrics have to be looked at again after results are cleared or calibration changes`() = alignerTest { aligner ->
        val before = preparer(aligner).revision()
        assertEquals(before, preparer(aligner).revision())

        port.alwaysCalibrate.value = true
        val calibrated = preparer(aligner).revision()
        LyricAlignmentStore(File(folder.root, "alignments")).clear()

        assertEquals(3, setOf(before, calibrated, preparer(aligner).revision()).size)
    }

    @Test
    fun `preparing gives way to the song that is playing and then starts over`() = alignerTest { aligner ->
        engine.gate = CompletableDeferred()
        val preparing = backgroundScope.async { preparer(aligner).prepare("later", entries) { TrackAudio.Local("/later") } }
        runCurrent()
        val updates = collect(aligner)
        runCurrent()
        engine.gate.complete(Unit)
        advanceTimeBy(LyricPreparer.RETRY_MS + 1)
        runCurrent()

        assertTrue(updates.last() is LyricAlignUpdate.Aligned)
        assertEquals(LyricPreparation.READY, preparing.await())
        assertEquals(listOf("/later", "file:///a", "/later"), engine.heardAudio.map { it.identity })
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
        // 等解码器的时候留着下载好的那份
        assertEquals(1, port.fetches)
        assertFalse(port.copy.exists())
    }

    @Test
    fun `a copy waiting for the decoder is deleted when nobody needs it any more`() = alignerTest { aligner ->
        port.playing = PlayingAudio("a", ready = null)
        engine.busy = 1
        val page = launch { aligner.align(song, entries) { 0L }.collect {} }
        advanceTimeBy(LyricAligner.AUDIO_POLL_MS + 1)
        page.cancel()
        assertTrue(port.copy.exists())

        advanceTimeBy(LyricAligner.KEEP_HEARD_MS + 1)
        assertFalse(port.copy.exists())
        assertEquals(1, engine.rests)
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
    fun `audio that could not be read is given another chance later`() = alignerTest { aligner ->
        engine.error = IOException("evicted")
        assertNull(aligner.await(song, entries) { 0L })
        engine.error = null

        advanceTimeBy(LyricAligner.KEEP_HEARD_MS + 1)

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
    fun `a song that cannot be aligned is listened to again only when something changed`() = alignerTest { aligner ->
        engine.alignable = false
        assertNull(aligner.await(song, entries) { 0L })
        assertEquals(1, engine.listened)

        // 听过的内容早就放掉了，再放一次也不重新听；没有缓存时也不下载
        advanceTimeBy(LyricAligner.KEEP_HEARD_MS + 1)
        engine.alignable = true
        port.playing = PlayingAudio("a", ready = null)
        assertEquals(LyricAlignUpdate.NoMatch, aligner.align(song, entries) { 0L }.toListUntilDone().single())
        assertEquals(LyricAlignUpdate.NoMatch, aligner.measureOffset(song, entries) { 0L }.first())
        assertEquals(1, engine.listened)
        assertEquals(0, port.fetches)

        port.playing = cached("another recording")
        assertTrue(aligner.await(song, entries) { 0L } != null)
        port.playing = cached("a")
        assertTrue(aligner.await(song, entries.map { it.copy(startTimeMs = it.startTimeMs + 500L) }) { 0L } != null)
        port.assets.value = assets("m2")
        assertTrue(aligner.await(song, entries) { 0L } != null)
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

    @Test
    fun `lyrics with their own words change only after the user asks and can go back`() = alignerTest { aligner ->
        val updates = collect(aligner, worded)
        runCurrent()
        assertEquals(listOf(LyricAlignUpdate.Idle), updates)

        aligner.recalibrate(song, worded)
        runCurrent()

        val aligned = updates.last() as LyricAlignUpdate.Aligned
        assertEquals(listOf(1_000L, 1_500L), aligned.lyrics.lyrics.first().words?.map { it.startTimeMs })
        assertEquals(1, refreshes)

        aligner.restore(worded)
        runCurrent()

        assertEquals(LyricAlignUpdate.Idle, updates.last())
        assertEquals(2, refreshes)
        assertNull(aligner.await(song, worded) { 0L })
    }

    @Test
    fun `a recalibrated song counts from the offset at the moment it was replaced`() = alignerTest { aligner ->
        suspend fun firstWordAt(lyricOffsetMs: Long): Long? =
            checkNotNull(aligner.await(song, worded) { lyricOffsetMs }).lyrics.first().words?.first()?.startTimeMs

        aligner.recalibrate(song, worded)
        runCurrent()
        assertEquals(1_200L, firstWordAt(200L))
        // 之后再调的由界面整体移动
        assertEquals(1_200L, firstWordAt(900L))

        // 换回去调好了原来的歌词，再换上时从新的偏移算起
        aligner.restore(worded)
        aligner.recalibrate(song, worded)
        runCurrent()
        assertEquals(1_500L, firstWordAt(500L))

        // 功能关掉时显示的是原来的歌词，那时调的也一样
        aligner.forgetOffset(song, worded)
        runCurrent()
        assertEquals(800L, firstWordAt(-200L))

        // 另一份录音用的是同一份歌词，各算各的
        port.playing = cached("another recording")
        assertEquals(1_000L, firstWordAt(0L))
        port.playing = cached("a")
        assertEquals(800L, firstWordAt(0L))
        assertEquals(2, engine.listened)
    }

    @Test
    fun `always calibrating only moves lyrics that are evenly off`() = alignerTest { aligner ->
        val late = worded(shiftMs = 700L)
        val updates = collect(aligner, late)
        aligner.followAvailability()
        runCurrent()
        assertEquals(listOf(LyricAlignUpdate.Idle), updates)

        port.alwaysCalibrate.value = true
        runCurrent()

        val aligned = updates.last() as LyricAlignUpdate.Aligned
        assertTrue(aligned.shiftOnly)
        // 第四行写的时候就晚了 120，只挪偏移时照旧
        assertEquals(listOf(1_000L, 2_000L, 3_000L, 4_120L, 5_000L), aligned.lyrics.lyrics.map { it.words?.first()?.startTimeMs })
        assertEquals(listOf(400L, 400L), aligned.lyrics.lyrics.first().words?.map { it.endTimeMs - it.startTimeMs })
        assertEquals(1, refreshes)
        assertEquals(LyricOffsetUpdate.Measured(0L), measure(aligner, late).also { runCurrent() }.last())
    }

    @Test
    fun `always calibrating replaces every word when one offset is not enough`() = alignerTest { aligner ->
        port.alwaysCalibrate.value = true
        val broken = worded.mapIndexed { index, entry -> if (index < 3) entry else entry.moved(4_000L) }

        val aligned = aligner.align(song, broken) { 0L }.toListUntilDone().last() as LyricAlignUpdate.Aligned

        assertFalse(aligned.shiftOnly)
        assertEquals(List(5) { 1_000L + it * 1_000L }, aligned.lyrics.lyrics.map { it.words?.first()?.startTimeMs })
    }

    @Test
    fun `always calibrating leaves words alone when most lines were not heard clearly`() = alignerTest { aligner ->
        port.alwaysCalibrate.value = true
        engine.trustedLines = 2

        assertEquals(LyricAlignUpdate.NoMatch, aligner.align(song, worded) { 0L }.toListUntilDone().last())
        assertEquals(LyricOffsetUpdate.Uneven, measure(aligner, worded).also { runCurrent() }.last())

        // 自己点了重新校准，就按听出来的换
        aligner.recalibrate(song, worded)
        runCurrent()
        assertEquals(2, (aligner.align(song, worded) { 0L }.toListUntilDone().last() as LyricAlignUpdate.Aligned).alignedLines)
    }

    @Test
    fun `lyrics put back by the user are not calibrated again`() = alignerTest { aligner ->
        port.alwaysCalibrate.value = true
        val late = worded(shiftMs = 700L)
        val updates = collect(aligner, late)
        runCurrent()

        aligner.restore(late)
        runCurrent()
        assertEquals(LyricAlignUpdate.Idle, updates.last())

        aligner.recalibrate(song, late)
        runCurrent()
        assertFalse((updates.last() as LyricAlignUpdate.Aligned).shiftOnly)
    }

    @Test
    fun `the offset of the original lyrics is measured even while the feature is off`() = alignerTest { aligner ->
        port.assets.value = null
        val late = worded(shiftMs = 700L)

        val updates = measure(aligner, late)
        runCurrent()

        assertEquals(LyricAlignUpdate.Listening(0f), updates.first())
        assertEquals(LyricOffsetUpdate.Measured(700L), updates.last())
        assertEquals(1, engine.listened)
    }

    @Test
    fun `lyrics shown with the heard times are in sync at the offset they started from`() = alignerTest { aligner ->
        aligner.await(song, entries) { 300L }
        val measured = measure(aligner, entries)
        aligner.recalibrate(song, worded)
        runCurrent()
        aligner.await(song, worded) { -400L }
        val recalibrated = measure(aligner, worded)
        runCurrent()

        assertEquals(listOf<LyricOffsetUpdate>(LyricOffsetUpdate.Measured(300L)), measured)
        assertEquals(LyricOffsetUpdate.Measured(-400L), recalibrated.last())
    }

    @Test
    fun `measuring waits for the model and then continues by itself`() = alignerTest { aligner ->
        port.assets.value = null
        port.installedAssets.value = null
        val updates = measure(aligner, worded)
        runCurrent()
        assertEquals(listOf<LyricOffsetUpdate>(LyricAlignUpdate.Idle), updates)
        assertEquals(LyricAlignUpdate.Idle, aligner.measureOffset(song, emptyList()) { 0L }.first())

        port.installedAssets.value = assets("m1")
        runCurrent()

        assertEquals(LyricOffsetUpdate.Measured(0L), updates.last())
    }

    @Test
    fun `lyrics shown outside the player follow the switch and the model`() = alignerTest { aligner ->
        port.assets.value = null
        aligner.followAvailability()
        runCurrent()
        assertNull(aligner.await(song, entries) { 0L })
        assertEquals(0, refreshes)

        // 播放途中打开，或者第一次装好
        port.assets.value = assets("m1")
        runCurrent()
        assertEquals(1, refreshes)
        assertEquals(2, aligner.await(song, entries) { 0L }?.lyrics?.size)

        // 重新查了一遍，还是同一份模型
        port.assets.value = assets("m1")
        runCurrent()
        assertEquals(1, refreshes)

        port.assets.value = assets("m2")
        runCurrent()
        assertEquals(2, refreshes)

        port.assets.value = null
        runCurrent()
        assertEquals(3, refreshes)
        assertNull(aligner.await(song, entries) { 0L })
    }

    @Test
    fun `tuning the original lyrics while the model is gone is not counted again either`() = alignerTest { aligner ->
        aligner.followAvailability()
        runCurrent()
        aligner.await(song, entries) { 0L }

        port.assets.value = null
        port.installedAssets.value = null
        runCurrent()
        aligner.forgetOffset(song, entries)
        port.installedAssets.value = assets("m1")
        port.assets.value = assets("m1")
        runCurrent()
        val again = checkNotNull(aligner.await(song, entries) { 500L })

        assertEquals(1_500L, again.lyrics.first().words?.first()?.startTimeMs)
    }

    @Test
    fun `an offset is not made up when the lyrics do not fit`() = alignerTest { aligner ->
        port.assets.value = null
        // 后一半多错开四秒
        val broken = worded.mapIndexed { index, entry -> if (index < 3) entry else entry.moved(4_000L) }
        assertEquals(LyricOffsetUpdate.Uneven, measure(aligner, broken).also { runCurrent() }.last())

        engine.trusted = false
        port.playing = cached("b")
        assertEquals(LyricAlignUpdate.NoMatch, measure(aligner, worded).also { runCurrent() }.last())
    }

    @Test
    fun `tuning the original lyrics is not counted again when the words come back`() = alignerTest { aligner ->
        aligner.await(song, entries) { 0L }

        // 关掉以后给原来的歌词调了 500，再打开
        aligner.forgetOffset(song, entries)
        runCurrent()
        val again = checkNotNull(aligner.await(song, entries) { 500L })

        assertEquals(1_500L, again.lyrics.first().words?.first()?.startTimeMs)
        assertEquals(1, engine.listened)

        // 没装模型、没在放这首歌时没有东西可改
        port.playing = null
        aligner.forgetOffset(song, entries)
        port.installedAssets.value = null
        aligner.forgetOffset(song, entries)
        runCurrent()
    }

    /** 五行，每行两个字，歌词写的时间比假的对齐结果晚 [shiftMs]；第四行另外晚一点，间隔完全均匀的会被当成编的 */
    private fun worded(shiftMs: Long = 0L): List<LyricEntry> = List(5) { line ->
        val start = 1_000L + line * 1_000L + shiftMs + if (line == 3) 120L else 0L
        LyricEntry("晴天", start, start + 900L, listOf(WordTiming(start, start + 400L, 1), WordTiming(start + 500L, start + 900L, 1)))
    }

    private val worded = worded()

    private fun LyricEntry.moved(byMs: Long) = copy(
        startTimeMs = startTimeMs + byMs,
        endTimeMs = endTimeMs + byMs,
        words = words?.map { it.copy(startTimeMs = it.startTimeMs + byMs, endTimeMs = it.endTimeMs + byMs) }
    )

    private fun alignerTest(body: suspend TestScope.(LyricAligner) -> Unit) = runTest {
        val store = LyricAlignmentStore(File(folder.root, "alignments"))
        val choices = LyricChoices(MarkedLyrics(File(folder.root, "recalibrated")), MarkedLyrics(File(folder.root, "kept")))
        body(LyricAligner(port, engine, store, choices, backgroundScope, StandardTestDispatcher(testScheduler)) { refreshes++ })
    }

    private fun preparer(aligner: LyricAligner) =
        LyricPreparer(aligner, LyricAlignmentStore(File(folder.root, "alignments")), port.installedAssets, port.alwaysCalibrate)

    private var refreshes = 0

    private fun TestScope.collect(aligner: LyricAligner, lyrics: List<LyricEntry> = entries): List<LyricAlignUpdate> {
        val updates = ArrayList<LyricAlignUpdate>()
        backgroundScope.launch { aligner.align(song, lyrics) { 0L }.toList(updates) }
        return updates
    }

    private fun TestScope.measure(aligner: LyricAligner, lyrics: List<LyricEntry>): List<LyricOffsetUpdate> {
        val updates = ArrayList<LyricOffsetUpdate>()
        backgroundScope.launch { aligner.measureOffset(song, lyrics) { 0L }.toList(updates) }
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
        override val installedAssets = MutableStateFlow<LyricAlignAssets?>(assetsOf("m1"))
        override val alwaysCalibrate = MutableStateFlow(false)
        override val media = MutableSharedFlow<Any?>(replay = 1).apply { tryEmit("a") }
        var playing: PlayingAudio? = PlayingAudio("a", TrackAudio.Local("file:///a"))

        val copy by lazy { File(folder.root, "copy") }
        var fetchable = true
        var fetches = 0
        var recording: String? = null

        override fun recordingOf(song: SongItem, playing: PlayingAudio): String? = recording

        override suspend fun playingAudio(song: SongItem): PlayingAudio? = playing

        override suspend fun fetchAudio(song: SongItem, playing: PlayingAudio): FetchedAudio? {
            fetches++
            if (!fetchable) return null
            copy.writeText("audio")
            return FetchedAudio(TrackAudio.Local("/fetched"), copy)
        }
    }
}
