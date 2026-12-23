package moe.ouom.neriplayer.core.player.audio.live

import androidx.media3.common.C
import java.util.Random
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundAnalyzerTest {
    private fun PlayedSound.frames(analyzer: SoundAnalyzer, count: Int, interval: Double = 0.05, see: (SoundFrame, Double) -> Unit) {
        var at = 0.0
        repeat(count) {
            advance(interval)
            at += interval
            analyzer.next()?.let { see(it, at) }
        }
    }

    private fun bandOf(hertz: Double, bands: Int) = (bands * log10(hertz / 40) / log10(16_000.0 / 40)).toInt()

    @Test
    fun aSineLandsInItsBand() {
        for (hertz in listOf(100.0, 440.0, 1_000.0, 5_000.0, 12_000.0)) {
            val sound = PlayedSound(signal = PlayedSound.sine(hertz)).start()
            val analyzer = SoundAnalyzer(sound.tap, SoundRequest(bands = 24))
            var loudest = -1
            var others = 1f
            sound.frames(analyzer, 10) { frame, _ ->
                loudest = frame.bands.indices.maxBy { frame.bands[it] }
                others = frame.bands.filterIndexed { band, _ -> abs(band - loudest) > 3 }.max()
            }
            assertEquals("$hertz Hz", bandOf(hertz, 24), loudest)
            assertTrue("$hertz Hz leaks $others", others < 0.35f)
        }
    }

    @Test
    fun everyFormatAndRateGivesTheSamePicture() {
        val formats = listOf(
            Triple(48_000, 2, C.ENCODING_PCM_16BIT), Triple(44_100, 1, C.ENCODING_PCM_FLOAT), Triple(192_000, 2, C.ENCODING_PCM_32BIT),
            Triple(96_000, 2, C.ENCODING_PCM_24BIT), Triple(22_050, 1, C.ENCODING_PCM_8BIT), Triple(384_000, 2, C.ENCODING_PCM_FLOAT)
        )
        for ((rate, channels, encoding) in formats) {
            val sound = PlayedSound(rate, channels, encoding, signal = PlayedSound.sine(1_000.0)).start()
            var seen: SoundFrame? = null
            sound.frames(SoundAnalyzer(sound.tap, SoundRequest(bands = 24)), 10) { frame, _ -> seen = frame }
            val frame = checkNotNull(seen) { "$rate/$encoding" }
            // 采样率不够高时最高的一段也低一些，所以按频率比
            val highest = SoundBands.highestFor(sound.tap.rate).toDouble()
            val expected = (24 * log10(1_000.0 / 40) / log10(highest / 40)).toInt()
            assertEquals("$rate/$encoding", expected, frame.bands.indices.maxBy { frame.bands[it] })
            assertEquals("$rate/$encoding", 0.5 / sqrt(2.0), frame.rms.toDouble(), 0.01)
            assertEquals("$rate/$encoding", 0.5, frame.peak.toDouble(), 0.01)
        }
    }

    @Test
    fun silenceIsZero() {
        val sound = PlayedSound { 0.0 }.start()
        var count = 0
        sound.frames(SoundAnalyzer(sound.tap, SoundRequest(waveform = 16)), 20) { frame, _ ->
            count++
            assertTrue(frame.bands.all { it == 0f } && frame.waveform.all { it == 0f })
            assertEquals(listOf(0f, 0f, 0f, 0f, 0f, 0f), listOf(frame.rms, frame.peak, frame.low, frame.mid, frame.high, frame.beat))
        }
        assertEquals(20, count)
    }

    /** 每秒一帧的人也不能漏掉中间响的那一下 */
    @Test
    fun loudnessCoversEverythingSinceTheLastFrame() {
        for (interval in listOf(1.0, 2.0)) {
            val burst = PlayedSound.sine(1_000.0)
            val sound = PlayedSound { time -> if (time in 1.2..1.25) burst(time) else 0.0 }.start()
            val analyzer = SoundAnalyzer(sound.tap, SoundRequest(framesPerSecond = 1))
            sound.advance(1.0)
            analyzer.next()
            sound.advance(interval)
            val frame = checkNotNull(analyzer.next())
            assertEquals("$interval s", 0.5, frame.peak.toDouble(), 0.01)
            assertEquals("$interval s", 0.5 / sqrt(2.0) * sqrt(0.05 / interval), frame.rms.toDouble(), 0.005)
            sound.advance(0.5)
            assertEquals("the burst belongs to one frame only", 0f, checkNotNull(analyzer.next()).peak)
        }
    }

    @Test
    fun aLowRateHasNoHighSounds() {
        val sound = PlayedSound(rate = 8_000, channels = 1, signal = PlayedSound.sine(3_000.0)).start()
        var seen: SoundFrame? = null
        sound.frames(SoundAnalyzer(sound.tap, SoundRequest()), 10) { frame, _ -> seen = frame }
        val frame = checkNotNull(seen)
        assertTrue("${frame.mid}", frame.mid > 0.5f)
        assertEquals("4 kHz and above cannot be stored at this rate", 0f, frame.high)
    }

    @Test
    fun beatsComeWhenTheyAreHeard() {
        for (interval in listOf(0.05, 1.0 / 30)) {
            val sound = PlayedSound(signal = PlayedSound.kicks(0.5, first = 1.0)).start()
            val beats = ArrayList<Double>()
            sound.frames(SoundAnalyzer(sound.tap, SoundRequest()), (8 / interval).toInt(), interval) { frame, at -> if (frame.beat > 0f) beats += at }
            assertEquals("$beats", 14.0, beats.size.toDouble(), 1.0)
            beats.forEach { at ->
                val offset = (at - 1.0 + 0.25).mod(0.5) - 0.25
                assertTrue("beat at $at is $offset off", abs(offset) <= interval / 2 + 0.03)
            }
        }
    }

    @Test
    fun steadySoundHasNoBeats() {
        val noise = Random(7)
        val sound = PlayedSound { noise.nextGaussian() * 0.1 }.start()
        var beats = 0
        sound.frames(SoundAnalyzer(sound.tap, SoundRequest()), 100) { frame, at -> if (at > 1 && frame.beat > 0.5f) beats++ }
        assertTrue("$beats", beats <= 2)
    }

    @Test
    fun theBeatIsNotLostWhenTheListenerIsSlow() {
        val sound = PlayedSound(signal = PlayedSound.kicks(1.0, first = 0.7)).start()
        val analyzer = SoundAnalyzer(sound.tap, SoundRequest())
        sound.advance(0.6)
        analyzer.next()
        sound.advance(0.4)
        assertTrue(checkNotNull(analyzer.next()).beat > 0f)
        sound.advance(0.05)
        assertEquals(0f, checkNotNull(analyzer.next()).beat)
    }

    @Test
    fun whatIsShownIsWhatIsHeardNow() {
        val sound = PlayedSound(aheadSeconds = 1.0) { time -> if (time < 1.0) 0.0 else PlayedSound.sine(1_000.0)(time) }.start()
        val analyzer = SoundAnalyzer(sound.tap, SoundRequest())
        sound.advance(0.9)
        assertEquals("one second is already written, but none of it is audible yet", 0f, checkNotNull(analyzer.next()).peak)
        sound.advance(0.2)
        assertTrue(checkNotNull(analyzer.next()).peak > 0.4f)
    }

    @Test
    fun aJumpStartsOver() {
        val sound = PlayedSound(signal = PlayedSound.sine(440.0)).start()
        val analyzer = SoundAnalyzer(sound.tap, SoundRequest())
        sound.advance(1.0)
        assertNotNull(analyzer.next())
        sound.tap.restart()
        assertNull("nothing of the new place is written yet", analyzer.next())
        sound.advance(0.6)
        assertNotNull(analyzer.next())
    }

    @Test
    fun theWaveformStartsWhereItCrossesZero() {
        val sound = PlayedSound(signal = PlayedSound.sine(200.0)).start()
        val analyzer = SoundAnalyzer(sound.tap, SoundRequest(waveform = 128))
        sound.advance(0.2)
        repeat(10) {
            sound.advance(0.031)
            val wave = checkNotNull(analyzer.next()).waveform
            assertTrue("${wave[0]} ${wave[3]}", abs(wave[0]) < 0.1f && wave[3] > wave[0])
            assertEquals(0.5f, wave.max(), 0.03f)
        }
    }

    @Test
    fun moreBandsAreNotMuchLowerThanFewer() {
        val noise = Random(3)
        val heights = listOf(8, 32, 128).map { bands ->
            val sound = PlayedSound { noise.nextGaussian() * 0.1 }.start()
            var average = 0.0
            sound.frames(SoundAnalyzer(sound.tap, SoundRequest(bands)), 20) { frame, _ -> average = frame.bands.average() }
            average
        }
        assertTrue("$heights", heights.max() - heights.min() < 0.12)
    }
}
