package moe.ouom.neriplayer.core.player.playback

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.debug.PlayerMainThreadContract
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlaybackRequestTokenTest {
    private val attempt = PlayerManager.playbackAttempt
    private var previousToken = 0L
    private var previousEnabled = false
    private lateinit var previousIsMainThread: () -> Boolean
    private lateinit var previousOnViolation: (IllegalStateException) -> Unit

    @Before
    fun captureState() {
        previousToken = PlayerManager.playbackRequestToken
        previousEnabled = PlayerMainThreadContract.enabled
        previousIsMainThread = PlayerMainThreadContract.isMainThread
        previousOnViolation = PlayerMainThreadContract.onViolation
    }

    @After
    fun restoreState() {
        attempt.overrideForTest { copy(requestToken = previousToken) }
        PlayerMainThreadContract.enabled = previousEnabled
        PlayerMainThreadContract.isMainThread = previousIsMainThread
        PlayerMainThreadContract.onViolation = previousOnViolation
    }

    @Test
    fun `advancing returns the new token`() {
        attempt.overrideForTest { copy(requestToken = 41L) }

        assertEquals(42L, attempt.advanceRequestToken())
        assertEquals(42L, PlayerManager.playbackRequestToken)
    }

    @Test
    fun `concurrent advances never lose an update`() {
        PlayerMainThreadContract.enabled = false
        attempt.overrideForTest { copy(requestToken = 0L) }
        val threads = 8
        val advancesPerThread = 2_000
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val work = List(threads) {
                pool.submit {
                    start.await()
                    repeat(advancesPerThread) { attempt.advanceRequestToken() }
                }
            }
            start.countDown()
            work.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }

        assertEquals((threads * advancesPerThread).toLong(), PlayerManager.playbackRequestToken)
    }

    @Test
    fun `a background advance is reported before the token moves`() {
        attempt.overrideForTest { copy(requestToken = 7L) }
        PlayerMainThreadContract.enabled = true
        PlayerMainThreadContract.isMainThread = { false }
        PlayerMainThreadContract.onViolation = { throw it }

        val violation = assertThrows(IllegalStateException::class.java) {
            attempt.advanceRequestToken()
        }

        assertTrue(violation.message!!.contains("advancePlaybackRequestToken"))
        assertEquals(7L, PlayerManager.playbackRequestToken)
    }
}
