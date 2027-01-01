package moe.ouom.neriplayer.core.player.spatial

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

class SpatialMapStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory by lazy { File(folder.root, "maps") }

    @Test
    fun `a result survives a restart and does not name the song`() {
        SpatialMapStore(directory).write("recording|netease-1-", SpatialResult.Map(byteArrayOf(1, 2, 3)))

        val store = SpatialMapStore(directory)
        assertTrue(store.contains("recording|netease-1-"))
        assertArrayEquals(byteArrayOf(1, 2, 3), (store.read("recording|netease-1-") as SpatialResult.Map).data)
        assertNull(store.read("recording|netease-2-"))
        val names = directory.list().orEmpty()
        assertEquals(1, names.size)
        assertFalse(names.single().contains("netease"))
    }

    @Test
    fun `a song that should stay as it is is remembered too`() {
        val store = SpatialMapStore(directory)
        store.write("a", SpatialResult.KeepOriginal)
        assertEquals(SpatialResult.KeepOriginal, store.read("a"))
        store.forget("a")
        assertNull(store.read("a"))
    }

    @Test
    fun `the least recently used results make room`() {
        val store = SpatialMapStore(directory, limitBytes = 1_000)
        repeat(9) { store.write("song$it", SpatialResult.Map(ByteArray(100))) }
        val noon = { day: Long -> LocalDate.ofEpochDay(day).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }
        directory.listFiles().orEmpty().forEach { it.setLastModified(noon(10)) }
        assertFalse("nearly full", store.hasRoom())
        store.read("song0")
        store.write("song9", SpatialResult.Map(ByteArray(100)))
        assertEquals(10, store.usage().songs)
        assertNull("nothing had to go yet", store.evictedUntilDay())

        store.write("song10", SpatialResult.Map(ByteArray(100)))

        assertTrue(store.contains("song0"))
        assertTrue(store.contains("song9"))
        assertTrue(store.contains("song10"))
        assertEquals(9, store.usage().songs)
        assertEquals("automatic preparation has to look again at what it did until then", 10L, store.evictedUntilDay())
        assertEquals("after a restart", 10L, SpatialMapStore(directory).evictedUntilDay())
    }

    @Test
    fun `an empty store has room`() = assertTrue(SpatialMapStore(directory).hasRoom())
}
