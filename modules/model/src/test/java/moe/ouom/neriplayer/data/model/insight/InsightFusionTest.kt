package moe.ouom.neriplayer.data.model.insight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InsightFusionTest {
    private fun span(start: Long, end: Long, peak: Long? = null) = ChorusSpan(start, end, peak)
    private fun platform(main: ChorusSpan, vararg others: ChorusSpan) = TrackChorus(main, others.toList(), InsightSource.Netease)
    private fun local(main: ChorusSpan, vararg others: ChorusSpan) = TrackChorus(main, others.toList(), InsightSource.Local)
    private fun fuse(vararg candidates: TrackChorus) = InsightFusion.chorus(candidates.toList(), InsightSource.Netease)

    @Test
    fun aSingleSourceIsUsedAsItIs() {
        val only = platform(span(60_055, 89_025))
        assertEquals(only, fuse(only))
        assertEquals(local(span(1, 2)), fuse(local(span(1, 2))))
        assertNull(fuse())
    }

    @Test
    fun preciseLabelStaysTheMainClimaxAndGainsTheOtherPasses() {
        val fused = fuse(
            platform(span(60_055, 89_025)),
            local(span(150_000, 180_000), span(59_000, 88_000, peak = 70_000), span(20_000, 40_000))
        )
        assertEquals(span(60_055, 89_025, 70_000), fused?.main)
        assertEquals(listOf(20_000L, 150_000L), fused?.others?.map { it.startMs })
        assertEquals(InsightSource.Local, fused?.supplement)
    }

    /** 落在整半秒上的标注是粗估，常标在前奏；没有本地印证时只保留为次要标记。 */
    @Test
    fun coarseLabelWithoutLocalSupportIsDemoted() {
        val fused = fuse(platform(span(6_000, 29_500)), local(span(75_300, 120_400), span(195_000, 212_000)))
        assertEquals(span(75_300, 120_400), fused?.main)
        assertEquals(listOf(6_000L, 195_000L), fused?.others?.map { it.startMs })
    }

    @Test
    fun coarseLabelThatMatchesALocalPassPicksThatPassWithItsExactEdges() {
        val fused = fuse(platform(span(60_500, 90_000)), local(span(150_000, 180_000), span(61_234, 88_700)))
        assertEquals(span(61_234, 88_700), fused?.main)
        assertEquals(listOf(150_000L), fused?.others?.map { it.startMs })
    }

    /** 副歌在开头先唱了一遍，粗略标注就落在那里；那只是预告，不是主高潮。 */
    @Test
    fun coarseLabelAtTheVeryBeginningIsNotTheMainClimax() {
        val candidates = listOf(platform(span(13_000, 38_000)), local(span(71_700, 95_900), span(11_900, 35_700)))
        val fused = InsightFusion.chorus(candidates, InsightSource.Netease, trackMs = 170_000)
        assertEquals(71_700L, fused?.main?.startMs)
        assertEquals(listOf(11_900L), fused?.others?.map { it.startMs })
    }

    @Test
    fun weakLocalCandidateDoesNotConfirmACoarseLabel() {
        val weak = span(60_700, 88_000).copy(confidence = 0.1f)
        val fused = fuse(platform(span(60_500, 90_000)), local(span(150_000, 180_000).copy(confidence = 0.6f), weak))
        assertEquals(150_000L, fused?.main?.startMs)
        assertEquals(listOf(weak), fused?.others)
    }

    /** 本地还没算完或算不出来时，粗略标注无从印证，不能当作主高潮亮出来。 */
    @Test
    fun coarseLabelOnItsOwnIsTentative() {
        assertEquals(true, fuse(platform(span(6_000, 29_500)))?.tentative)
        assertEquals(false, fuse(platform(span(60_055, 89_025)))?.tentative)
        assertEquals(false, fuse(local(span(60_000, 89_000)))?.tentative)
        assertEquals(false, fuse(platform(span(6_000, 29_500)), local(span(75_300, 120_400)))?.tentative)
        val coarse = listOf(platform(span(6_000, 29_500)))
        assertEquals(true, InsightFusion.chorus(coarse, InsightSource.Local)?.tentative)
    }

    @Test
    fun marksNeverPileUp() {
        val others = (0 until 8).map { span(100_000L + it * 12_000, 110_000L + it * 12_000) }
        val fused = requireNotNull(fuse(platform(span(60_055, 89_025)), local(span(62_000, 120_000), *others.toTypedArray())))
        val marks = (fused.others + fused.main).sortedBy { it.startMs }
        assertEquals(5, marks.size)
        assertTrue(marks.zipWithNext().all { (a, b) -> a.endMs <= b.startMs })
    }

    @Test
    fun choosingLocalKeepsThePlatformOut() {
        val mine = local(span(1_000, 2_000))
        assertEquals(mine, InsightFusion.chorus(listOf(platform(span(9_001, 9_900)), mine), InsightSource.Local))
    }

    private fun moods(source: InsightSource, vararg shares: Pair<MusicMood, Float>, tags: List<String> = emptyList()) =
        TrackMood(shares.map { MoodShare(it.first, it.second) }, tags, source = source)

    @Test
    fun localMoodsAddNuanceWithoutTakingOver() {
        val fused = requireNotNull(InsightFusion.mood(listOf(
            moods(InsightSource.Local, MusicMood.Lonely to 0.5f, MusicMood.Sad to 0.3f, MusicMood.Euphoric to 0.2f),
            moods(InsightSource.Netease, MusicMood.Sad to 1f, tags = listOf("民谣"))
        ), InsightSource.Netease))
        assertEquals(listOf(MusicMood.Sad, MusicMood.Lonely), fused.moods.map { it.mood })
        assertEquals(1f, fused.moods.sumOf { it.weight.toDouble() }.toFloat(), 1e-4f)
        assertTrue(fused.moods.first().weight > 0.65f)
        assertEquals(listOf("民谣"), fused.tags)
        assertEquals(InsightSource.Local, fused.supplement)
    }

    @Test
    fun filteringLocalConflictsDoesNotPromoteTheWeakestMatchToFirstPlace() {
        val platform = moods(
            InsightSource.Netease,
            MusicMood.Lonely to 0.43f, MusicMood.Calm to 0.32f, MusicMood.Melancholy to 0.25f
        )
        val local = moods(
            InsightSource.Local,
            MusicMood.Tense to 0.30f, MusicMood.Passionate to 0.27f, MusicMood.Confident to 0.25f, MusicMood.Heartbroken to 0.18f
        )
        val fused = requireNotNull(InsightFusion.mood(listOf(platform, local), InsightSource.Netease))
        assertEquals(platform.moods.map { it.mood } + MusicMood.Heartbroken, fused.moods.map { it.mood })
        assertEquals(0.18f * 0.35f, fused.moods.last().weight, 1e-5f)
        assertEquals(1f, fused.moods.sumOf { it.weight.toDouble() }.toFloat(), 1e-5f)
        assertEquals(local, InsightFusion.mood(listOf(platform, local), InsightSource.Local))
    }

    @Test
    fun onlyLocalVotesKeptInTheFinalMixCountAsASupplement() {
        val platform = moods(
            InsightSource.Netease,
            MusicMood.Lonely to 0.25f, MusicMood.Calm to 0.25f, MusicMood.Melancholy to 0.25f, MusicMood.Dreamy to 0.25f
        )
        fun mix(last: MusicMood): TrackMood {
            val local = moods(
                InsightSource.Local,
                MusicMood.Tense to 0.30f, MusicMood.Passionate to 0.27f, MusicMood.Confident to 0.25f, last to 0.18f
            )
            return requireNotNull(InsightFusion.mood(listOf(platform, local), InsightSource.Netease))
        }
        assertEquals(platform, mix(MusicMood.Heartbroken))
        val merged = mix(MusicMood.Calm)
        assertEquals(InsightSource.Local, merged.supplement)
        assertEquals(MusicMood.Calm, merged.moods.first().mood)
    }

    @Test
    fun contradictingLocalMoodsAreIgnored() {
        val label = moods(InsightSource.Netease, MusicMood.Sad to 1f)
        val fused = InsightFusion.mood(listOf(label, moods(InsightSource.Local, MusicMood.Energetic to 1f)), InsightSource.Netease)
        assertEquals(label, fused)
    }

    @Test
    fun tagsWithoutMoodsBorrowTheLocalMoods() {
        val fused = InsightFusion.mood(listOf(
            moods(InsightSource.Netease, tags = listOf("流行")), moods(InsightSource.Local, MusicMood.Happy to 1f)
        ), InsightSource.Netease)
        assertEquals(listOf(MusicMood.Happy), fused?.moods?.map { it.mood })
        assertEquals(listOf("流行"), fused?.tags)
        assertEquals(InsightSource.Local, fused?.source)
        assertNull(InsightFusion.mood(listOf(moods(InsightSource.Netease)), InsightSource.Netease))
    }

    @Test
    fun tempoAloneIsStillAnAnswer() {
        val tempo = moods(InsightSource.Local).copy(bpm = 96)
        val fused = InsightFusion.mood(listOf(moods(InsightSource.Netease), tempo), InsightSource.Netease)
        assertEquals(96, fused?.bpm)
        assertEquals("来源写给出速度的那一个", InsightSource.Local, fused?.source)
    }
}
