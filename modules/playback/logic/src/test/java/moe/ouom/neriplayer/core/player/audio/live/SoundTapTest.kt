package moe.ouom.neriplayer.core.player.audio.live

import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundTapTest {
    private var nanos = 1_000_000_000L
    private val tap = SoundTap { nanos }

    private fun shorts(vararg values: Int, order: ByteOrder = ByteOrder.LITTLE_ENDIAN): ByteBuffer =
        ByteBuffer.allocate(values.size * 2).order(order).apply { values.forEach { putShort(it.toShort()) }; flip() }

    private fun playing(encoding: Int = C.ENCODING_PCM_16BIT, channels: Int = 1, rate: Int = 1_000 * 48) = tap.apply {
        configure(rate, channels, encoding)
        setPlaying(true)
    }

    @Test
    fun nothingIsKeptWhenNobodyListens() {
        val demands = mutableListOf<Boolean>()
        tap.setDemandListener { demands += it }
        playing()
        tap.write(shorts(1, 2, 3), 0)
        assertFalse(tap.wanted)
        assertEquals(0L, tap.end)
        tap.open()
        tap.open()
        tap.write(shorts(1, 2, 3), 0)
        assertEquals(3L, tap.end)
        tap.close()
        assertTrue("somebody else still listens", tap.wanted)
        tap.close()
        assertFalse(tap.wanted)
        assertEquals(listOf(true, false), demands)
        assertFalse(tap.read(0, FloatArray(3), 3))
    }

    /** 播放线程还没来得及写之前，缓冲里全是零，那不是安静的歌 */
    @Test
    fun listeningAgainStartsWithoutTheOldSound() {
        tap.open()
        playing().write(shorts(*IntArray(48_000) { 9_000 }), 0)
        tap.onPosition(500_000, 1f)
        assertEquals(24_000L, tap.audible())
        tap.close()
        assertEquals("nothing is kept any more", -1L, tap.audible())
        tap.open()
        assertEquals(-1L, tap.audible())
        tap.onPosition(500_000, 1f)
        assertEquals(-1L, tap.audible())
        tap.write(shorts(*IntArray(48_000) { 9_000 }), 1_000_000)
        assertEquals("the position belongs to the old sound", -1L, tap.audible())
        tap.onPosition(1_500_000, 1f)
        assertEquals(tap.start + 24_000L, tap.audible())
    }

    /** 播放线程写到一半时换了一批人听，那一块写进的是旧的缓冲，新来的不能把自己空着的缓冲当成安静 */
    @Test
    fun aBlockWrittenWhileTheListenersChangeIsNotTakenForSilence() {
        tap.open()
        playing().write(shorts(*IntArray(4_800) { 9_000 }), 0)
        val block = shorts(*IntArray(4_800) { 9_000 })
        val changing = object : Thread() {
            override fun run() = repeat(2_000) {
                tap.close()
                tap.open()
            }
        }
        val heard = FloatArray(4_800)
        var silent = 0
        changing.start()
        while (changing.isAlive) {
            tap.write(block, 0)
            val end = tap.end
            if (tap.read(end - 4_800, heard, 4_800) && heard.all { it == 0f }) silent++
        }
        changing.join()
        assertEquals(0, silent)
    }

    @Test
    fun channelsAreMixedAndBothByteOrdersAreRead() {
        val out = FloatArray(2)
        tap.open()
        playing(channels = 2).write(shorts(16_384, 0, -16_384, -16_384), 0)
        assertTrue(tap.read(tap.end - 2, out, 2))
        assertArrayEquals(floatArrayOf(0.25f, -0.5f), out, 1e-6f)
        playing(C.ENCODING_PCM_16BIT_BIG_ENDIAN, channels = 2).write(shorts(16_384, 0, -16_384, -16_384, order = ByteOrder.BIG_ENDIAN), 0)
        assertTrue(tap.read(tap.end - 2, out, 2))
        assertArrayEquals(floatArrayOf(0.25f, -0.5f), out, 1e-6f)
        val bytes = byteArrayOf(0x40, 0, 0, 0xC0.toByte(), 0, 0)
        playing(C.ENCODING_PCM_24BIT_BIG_ENDIAN).write(ByteBuffer.wrap(bytes), 0)
        assertTrue(tap.read(tap.end - 2, out, 2))
        assertArrayEquals(floatArrayOf(0.5f, -0.5f), out, 1e-6f)
    }

    @Test
    fun aHighRateIsStoredAtALowerOne() {
        tap.open()
        playing(rate = 192_000).write(shorts(*IntArray(6) { 8_192 }), 0)
        tap.write(shorts(*IntArray(6) { 8_192 }), 31)
        assertEquals(48_000, tap.rate)
        assertEquals("the two frames left over are joined with the next block", 3L, tap.end)
    }

    @Test
    fun oldSoundIsGoneOnceItWasOverwritten() {
        tap.open()
        playing()
        val block = shorts(*IntArray(8_192) { it })
        repeat(20) { tap.write(block, it * 8_192_000_000L / 48_000) }
        val out = FloatArray(16)
        assertFalse(tap.read(0, out, 16))
        assertFalse(tap.read(tap.end - 8, out, 16))
        assertTrue(tap.read(tap.end - 16, out, 16))
        assertEquals(8_191 / 32_768f, out.last(), 1e-6f)
        assertTrue("wraps around the end of the ring", tap.read(SoundTap.CAPACITY - 8L, out, 16))
        assertEquals((SoundTap.CAPACITY % 8_192) / 32_768f, out[8], 1e-6f)
    }

    @Test
    fun thePlaceInTheSoundFollowsTheClock() {
        tap.open()
        assertEquals(-1L, tap.audible())
        playing().write(shorts(*IntArray(48_00)), 7_000_000)
        assertEquals("the position is not known yet", -1L, tap.audible())
        tap.onPosition(7_020_000, 1f)
        assertEquals(960L, tap.audible())
        nanos += 10_000_000
        assertEquals(1_440L, tap.audible())
        tap.onPosition(7_020_000, 2f)
        nanos += 10_000_000
        assertEquals(1_920L, tap.audible())
        tap.onPosition(9_000_000, 1f)
        assertEquals("never past what was written", 4_800L, tap.audible())
        tap.setPlaying(false)
        assertEquals(-1L, tap.audible())
    }

    @Test
    fun formatsThatMakeNoSenseAreNotRead() {
        tap.open()
        for ((rate, channels) in listOf(48_000 to 0, 48_000 to 17, 100 to 2, 1_000_000 to 2)) {
            playing(rate = rate, channels = channels).write(shorts(1, 2, 3, 4), 0)
            assertEquals(SoundState.Unsupported, tap.state.value)
            assertEquals(0L, tap.end)
        }
    }

    @Test
    fun theStateSaysWhyThereIsNoSound() {
        assertEquals(SoundState.Paused, tap.state.value)
        tap.setPlaying(true)
        assertEquals(SoundState.Unsupported, tap.state.value)
        tap.configure(48_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(SoundState.Ready, tap.state.value)
        tap.configure(48_000, 6, C.ENCODING_AC3)
        assertEquals(SoundState.Unsupported, tap.state.value)
        tap.configure(1_000, 2, C.ENCODING_PCM_16BIT)
        assertEquals(SoundState.Unsupported, tap.state.value)
        tap.setPlaying(false)
        assertEquals(SoundState.Paused, tap.state.value)
    }
}
