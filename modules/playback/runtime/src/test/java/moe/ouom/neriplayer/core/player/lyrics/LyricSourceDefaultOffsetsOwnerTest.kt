package moe.ouom.neriplayer.core.player.lyrics

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricSourceDefaultOffsetsOwnerTest {
    @Test
    fun `starts from the setting defaults`() {
        assertEquals(LyricSourceDefaultOffsets(), LyricSourceDefaultOffsetsOwner().current)
    }

    @Test
    fun `concurrent per-source updates never overwrite each other`() {
        val owner = LyricSourceDefaultOffsetsOwner()
        val updates: List<(LyricSourceDefaultOffsets, Long) -> LyricSourceDefaultOffsets> = listOf(
            { offsets, value -> offsets.copy(cloudMusicMs = value) },
            { offsets, value -> offsets.copy(qqMusicMs = value) },
            { offsets, value -> offsets.copy(kugouMs = value) },
            { offsets, value -> offsets.copy(lrclibMs = value) },
            { offsets, value -> offsets.copy(amllTtmlMs = value) },
            { offsets, value -> offsets.copy(biliCcSubtitleMs = value) },
        )
        val rounds = 2_000
        val executor = Executors.newFixedThreadPool(updates.size)
        val start = CountDownLatch(1)
        try {
            updates.forEachIndexed { index, update ->
                executor.execute {
                    start.await()
                    for (round in 1..rounds) {
                        owner.update { update(it, (index + 1) * 10_000L + round) }
                    }
                }
            }
            start.countDown()
            executor.shutdown()
            assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }

        assertEquals(
            LyricSourceDefaultOffsets(
                cloudMusicMs = 10_000L + rounds,
                qqMusicMs = 20_000L + rounds,
                kugouMs = 30_000L + rounds,
                lrclibMs = 40_000L + rounds,
                amllTtmlMs = 50_000L + rounds,
                biliCcSubtitleMs = 60_000L + rounds,
            ),
            owner.current
        )
    }
}
