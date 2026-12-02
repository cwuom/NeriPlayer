package moe.ouom.neriplayer.core.player.playback

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackFadePreferencesOwnerTest {
    @Test
    fun `starts with fades enabled at 500 ms`() {
        assertEquals(
            PlaybackFadePreferences(
                fadeInEnabled = true,
                crossfadeNextEnabled = true,
                fadeInDurationMs = 500L,
                fadeOutDurationMs = 500L,
                crossfadeInDurationMs = 500L,
                crossfadeOutDurationMs = 500L
            ),
            PlaybackFadePreferencesOwner().current
        )
    }

    @Test
    fun `concurrent per-setting updates never overwrite each other`() {
        val owner = PlaybackFadePreferencesOwner()
        val updates: List<(PlaybackFadePreferences, Long) -> PlaybackFadePreferences> = listOf(
            { prefs, value -> prefs.copy(fadeInEnabled = value % 2L == 0L) },
            { prefs, value -> prefs.copy(crossfadeNextEnabled = value % 2L == 1L) },
            { prefs, value -> prefs.copy(fadeInDurationMs = value) },
            { prefs, value -> prefs.copy(fadeOutDurationMs = value) },
            { prefs, value -> prefs.copy(crossfadeInDurationMs = value) },
            { prefs, value -> prefs.copy(crossfadeOutDurationMs = value) },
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
            PlaybackFadePreferences(
                fadeInEnabled = true,
                crossfadeNextEnabled = false,
                fadeInDurationMs = 30_000L + rounds,
                fadeOutDurationMs = 40_000L + rounds,
                crossfadeInDurationMs = 50_000L + rounds,
                crossfadeOutDurationMs = 60_000L + rounds
            ),
            owner.current
        )
    }

    @Test
    fun `fade steps run every 40 ms within 4 to 30 steps`() {
        assertEquals(0, fadeStepsFor(0L))
        assertEquals(0, fadeStepsFor(-1L))
        assertEquals(4, fadeStepsFor(40L))
        assertEquals(12, fadeStepsFor(500L))
        assertEquals(30, fadeStepsFor(5_000L))
    }
}
