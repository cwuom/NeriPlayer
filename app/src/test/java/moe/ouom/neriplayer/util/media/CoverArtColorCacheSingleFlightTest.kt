package moe.ouom.neriplayer.util.media

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.artwork.CoverArtColorSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class CoverArtColorCacheSingleFlightTest {
    private val sample = CoverArtColorSample(seedHex = "#336699", baseColorArgb = 0xFF336699.toInt())

    @Test
    fun `a waiter reloads instead of reporting a failure when the owner is cancelled`() = runTest {
        val key = "single-flight-owner-cancelled"
        val ownerStarted = CompletableDeferred<Unit>()
        val owner = launch {
            CoverArtColorCache.loadDeduplicated(key) {
                ownerStarted.complete(Unit)
                awaitCancellation()
            }
        }
        ownerStarted.await()
        val loads = AtomicInteger()
        val waiter = async { CoverArtColorCache.loadDeduplicated(key) { loads.incrementAndGet(); sample } }
        runCurrent()

        owner.cancel()

        assertSame(sample, waiter.await())
        assertEquals(1, loads.get())
    }

    @Test
    fun `concurrent callers share one load and the result is cached`() = runTest {
        val key = "single-flight-shared"
        val release = CompletableDeferred<Unit>()
        val loads = AtomicInteger()
        val first = async { CoverArtColorCache.loadDeduplicated(key) { loads.incrementAndGet(); release.await(); sample } }
        val second = async { CoverArtColorCache.loadDeduplicated(key) { loads.incrementAndGet(); sample } }
        runCurrent()
        release.complete(Unit)

        assertSame(sample, first.await())
        assertSame(sample, second.await())
        assertSame(sample, CoverArtColorCache.loadDeduplicated(key) { error("cached result expected") })
        assertEquals(1, loads.get())
    }

    @Test
    fun `a failed load is shared with waiters but not cached`() = runTest {
        val key = "single-flight-failure"
        val release = CompletableDeferred<Unit>()
        val owner = async<CoverArtColorSample?> {
            CoverArtColorCache.loadDeduplicated(key) { release.await(); error("decode failed") }
        }
        val waiter = async { CoverArtColorCache.loadDeduplicated(key) { sample } }
        runCurrent()
        release.complete(Unit)

        assertNull(owner.await())
        assertNull(waiter.await())
        assertSame(sample, CoverArtColorCache.loadDeduplicated(key) { sample })
    }
}
