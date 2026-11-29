package moe.ouom.neriplayer.core.player.audio.processing

import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackLoudnessSourceOffsets
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackVolumeNormalizationStateTest {
    private val original = PlaybackVolumeNormalizationState.current()
    private val cached = LoudnessMeasurement(rms = 0.05f, peak = 0.6f, durationSeconds = 180f)
    private val tagged = LoudnessMeasurement(rms = 0.08f, peak = 0f, durationSeconds = 60f)

    @After
    fun restore() {
        PlaybackVolumeNormalizationState.updateTuning(
            DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB,
            PlaybackLoudnessSourceOffsets()
        )
        PlaybackVolumeNormalizationState.startTrack(null, null, null)
        PlaybackVolumeNormalizationState.updateEnabled(original.enabled)
        PlaybackVolumeNormalizationState.measurementSink = null
    }

    @Test
    fun `generation changes only when enabling changes or a new track starts`() {
        val before = PlaybackVolumeNormalizationState.current()
        PlaybackVolumeNormalizationState.updateEnabled(before.enabled)
        assertEquals(before, PlaybackVolumeNormalizationState.current())

        PlaybackVolumeNormalizationState.updateEnabled(!before.enabled)
        val toggled = PlaybackVolumeNormalizationState.current()
        assertEquals(before.generation + 1L, toggled.generation)

        PlaybackVolumeNormalizationState.startTrack("song|NETEASE", PlaybackAudioSource.NETEASE, cached)
        val started = PlaybackVolumeNormalizationState.current()
        assertEquals(toggled.generation + 1L, started.generation)
        assertEquals("song|NETEASE", started.trackKey)
        assertEquals(cached, started.seed)
    }

    @Test
    fun `replay gain tag seeds only tracks without a cached measurement`() {
        PlaybackVolumeNormalizationState.startTrack("cached", PlaybackAudioSource.LOCAL, cached)
        val withCache = PlaybackVolumeNormalizationState.current()
        PlaybackVolumeNormalizationState.offerReplayGain(tagged)
        assertEquals(withCache, PlaybackVolumeNormalizationState.current())

        PlaybackVolumeNormalizationState.startTrack("fresh", PlaybackAudioSource.LOCAL, null)
        val withoutCache = PlaybackVolumeNormalizationState.current()
        assertNull(withoutCache.seed)
        PlaybackVolumeNormalizationState.offerReplayGain(tagged)
        val seeded = PlaybackVolumeNormalizationState.current()
        assertEquals(withoutCache.generation, seeded.generation)
        assertEquals(withoutCache.seedRevision + 1L, seeded.seedRevision)
        assertEquals(tagged, seeded.seed)

        PlaybackVolumeNormalizationState.offerReplayGain(tagged)
        assertEquals(seeded, PlaybackVolumeNormalizationState.current())
    }

    @Test
    fun `tuning follows the actual source without restarting the track`() {
        PlaybackVolumeNormalizationState.startTrack("song|BILIBILI", PlaybackAudioSource.BILIBILI, null)
        val started = PlaybackVolumeNormalizationState.current()

        PlaybackVolumeNormalizationState.updateTuning(
            maxBoostDb = 15,
            sourceOffsets = PlaybackLoudnessSourceOffsets(neteaseDb = -2, bilibiliDb = 4)
        )
        val tuned = PlaybackVolumeNormalizationState.current()

        assertEquals(started.generation, tuned.generation)
        assertEquals(decibelsToGain(15), tuned.maxGain, 0.0001f)
        assertEquals(decibelsToGain(4), tuned.sourceGain, 0.0001f)

        PlaybackVolumeNormalizationState.startTrack("song|NETEASE", PlaybackAudioSource.NETEASE, null)
        assertEquals(decibelsToGain(-2), PlaybackVolumeNormalizationState.current().sourceGain, 0.0001f)
    }

    @Test
    fun `only keyed measurements of at least twenty seconds reach the cache`() {
        val received = mutableListOf<Pair<String, LoudnessMeasurement>>()
        PlaybackVolumeNormalizationState.measurementSink = LoudnessMeasurementSink { key, measurement ->
            received += key to measurement
        }
        val short = LoudnessMeasurement(rms = 0.1f, peak = 0.5f, durationSeconds = 10f)
        val long = short.copy(durationSeconds = 25f)
        PlaybackVolumeNormalizationState.measurementSink = null
        PlaybackVolumeNormalizationState.reportMeasurement("a", long)
        PlaybackVolumeNormalizationState.measurementSink = LoudnessMeasurementSink { key, measurement ->
            received += key to measurement
        }

        PlaybackVolumeNormalizationState.reportMeasurement(" ", long)
        PlaybackVolumeNormalizationState.reportMeasurement("a", short)
        PlaybackVolumeNormalizationState.reportMeasurement(null, long)
        PlaybackVolumeNormalizationState.reportMeasurement("a", null)
        PlaybackVolumeNormalizationState.reportMeasurement("a", long)

        assertEquals(listOf("a" to long), received)
    }
}
