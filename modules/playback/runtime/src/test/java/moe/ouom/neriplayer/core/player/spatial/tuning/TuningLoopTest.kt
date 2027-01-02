package moe.ouom.neriplayer.core.player.spatial.tuning

import kotlin.math.abs
import kotlin.math.sqrt
import moe.ouom.neriplayer.data.model.playback.spatial.EarTuning
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_BANDS
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_PARTS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TuningLoopTest {
    private val pair = TuningPair(EarTuning(presence = -2f), EarTuning(presence = 2f), number = 1, all = 17, focus = TuningFocus.HARSH)
    private val ears = List(HEADPHONE_BANDS * HEADPHONE_PARTS) { if (it % HEADPHONE_PARTS == 1) 2f else 0f }

    /** 左右各去前面和侧面，[loud] 倍响 */
    private fun placed(stereo: FloatArray, loud: Float) = FloatArray(stereo.size / 2 * 6) { index ->
        val frame = index / 6
        when (index % 6) {
            0, 4 -> stereo[frame * 2] * loud
            1, 5 -> stereo[frame * 2 + 1] * loud
            else -> 0f
        }
    }

    private fun heard(block: TuningBlock): Double = sqrt(block.samples.sumOf { (it.toDouble() / Short.MAX_VALUE).let { value -> value * value } } / TuningMixer.BLOCK)

    private fun mixer() = TuningMixer(checkNotNull(TuningTone.loops(ears, pair) { stereo, tuned -> placed(stereo, if (tuned[ears.size] < 0f) 0.5f else 2f) })::getValue)

    /** 更响的总会被当成更好听，所以先调得一样响 */
    @Test
    fun `what is compared is equally loud`() {
        fun loudness(sound: TuningSound): Double {
            val mixer = mixer()
            return List(TuningTone.PERIOD / TuningMixer.BLOCK) { heard(mixer.next(sound)) }.drop(1).average()
        }
        val first = loudness(TuningSound.FIRST)
        assertEquals(first, loudness(TuningSound.SECOND), first * 0.01)
        assertTrue("$first", first in 0.03..0.08)
    }

    @Test
    fun `switching has no click`() {
        val mixer = mixer()
        val blocks = listOf(TuningSound.FIRST, TuningSound.FIRST, TuningSound.SECOND, TuningSound.SECOND, TuningSound.FIRST).map(mixer::next)
        assertTrue(blocks.all { it.spatial && it.samples.size == TuningMixer.BLOCK * TuningLoop.SURROUND })
        assertEquals("the first block fades in", 0, blocks.first().samples.first().toInt())
        // 前一块的结尾接得上后一块的开头
        for (index in 1 until blocks.size) {
            val (before, after) = blocks[index - 1].samples.takeLast(TuningLoop.SURROUND).first() to blocks[index].samples.first()
            assertTrue("$index: $before $after", abs(before - after) < 1_500)
        }
    }

    /** 放到头又从头接着放，听不出接缝 */
    @Test
    fun `the sound goes round without a seam`() {
        val mixer = mixer()
        val left = List(TuningTone.PERIOD / TuningMixer.BLOCK + 2) { mixer.next(TuningSound.FIRST).samples }.flatMap { block -> block.filterIndexed { index, _ -> index % TuningLoop.SURROUND == 0 } }
        val steps = left.zipWithNext { one, other -> abs(one - other) }
        val seam = steps.subList(TuningTone.PERIOD - 3, TuningTone.PERIOD + 3).max()
        assertTrue("$seam ${steps.max()}", seam <= steps.max() / 2)
    }

    @Test
    fun `nothing can be compared when the renderer does not work`() = assertNull(TuningTone.loops(ears, pair) { _, _ -> null })
}
