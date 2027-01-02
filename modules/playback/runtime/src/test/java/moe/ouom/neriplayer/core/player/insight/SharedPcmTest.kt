package moe.ouom.neriplayer.core.player.insight

import org.junit.Assert.assertEquals
import org.junit.Test

class SharedPcmTest {
    @Test
    fun `a listener that rewrites the samples cannot spoil what the other one hears`() {
        val heard = ArrayList<Float>()
        val first = object : PcmConsumer<List<Float>> {
            override fun push(mid: FloatArray, side: FloatArray, count: Int) {
                heard += mid.take(count)
            }

            override fun finish(): List<Float> = heard
        }
        var secondFinished = false
        val second = object : PcmConsumer<Unit> {
            override fun push(mid: FloatArray, side: FloatArray, count: Int) = mid.fill(0f)

            override fun finish() {
                secondFinished = true
            }
        }

        val shared = SharedPcm(first, second)
        shared.push(floatArrayOf(0.1f, 0.2f, 9f), FloatArray(3), 2)
        shared.push(floatArrayOf(0.3f), FloatArray(1), 1)

        assertEquals(listOf(0.1f, 0.2f, 0.3f), shared.finish())
        assertEquals(true, secondFinished)
    }
}
