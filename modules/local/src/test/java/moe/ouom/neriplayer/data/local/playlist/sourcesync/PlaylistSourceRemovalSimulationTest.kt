package moe.ouom.neriplayer.data.local.playlist.sourcesync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 两张本地歌单共用几个网易云歌单和 B 站收藏夹，平台的回答随便坏，内容和本地歌单也一直在变
 *
 * 判断“给全了没有”的条件再改，都要在这里站得住：
 * 1. 一首歌要被删，得有两遍说得通的原始回答都没有它，而且哪个来源、哪一遍都没提到过它
 * 2. 用户自己加的歌从不被删
 * 3. 平台给出来的歌都加得进来，不管同一遍里别的回答坏成什么样
 * 4. 平台明确拒绝以后，这一轮不再问它
 * 5. 平台恢复正常后，真正移出的歌会被删，来源里的歌也都在
 */
class PlaylistSourceRemovalSimulationTest {
    @Test
    fun `only songs that really left every source are removed, however the platforms answer`() {
        val runs = (1..SEEDS).map { seed -> SourceSyncSimulation(seed).apply { run(ROUNDS) } }
        println(runs.joinToString("\n") { it.summary() })
        assertEquals("", runs.broken(SyncRule.REMOVALS_ARE_PROVEN))
        assertEquals("", runs.broken(SyncRule.USER_SONGS_STAY))
        assertEquals("", runs.broken(SyncRule.NAMED_SONGS_ARE_ADDED))
        assertEquals("", runs.broken(SyncRule.REFUSALS_END_THE_ROUND))
        assertEquals("", runs.broken(SyncRule.CATCHES_UP))
        assertTrue("too few songs were ever removed, which proves little", runs.all { it.removed > ROUNDS / 2 })
    }

    @Test
    fun `a platform that keeps failing in one place does not keep new songs out`() {
        val runs = (1..FIXED_FAULTS).map { seed -> SourceSyncSimulation(seed).apply { runWithFixedFault() } }
        println("fixed faults: ${runs.size}, damages=${runs.sumOf { it.damages }}, refusals=${runs.sumOf { it.refusals }}")
        assertEquals("", runs.broken(SyncRule.NAMED_SONGS_ARE_ADDED))
        assertEquals("", runs.broken(SyncRule.REMOVALS_ARE_PROVEN))
        assertEquals("", runs.broken(SyncRule.REFUSALS_END_THE_ROUND))
    }

    @Test
    fun `taking every answer at its word would remove songs that are still there`() {
        val runs = (1..SEEDS).map { seed -> SourceSyncSimulation(seed, trusting = true).apply { run(TRUSTING_ROUNDS) } }
        println(runs.joinToString("\n") { "trusting ${it.summary()}" })
        assertTrue("the damaged answers are too tame to test anything", runs.all { it.lost > TRUSTING_ROUNDS })
    }

    private fun List<SourceSyncSimulation>.broken(rule: SyncRule): String =
        flatMap { it.violations }.filter { it.rule == rule }.take(SHOWN_VIOLATIONS).joinToString("\n") { it.details }

    companion object {
        const val SEEDS = 4
        const val ROUNDS = 700
        const val TRUSTING_ROUNDS = 100
        const val FIXED_FAULTS = 200
        const val SHOWN_VIOLATIONS = 40
    }
}
