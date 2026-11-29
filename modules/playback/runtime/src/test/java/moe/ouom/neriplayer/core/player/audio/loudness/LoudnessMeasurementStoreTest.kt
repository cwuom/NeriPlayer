package moe.ouom.neriplayer.core.player.audio.loudness

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import moe.ouom.neriplayer.core.player.audio.processing.LoudnessMeasurement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LoudnessMeasurementStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val full = LoudnessMeasurement(rms = 0.1f, peak = 0.7f, durationSeconds = 210f)
    private val partial = LoudnessMeasurement(rms = 0.3f, peak = 0.9f, durationSeconds = 30f)

    @Test
    fun `measurements survive a restart`() {
        val file = folder.root.resolve("loudness.bin")
        val scope = TestScope()
        LoudnessMeasurementStore(file, scope).apply {
            onMeasured("song|NETEASE", full)
            onMeasured("song|BILIBILI", partial)
        }
        assertFalse(file.exists())

        scope.advanceTimeBy(LoudnessMeasurementStore.DEFAULT_SAVE_DEBOUNCE_MS + 1L)
        scope.runCurrent()
        val restored = LoudnessMeasurementStore(file, TestScope()).apply { load() }

        assertEquals(full, restored.get("song|NETEASE"))
        assertEquals(partial, restored.get("song|BILIBILI"))
    }

    @Test
    fun `partial listen keeps the fuller cached measurement`() {
        val store = LoudnessMeasurementStore(folder.root.resolve("loudness.bin"), TestScope())

        store.onMeasured("song", full)
        store.onMeasured("song", partial)

        assertEquals(full, store.get("song"))
    }

    @Test
    fun `least recently played tracks are evicted first`() {
        val file = folder.root.resolve("loudness.bin")
        val store = LoudnessMeasurementStore(file, TestScope(), maxEntries = 2)

        store.onMeasured("a", full)
        store.onMeasured("b", full)
        store.get("a")
        store.onMeasured("c", full)
        store.saveNow()
        val restored = LoudnessMeasurementStore(file, TestScope(), maxEntries = 2).apply { load() }

        assertEquals(full, restored.get("a"))
        assertNull(restored.get("b"))
        assertEquals(full, restored.get("c"))
    }

    @Test
    fun `loading keeps measurements taken before the file was read`() {
        val file = folder.root.resolve("loudness.bin")
        LoudnessMeasurementStore(file, TestScope()).apply {
            onMeasured("song", partial)
            onMeasured("other", partial)
            saveNow()
        }
        val store = LoudnessMeasurementStore(file, TestScope())

        store.onMeasured("song", full)
        store.load()

        assertEquals(full, store.get("song"))
        assertEquals(partial, store.get("other"))
    }

    @Test
    fun `unreadable cache files are ignored`() {
        val file = folder.root.resolve("loudness.bin").apply { writeBytes(byteArrayOf(0, 0, 0, 9, 1)) }
        val truncated = folder.root.resolve("truncated.bin").apply { writeBytes(byteArrayOf(0, 0, 0, 1, 0, 0, 0, 5)) }

        val store = LoudnessMeasurementStore(file, TestScope()).apply { load() }
        val truncatedStore = LoudnessMeasurementStore(truncated, TestScope()).apply { load() }

        assertNull(store.get("song"))
        assertNull(truncatedStore.get("song"))
    }

    @Test
    fun `oversized keys are skipped instead of breaking the whole save`() {
        val file = folder.root.resolve("loudness.bin")
        val store = LoudnessMeasurementStore(file, TestScope())

        store.onMeasured("x".repeat(5_000), full)
        store.onMeasured("song", full)
        store.saveNow()

        assertTrue(file.isFile)
        assertEquals(full, LoudnessMeasurementStore(file, TestScope()).apply { load() }.get("song"))
    }
}
