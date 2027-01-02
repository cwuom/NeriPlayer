package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import kotlin.math.cos
import kotlin.math.sin
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTaste
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialStageSpotsTest {
    /** 手指按在 [part] 现在画着的地方 */
    private fun fingerOn(part: StagePart, taste: SpatialTaste): StageSpot {
        val spot = taste.spotOf(part)
        val turned = Math.toRadians(spot.angle.toDouble())
        val far = part.distanceAt(spot.level)
        return part.spotAt((sin(turned) * far).toFloat(), (-cos(turned) * far).toFloat())
    }

    @Test
    fun `picking a sound up without moving it changes nothing`() {
        for (taste in listOf(SpatialTaste(), SpatialTaste(voice = 2f, bass = -3f, drums = 4f, others = -6f, drumsBehind = 0.5f, behind = 1.5f), SpatialTaste(drumsBehind = 1f, behind = 0f))) {
            for (part in StagePart.entries) assertEquals("$part of $taste", taste, taste.with(part, part.settled(fingerOn(part, taste))).rounded())
        }
    }

    /** 小数存不准，只比到百分位 */
    private fun SpatialTaste.rounded() = copy(
        drumsBehind = Math.round(drumsBehind * 100) / 100f, behind = Math.round(behind * 100) / 100f, voice = Math.round(voice * 100) / 100f
    )

    @Test
    fun `closer is louder and only as far as the sliders go`() {
        assertEquals(6f, StagePart.VOICE.spotAt(0f, 0f).level)
        assertEquals(-6f, StagePart.VOICE.spotAt(0f, -2f).level)
        assertEquals("the voice stays in the middle", 0f, StagePart.VOICE.spotAt(0.5f, -0.5f).angle)
        assertEquals("below the listener is as close as it gets", 6f, StagePart.BASS.spotAt(0f, 0.9f).level)
        assertTrue(StagePart.entries.all { it.distanceAt(6f) < it.distanceAt(0f) && it.distanceAt(-6f) <= 1f })
    }

    @Test
    fun `turning moves between the front and behind`() {
        assertEquals(SpatialTaste(drumsBehind = 1f), SpatialTaste().with(StagePart.DRUMS, StagePart.DRUMS.settled(StageSpot(110f, 0.3f))))
        assertEquals(SpatialTaste(), SpatialTaste().with(StagePart.DRUMS, StagePart.DRUMS.settled(StageSpot(33f, -0.4f))))
        assertEquals(SpatialTaste(), SpatialTaste().with(StagePart.OTHERS, StagePart.OTHERS.settled(StageSpot(78f, 0f))))
        assertEquals(SpatialTaste(behind = 0f, others = 1.5f), SpatialTaste().with(StagePart.OTHERS, StagePart.OTHERS.settled(StageSpot(30f, 1.4f))))
        assertEquals(SpatialTaste(behind = 2f), SpatialTaste().with(StagePart.OTHERS, StageSpot(110f, 0f)))
        assertEquals(30f, StagePart.DRUMS.spotAt(0f, -0.7f).angle)
        assertEquals(110f, StagePart.DRUMS.spotAt(0f, 0.7f).angle)
    }

    /** 存着的可以是滑块调出来的、图上停不住的位置，只碰一下不能把它吸走 */
    @Test
    fun `touching a sound without moving it stores nothing`() {
        val hand = StageHand()
        val odd = StageSpot(83f, 1.3f)
        assertNull(hand.settled())
        hand.hold(StagePart.OTHERS, odd)
        assertNull(hand.settled())
        assertEquals(StagePart.OTHERS, hand.last)
        hand.move(StageSpot(110f, 3f))
        assertEquals(StagePart.OTHERS to StagePart.OTHERS.settled(StageSpot(110f, 3f)), hand.settled())
        hand.release()
        assertNull("nothing is stored after letting go", hand.settled())
        assertEquals(StagePart.OTHERS, hand.last)
        hand.hold(StagePart.OTHERS, odd)
        assertNull("the next touch starts over", hand.settled())
    }

    @Test
    fun `where a sound is can be told`() {
        assertNull(StagePart.VOICE.sideOf(StageSpot(0f, 0f)))
        assertEquals(
            listOf(CoreCommonR.string.spatial_stage_front, CoreCommonR.string.spatial_stage_sides, CoreCommonR.string.spatial_stage_behind),
            listOf(30f, 75f, 110f).map { StagePart.OTHERS.sideOf(StageSpot(it, 0f)) }
        )
    }
}
