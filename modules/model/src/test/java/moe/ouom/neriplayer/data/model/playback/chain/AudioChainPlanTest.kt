package moe.ouom.neriplayer.data.model.playback.chain

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioChainPlanTest {
    @Test
    fun `numbers are pulled back into range and missing ones use the defaults`() {
        val node = AudioNode.of(
            AudioNodeKind.DELAY, "echo",
            mapOf("time" to 5_000f, "feedback" to -1f, "tone" to Float.NaN, "mix" to 7f, "unknown" to 3f)
        )

        assertEquals(listOf(1_000f, 0f, 8_000f, 0f), node.values)
        assertEquals(1f, node.mix)
        assertTrue(node.enabled)
    }

    @Test
    fun `changing one number keeps the others`() {
        val node = AudioNode.of(AudioNodeKind.PEAK, "voice", mapOf("frequency" to 2_500f, "gain" to 4f, "mix" to 0.5f))

        val changed = node.with(mapOf("gain" to -3f, "enabled" to 0f))

        assertEquals(listOf(2_500f, 1f, -3f), changed.values)
        assertEquals(0.5f, changed.mix)
        assertFalse(changed.enabled)
        assertEquals("voice", changed.id)
    }

    @Test
    fun `the layout puts kind, switch and mix before the numbers`() {
        val plan = AudioChainPlan(
            listOf(
                AudioNode.of(AudioNodeKind.GAIN, "a", mapOf("gain" to -6f)),
                AudioNode.of(AudioNodeKind.PAN, "b", mapOf("position" to 0.5f, "enabled" to 0f))
            )
        )

        assertArrayEquals(
            floatArrayOf(
                0f, 1f, 1f, -6f, 0f, 0f, 0f, 0f, 0f,
                AudioNodeKind.PAN.ordinal.toFloat(), 0f, 1f, 0.5f, 0f, 0f, 0f, 0f, 0f
            ),
            plan.layout, 0f
        )
    }

    @Test
    fun `only the kinds and their order decide the shape`() {
        fun plan(vararg kinds: AudioNodeKind, gain: Float = 0f) =
            AudioChainPlan(kinds.map { AudioNode.of(it, it.id, mapOf("gain" to gain)) })

        val plan = plan(AudioNodeKind.GAIN, AudioNodeKind.PEAK)
        assertTrue(plan.sameShape(plan(AudioNodeKind.GAIN, AudioNodeKind.PEAK, gain = 3f)))
        assertFalse(plan.sameShape(plan(AudioNodeKind.PEAK, AudioNodeKind.GAIN)))
        assertFalse(plan.sameShape(plan(AudioNodeKind.GAIN)))
    }

    @Test
    fun `every node remembers the mod it belongs to`() {
        fun node(kind: AudioNodeKind, owner: String, on: Float = 1f) = AudioNode.of(kind, kind.id, mapOf("enabled" to on), owner)
        val plan = AudioChainPlan(listOf(node(AudioNodeKind.GAIN, "b"), node(AudioNodeKind.PEAK, "a"), node(AudioNodeKind.PAN, "b", on = 0f)))

        assertEquals(listOf("b", "a"), plan.owners.toList())
        assertEquals("changing a number keeps the owner", "b", plan.nodes[0].with(mapOf("gain" to 1f)).owner)
        assertFalse(plan.sameShape(AudioChainPlan(plan.nodes.map { AudioNode.of(it.kind, it.id, owner = "a") })))
        assertSame(plan, plan.only(setOf("a", "b", "c")))
        assertEquals(listOf("peak"), plan.only(setOf("a")).nodes.map { it.id })

        val silenced = checkNotNull(plan.silencedExcept(setOf("a")))
        assertTrue(silenced.sameShape(plan))
        assertEquals(listOf(false, true, false), silenced.nodes.map { it.enabled })
        assertNull("nothing left to switch off", silenced.silencedExcept(setOf("a")))
        assertNull(plan.silencedExcept(setOf("a", "b")))
    }

    @Test
    fun `a plan holds between one and thirty two nodes`() {
        val gain = AudioNode.of(AudioNodeKind.GAIN, "gain")
        assertThrows(IllegalArgumentException::class.java) { AudioChainPlan(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { AudioChainPlan(List(33) { gain }) }
        assertEquals(32, AudioChainPlan(List(32) { gain }).nodes.size)
    }

    @Test
    fun `every kind has a sound table`() {
        for (kind in AudioNodeKind.entries) {
            assertSame(kind, AudioNodeKind.of(kind.id))
            assertTrue(kind.id, kind.params.size in 1..AudioChainPlan.PARAMS)
            assertTrue(kind.id, kind.params.all { it.min < it.max && it.default in it.min..it.max })
            assertEquals(kind.id, kind.params.size, kind.params.distinctBy { it.name }.size)
        }
        assertNull(AudioNodeKind.of("convolver"))
        assertEquals(20, AudioNodeKind.entries.map { it.id }.distinct().size)
    }

    @Test
    fun `the response follows gains, filters and how much of them is mixed in`() {
        val nodes = listOf(
            AudioNode.of(AudioNodeKind.GAIN, "gain", mapOf("gain" to -6f)),
            AudioNode.of(AudioNodeKind.PEAK, "peak", mapOf("frequency" to 1_000f, "gain" to 6f)),
            AudioNode.of(AudioNodeKind.REVERB, "room"),
            AudioNode.of(AudioNodeKind.HIGH_SHELF, "off", mapOf("gain" to 12f, "enabled" to 0f))
        )

        assertEquals(0f, nodes.responseDb(1_000), 0.05f)
        assertEquals(-6f, nodes.responseDb(16_000), 0.3f)
        assertEquals(listOf(true, true, false, true), nodes.map { it.shapesTone })

        val half = AudioNode.of(AudioNodeKind.PEAK, "half", mapOf("gain" to 6.0206f, "mix" to 0.5f))
        assertEquals(3.52f, listOf(half).responseDb(1_000), 0.02f)
        val muted = AudioNode.of(AudioNodeKind.GAIN, "mute", mapOf("gain" to -60f))
        assertEquals(-120f, listOf(muted).responseDb(1_000), 0f)
        assertEquals(-6.02f, listOf(muted.with(mapOf("mix" to 0.5f))).responseDb(1_000), 0.01f)
    }

    @Test
    fun `cut filters remove what they are meant to`() {
        fun response(kind: AudioNodeKind, frequency: Int) = listOf(AudioNode.of(kind, "f", mapOf("frequency" to 1_000f))).responseDb(frequency)

        assertTrue(response(AudioNodeKind.LOW_PASS, 8_000) < -30f)
        assertTrue(response(AudioNodeKind.HIGH_PASS, 125) < -30f)
        assertEquals(0f, response(AudioNodeKind.BAND_PASS, 1_000), 0.01f)
        assertTrue(response(AudioNodeKind.NOTCH, 1_000) < -80f)
        assertEquals(0f, response(AudioNodeKind.LOW_SHELF, 8_000), 0.01f)
    }
}
