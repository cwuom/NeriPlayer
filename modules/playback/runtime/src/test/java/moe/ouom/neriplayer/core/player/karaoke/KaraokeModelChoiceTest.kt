package moe.ouom.neriplayer.core.player.karaoke

import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeManifestModel
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRemoteFile
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeFallback
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KaraokeModelChoiceTest {
    private val light = model("m", KaraokeModelTier.STANDARD, 4.6f)
    private val middle = model("l", KaraokeModelTier.ULTRA, 14.3f)
    private val heavy = model("p", KaraokeModelTier.ULTRA, 50.7f)
    private val all = listOf(light, middle, heavy)

    @Test
    fun `the selected model is used while nothing limits it`() {
        assertEquals(KaraokeModelChoice(heavy), choose())
        assertNull(chooseKaraokeModel(heavy, emptyList(), KaraokeModelConditions()).model)
    }

    @Test
    fun `another installed model stands in until the selected one is ready`() {
        val previous = heavy.copy(id = "p-old")

        assertEquals(previous, chooseKaraokeModel(heavy, listOf(light, previous), KaraokeModelConditions()).model)
        assertEquals(light, chooseKaraokeModel(heavy, listOf(light), KaraokeModelConditions()).model)
    }

    @Test
    fun `heat and battery saver switch to the lightest model`() {
        assertEquals(KaraokeModelChoice(light, KaraokeFallback.WARM), choose(coolingDown = true, powerSave = true))
        assertEquals(KaraokeModelChoice(light, KaraokeFallback.BATTERY_SAVER), choose(powerSave = true))
        assertEquals(KaraokeModelChoice(light), chooseKaraokeModel(light, all, KaraokeModelConditions(coolingDown = true)))
    }

    @Test
    fun `a previous slowdown cannot promote a heavier fallback while saving power`() {
        val slow = setOf("p")
        assertEquals(KaraokeModelChoice(light, KaraokeFallback.BATTERY_SAVER), choose(powerSave = true, tooSlow = slow))
        assertEquals(KaraokeModelChoice(light, KaraokeFallback.WARM), choose(coolingDown = true, tooSlow = slow))
        assertEquals(KaraokeModelChoice(light, KaraokeFallback.LOW_MEMORY), choose(coolingDown = true, shortOfMemory = slow))
    }

    @Test
    fun `a model that cannot keep up is replaced by the best one that can`() {
        assertEquals(KaraokeModelChoice(middle, KaraokeFallback.TOO_SLOW), choose(tooSlow = setOf("p")))
        assertEquals(KaraokeModelChoice(light, KaraokeFallback.TOO_SLOW), choose(tooSlow = setOf("p", "l")))
    }

    @Test
    fun `the lightest model stays when every model is too slow`() {
        val everything = setOf("p", "l", "m")

        assertEquals(KaraokeModelChoice(light, KaraokeFallback.TOO_SLOW), choose(tooSlow = everything))
        assertEquals(KaraokeModelChoice(light, KaraokeFallback.WARM), choose(coolingDown = true, tooSlow = setOf("l", "m")))
        assertEquals(
            KaraokeModelChoice(middle, KaraokeFallback.TOO_SLOW),
            choose(tooSlow = everything, shortOfMemory = setOf("m"))
        )
    }

    @Test
    fun `manual modes only give way when memory is short`() {
        assertEquals(
            KaraokeModelChoice(heavy),
            choose(adaptive = false, powerSave = true, coolingDown = true, tooSlow = setOf("p"))
        )
        assertEquals(
            KaraokeModelChoice(middle, KaraokeFallback.LOW_MEMORY),
            choose(adaptive = false, tooSlow = setOf("l"), shortOfMemory = setOf("p"))
        )
    }

    @Test
    fun `without a lighter model the selected one stays`() {
        val short = KaraokeModelConditions(shortOfMemoryIds = setOf("m"))

        assertEquals(KaraokeModelChoice(light), chooseKaraokeModel(light, listOf(light, heavy), short))
        // 清单没有写计算量的模型无从比较，不拿来替换
        val unknown = light.copy(gigaMacsPerSecond = 0f)
        assertEquals(
            KaraokeModelChoice(heavy),
            chooseKaraokeModel(heavy, listOf(unknown, heavy), KaraokeModelConditions(coolingDown = true))
        )
    }

    private fun choose(
        adaptive: Boolean = true,
        powerSave: Boolean = false,
        coolingDown: Boolean = false,
        tooSlow: Set<String> = emptySet(),
        shortOfMemory: Set<String> = emptySet()
    ) = chooseKaraokeModel(
        heavy, all, KaraokeModelConditions(adaptive, powerSave, coolingDown, tooSlow, shortOfMemory)
    )

    private fun model(id: String, tier: KaraokeModelTier, cost: Float) = KaraokeManifestModel(
        id, tier, KaraokeRemoteFile("$id.pte", 5L, "ab".repeat(32)), KaraokeStftLayout(), cost
    )
}
