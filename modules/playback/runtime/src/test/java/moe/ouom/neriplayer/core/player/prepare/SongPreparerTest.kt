package moe.ouom.neriplayer.core.player.prepare

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.audio.analysis.TimedLyric
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures
import moe.ouom.neriplayer.core.player.insight.FeatureConsumer
import moe.ouom.neriplayer.core.player.insight.LocalInsightPort
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.PlayingAudio
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.lyrics.align.FakeEngine
import moe.ouom.neriplayer.core.player.lyrics.align.FetchedAudio
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignPort
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAligner
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignmentStore
import moe.ouom.neriplayer.core.player.lyrics.align.LyricChoices
import moe.ouom.neriplayer.core.player.lyrics.align.LyricPreparer
import moe.ouom.neriplayer.core.player.lyrics.align.MarkedLyrics
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.core.player.lyrics.align.assetsOf
import moe.ouom.neriplayer.core.player.spatial.SongListener
import moe.ouom.neriplayer.core.player.spatial.SpatialMapStore
import moe.ouom.neriplayer.core.player.spatial.SpatialPreparer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SongPreparerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val engine = FakeEngine()
    private val port = FakePort()
    private val insight = FakeInsight()
    private val song = SongItem(1L, "song", "artist", "album", 1L, 1_000L, null)
    private val both = setOf(PrepareItem.LYRICS, PrepareItem.MOOD)
    private val placements by lazy { SpatialMapStore(File(folder.root, "maps")) }
    private val placed = mutableListOf<TrackAudio>()
    private var audible = true
    private var model: ByteArray? = byteArrayOf(1)

    @Test
    fun `both items share one download and one listen`() = preparerTest { preparer ->
        assertEquals(PrepareOutcome.READY, preparer.prepare(PrepareTask(song, both)))

        assertEquals(listOf(1, 1, 1), listOf(port.fetches, engine.listened, engine.shared))
        assertEquals(0, insight.decoded)
        assertNotNull(insight.records[song.stableKey()]?.mood)
        assertFalse(port.copy.exists())
    }

    @Test
    fun `the placement uses the same download and the same name as playback`() = preparerTest { preparer ->
        assertEquals(PrepareOutcome.READY, preparer.prepare(PrepareTask(song, PrepareItem.entries.toSet())))
        assertEquals(1, port.fetches)
        assertEquals(1, placed.size)
        assertTrue(placements.contains("recording|1"))
        assertFalse(port.copy.exists())

        audible = false
        placements.forget("recording|1")
        assertEquals(PrepareOutcome.FAILED, preparer.prepare(PrepareTask(song, setOf(PrepareItem.SPATIAL))))
        assertFalse("nothing to place without sound", placements.contains("recording|1"))
    }

    @Test
    fun `without the model the placement waits, and nothing is downloaded in vain`() = preparerTest { preparer ->
        val task = PrepareTask(song, setOf(PrepareItem.SPATIAL))
        port.online = false
        assertEquals(PrepareOutcome.NEEDS_NETWORK, preparer.prepare(task))
        port.online = true
        model = null
        assertEquals("the song is not to blame, and the network is fine", PrepareOutcome.NEEDS_MODEL, preparer.prepare(task))
        port.answers += listOf(true, false)
        assertEquals("wifi was gone for a moment", PrepareOutcome.NEEDS_NETWORK, preparer.prepare(task))
        assertEquals(0, port.fetches)
        placements.write("recording|1", byteArrayOf(1))
        assertEquals("a finished song needs no model", PrepareOutcome.READY, preparer.prepare(task))
    }

    @Test
    fun `a song that has its results is not listened to again`() = preparerTest { preparer ->
        preparer.prepare(PrepareTask(song, both))

        assertEquals(PrepareOutcome.READY, preparer.prepare(PrepareTask(song, both)))

        assertEquals(listOf(1, 1), listOf(port.fetches, engine.listened))
    }

    @Test
    fun `a song on the phone is read without a download`() = preparerTest { preparer ->
        port.source = PrepareSource("local", TrackAudio.Local("/music"))
        port.online = false

        assertEquals(PrepareOutcome.READY, preparer.prepare(PrepareTask(song, setOf(PrepareItem.MOOD))))

        assertEquals(0, port.fetches)
        assertEquals(1, insight.decoded)
    }

    @Test
    fun `a metered network is not used for a download`() = preparerTest { preparer ->
        port.online = false

        assertEquals(PrepareOutcome.NEEDS_NETWORK, preparer.prepare(PrepareTask(song, both)))

        assertEquals(0, port.fetches)
    }

    @Test
    fun `losing wifi during the download is not the song's fault`() = preparerTest { preparer ->
        port.whileFetching = { port.online = false; null }
        assertEquals(PrepareOutcome.NEEDS_NETWORK, preparer.prepare(PrepareTask(song, both)))

        port.online = true
        port.whileFetching = { null }
        assertEquals("the server has no such song", PrepareOutcome.FAILED, preparer.prepare(PrepareTask(song, both)))

        port.whileFetching = { it }
        assertEquals(PrepareOutcome.READY, preparer.prepare(PrepareTask(song, both)))
    }

    @Test
    fun `wifi that was gone only for a moment is not the song's fault either`() = preparerTest { preparer ->
        val blink = { port.online = false; assertFalse(port.permitted()); port.online = true }
        port.whileFetching = { blink(); null }
        assertEquals(PrepareOutcome.NEEDS_NETWORK, preparer.prepare(PrepareTask(song, both)))

        port.whileFetching = { blink(); it }
        engine.error = IOException("model")
        assertEquals("the download got through, so this is something else", PrepareOutcome.FAILED, preparer.prepare(PrepareTask(song, both)))
    }

    @Test
    fun `wifi that comes back while something is read has been away`() = preparerTest { preparer ->
        port.answers += listOf(false)
        port.lyrics = null
        assertEquals(PrepareOutcome.NEEDS_NETWORK, preparer.prepare(PrepareTask(song, setOf(PrepareItem.LYRICS))))
    }

    @Test
    fun `a server that cannot be reached for lyrics is not the song's fault without wifi`() = preparerTest { preparer ->
        port.lyricError = IOException("server")
        assertEquals(PrepareOutcome.FAILED, preparer.prepare(PrepareTask(song, setOf(PrepareItem.LYRICS))))

        port.online = false
        assertEquals(PrepareOutcome.NEEDS_NETWORK, preparer.prepare(PrepareTask(song, setOf(PrepareItem.LYRICS))))
    }

    @Test
    fun `lyrics that could not be loaded are not taken for a song without lyrics`() = preparerTest { preparer ->
        port.lyrics = null
        assertEquals(PrepareOutcome.FAILED, preparer.prepare(PrepareTask(song, both)))
        assertNotNull("the mood does not need them", insight.records[song.stableKey()]?.mood)

        port.online = false
        assertEquals(PrepareOutcome.NEEDS_NETWORK, preparer.prepare(PrepareTask(song, setOf(PrepareItem.LYRICS))))
    }

    @Test
    fun `lyrics that cannot be timed do not stop the mood`() = preparerTest { preparer ->
        engine.error = IOException("model")

        assertEquals(PrepareOutcome.FAILED, preparer.prepare(PrepareTask(song, both)))

        assertNotNull(insight.records[song.stableKey()]?.mood)
        assertFalse(port.copy.exists())
    }

    @Test
    fun `a song without lyrics needs no download for them`() = preparerTest { preparer ->
        port.lyrics = emptyList()

        assertEquals(PrepareOutcome.READY, preparer.prepare(PrepareTask(song, setOf(PrepareItem.LYRICS))))

        assertEquals(0, port.fetches)
    }

    @Test
    fun `a recording that cannot be told is skipped`() = preparerTest { preparer ->
        port.source = null

        assertEquals(PrepareOutcome.FAILED, preparer.prepare(PrepareTask(song, both)))
    }

    @Test
    fun `something far longer than a song is left alone`() = preparerTest { preparer ->
        val mix = song.copy(durationMs = 3 * 3_600_000L)

        assertEquals(PrepareOutcome.READY, preparer.prepare(PrepareTask(mix, setOf(PrepareItem.MOOD))))

        assertEquals(0, port.fetches)
        assertNull(insight.records[mix.stableKey()])
    }

    private fun preparerTest(body: suspend TestScope.(SongPreparer) -> Unit) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = LyricAlignmentStore(File(folder.root, "alignments"))
        val choices = LyricChoices(MarkedLyrics(File(folder.root, "recalibrated")), MarkedLyrics(File(folder.root, "kept")))
        val installed = MutableStateFlow<LyricAlignAssets?>(assetsOf("m1"))
        val aligner = LyricAligner(NothingPlaying(installed), engine, store, choices, backgroundScope, dispatcher) {}
        body(SongPreparer(port, LyricPreparer(aligner, store, installed, MutableStateFlow(false)), insight, dispatcher, spatial(dispatcher)))
    }

    /** 假的分析：只看有没有听、听的是哪一份 */
    private fun spatial(dispatcher: CoroutineDispatcher) = SpatialPreparer(
        store = placements,
        listener = object : SongListener {
            @Suppress("UNCHECKED_CAST")
            override fun <R : Any> listen(audio: TrackAudio, consumer: (Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R? {
                placed += audio
                return if (audible) byteArrayOf(1) as R else null
            }
        },
        dispatcher = dispatcher,
        model = { permitted -> if (permitted()) model else null },
        builder = { _, _ -> error("the fake listener opens nothing") }
    )

    private inner class FakePort : SongPreparePort {
        val copy by lazy { File(folder.root, "copy") }
        var source: PrepareSource? = PrepareSource("recording|1", audio = null)
        var online = true
        var lyrics: List<LyricEntry>? = listOf(LyricEntry("晴天", 100L, 400L), LyricEntry("花海", 500L, 900L))
        var fetches = 0
        var whileFetching: (FetchedAudio) -> FetchedAudio? = { it }
        var permitted: () -> Boolean = { true }
        var lyricError: IOException? = null

        /** 接下来几次先这样回答，说完再看 [online] */
        val answers = ArrayDeque<Boolean>()

        override suspend fun source(song: SongItem): PrepareSource? = source

        override suspend fun fetch(song: SongItem, permitted: () -> Boolean): FetchedAudio? {
            this.permitted = permitted
            fetches++
            copy.writeText("audio")
            return whileFetching(FetchedAudio(TrackAudio.Local("/fetched"), copy))
        }

        override fun canDownload(): Boolean = answers.removeFirstOrNull() ?: online

        override suspend fun lyrics(song: SongItem): List<LyricEntry>? = lyricError?.let { throw it } ?: lyrics
    }

    private class FakeInsight : LocalInsightPort {
        val records = HashMap<String, TrackInsightRecord>()
        var decoded = 0

        override suspend fun find(identityKey: String, source: InsightSource): TrackInsightRecord? = records[identityKey]

        override suspend fun save(identityKey: String, record: TrackInsightRecord, overwrite: Boolean) {
            records[identityKey] = record
        }

        override suspend fun rematch(identityKey: String, subject: String?) = Unit

        override fun nowMs(): Long = 0L

        override fun playingDurationMs(): Long? = null

        override suspend fun decode(audio: TrackAudio): TrackFeatures {
            decoded++
            return FeatureConsumer(SAMPLE_RATE).run {
                push(FloatArray(SAMPLE_RATE), FloatArray(SAMPLE_RATE), SAMPLE_RATE)
                finish()
            }
        }

        override suspend fun lyrics(song: SongItem, allowNetwork: Boolean): List<TimedLyric> = emptyList()

        override fun shouldDeferAnalysis(): Boolean = false
    }

    private class NothingPlaying(override val installedAssets: Flow<LyricAlignAssets?>) : LyricAlignPort {
        override val assets: Flow<LyricAlignAssets?> = installedAssets
        override val alwaysCalibrate = MutableStateFlow(false)
        override val media = MutableSharedFlow<Any?>()

        override fun recordingOf(song: SongItem, playing: PlayingAudio): String? = null

        override suspend fun playingAudio(song: SongItem): PlayingAudio? = null

        override suspend fun fetchAudio(song: SongItem, playing: PlayingAudio): FetchedAudio? = null
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
    }
}
