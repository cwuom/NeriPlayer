package moe.ouom.neriplayer.core.player.runtime.source

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SongUrlResolutionRetryTest {
    @Test
    fun `resolution retries five times before succeeding`() = runBlocking {
        var attempts = 0
        val retryNumbers = mutableListOf<Int>()

        val result = retrySongUrlResolution(
            delayBeforeRetry = { retryNumbers += it }
        ) { attempt ->
            attempts += 1
            if (attempt == SONG_URL_RESOLUTION_RETRY_COUNT) {
                SongUrlResult.Success("https://example.com/audio.m4a")
            } else {
                SongUrlResult.Failure
            }
        }

        assertEquals(SONG_URL_RESOLUTION_RETRY_COUNT + 1, attempts)
        assertEquals((1..SONG_URL_RESOLUTION_RETRY_COUNT).toList(), retryNumbers)
        assertEquals("https://example.com/audio.m4a", (result as SongUrlResult.Success).url)
    }

    @Test
    fun `resolution does not retry a login requirement`() = runBlocking {
        var attempts = 0

        val result = retrySongUrlResolution(
            delayBeforeRetry = { error("login result must not retry") }
        ) {
            attempts += 1
            SongUrlResult.RequiresLogin
        }

        assertEquals(1, attempts)
        assertSame(SongUrlResult.RequiresLogin, result)
    }

    @Test
    fun `a failure that should not be retried resolves once without waiting`() = runTest {
        var attempts = 0

        val result = retrySongUrlResolution(shouldRetry = { false }) {
            attempts += 1
            SongUrlResult.Failure
        }

        assertSame(SongUrlResult.Failure, result)
        assertEquals(1, attempts)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `transient failures keep the full backoff`() = runTest {
        var attempts = 0

        retrySongUrlResolution {
            attempts += 1
            SongUrlResult.Failure
        }

        assertEquals(SONG_URL_RESOLUTION_RETRY_COUNT + 1, attempts)
        assertEquals(3_750L, currentTime)
    }

    @Test
    fun `the retry budget follows the reported failure kind`() {
        val budget = SongUrlRetryBudget()
        assertNull(budget.lastFailureKind)
        assertTrue("unreported failures keep the full budget", budget.allowsRetry(SONG_URL_RESOLUTION_RETRY_COUNT))
        assertFalse(budget.allowsRetry(SONG_URL_RESOLUTION_RETRY_COUNT + 1))

        assertFalse(budget.recordFailure(SongUrlFailureKind.DEFINITIVE, retryNumber = 1))
        assertSame(SongUrlFailureKind.DEFINITIVE, budget.lastFailureKind)

        assertTrue(budget.recordFailure(SongUrlFailureKind.UNCONFIRMED, retryNumber = 1))
        assertFalse(budget.recordFailure(SongUrlFailureKind.UNCONFIRMED, retryNumber = 2))

        assertTrue(budget.recordFailure(SongUrlFailureKind.TRANSIENT, retryNumber = SONG_URL_RESOLUTION_RETRY_COUNT))
        assertFalse(budget.recordFailure(SongUrlFailureKind.TRANSIENT, retryNumber = SONG_URL_RESOLUTION_RETRY_COUNT + 1))
    }

    @Test
    fun `a smaller budget caps every failure kind`() {
        val budget = SongUrlRetryBudget(maxRetries = 1)

        assertTrue(budget.recordFailure(SongUrlFailureKind.TRANSIENT, retryNumber = 1))
        assertFalse(budget.recordFailure(SongUrlFailureKind.TRANSIENT, retryNumber = 2))
        assertThrows(IllegalArgumentException::class.java) { SongUrlRetryBudget(maxRetries = -1) }
    }

    @Test
    fun `authoritative stream wait skips local resolution`() = runBlocking {
        var resolved = false

        val result = resolveSongUrlOrWaitForAuthoritativeStream(
            shouldWaitForAuthoritativeStream = { true }
        ) {
            resolved = true
            SongUrlResult.Failure
        }

        assertSame(SongUrlResult.WaitingForAuthoritativeStream, result)
        assertEquals(false, resolved)
    }

    @Test
    fun `authoritative stream wait is rechecked after local resolution`() = runBlocking {
        var shouldWait = false

        val result = resolveSongUrlOrWaitForAuthoritativeStream(
            shouldWaitForAuthoritativeStream = { shouldWait }
        ) {
            shouldWait = true
            SongUrlResult.Success(
                url = "https://example.com/preview.m4a",
                isPreviewClip = true,
                noticeMessage = "preview"
            )
        }

        assertSame(SongUrlResult.WaitingForAuthoritativeStream, result)
    }
}
