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
        SpatialMapStore(directory).write("recording|netease-1-", byteArrayOf(1, 2, 3))

        val store = SpatialMapStore(directory)
        assertTrue(store.contains("recording|netease-1-"))
        assertArrayEquals(byteArrayOf(1, 2, 3), store.read("recording|netease-1-"))
        assertNull(store.read("recording|netease-2-"))
        val names = directory.list().orEmpty()
        assertEquals(1, store.usage().songs)
        assertTrue("$names", names.isNotEmpty() && names.none { "netease" in it })
    }

    @Test
    fun `a file that lost its content is made again`() {
        val store = SpatialMapStore(directory)
        store.write("a", ByteArray(400))
        directory.listFiles().orEmpty().filter { it.name.endsWith(".map") }.forEach { it.writeBytes(ByteArray(0)) }

        assertFalse(store.contains("a"))
        assertNull(store.read("a"))
        store.write("a", ByteArray(400))
        assertTrue(store.contains("a"))
        store.forget("a")
        assertFalse(store.contains("a"))
    }

    @Test
    fun `the least recently used results make room`() {
        val store = SpatialMapStore(directory, limitBytes = 1_000)
        repeat(9) { store.write("song$it", ByteArray(100)) }
        val noon = { day: Long -> LocalDate.ofEpochDay(day).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }
        directory.listFiles().orEmpty().forEach { it.setLastModified(noon(10)) }
        assertFalse("nearly full", store.hasRoom())
        store.read("song0")
        store.write("song9", ByteArray(100))
        assertEquals(10, store.usage().songs)
        assertNull("nothing had to go yet", store.evictedUntilDay())

        store.write("song10", ByteArray(100))

        assertTrue(store.contains("song0"))
        assertTrue(store.contains("song9"))
        assertTrue(store.contains("song10"))
        assertEquals(9, store.usage().songs)
        assertEquals("automatic preparation has to look again at what it did until then", 10L, store.evictedUntilDay())
        assertEquals("after a restart", 10L, SpatialMapStore(directory).evictedUntilDay())
    }

    @Test
    fun `an empty store has room`() = assertTrue(SpatialMapStore(directory).hasRoom())

    @Test
    fun `placements made by an older algorithm are deleted and made again`() {
        val old = SpatialMapStore(directory, limitBytes = 1_000, revision = 1)
        repeat(12) { old.write("song$it", ByteArray(100)) }
        checkNotNull(old.evictedUntilDay())

        // 最早的版本没有把版本号写进文件名
        File(directory, "0123.map").writeBytes(ByteArray(9))

        val store = SpatialMapStore(directory, limitBytes = 1_000, revision = 2)

        assertEquals(0, store.usage().songs)
        assertNull(store.read("song11"))
        assertNull("nothing of this revision had to go", store.evictedUntilDay())
        assertTrue(directory.listFiles().orEmpty().none { it.name.endsWith(".map") })

        store.write("song0", byteArrayOf(7))
        assertTrue("a restart keeps the new ones", SpatialMapStore(directory, revision = 2).contains("song0"))
        assertFalse("going back to an older app clears them too", SpatialMapStore(directory, revision = 1).contains("song0"))
        assertEquals(0, SpatialMapStore(directory, revision = 1).usage().songs)
    }
}
