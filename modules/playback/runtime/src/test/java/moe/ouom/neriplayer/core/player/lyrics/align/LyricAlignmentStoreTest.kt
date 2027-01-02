package moe.ouom.neriplayer.core.player.lyrics.align

import moe.ouom.neriplayer.lyrics.align.AlignedLyricLine
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

class LyricAlignmentStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory by lazy { File(folder.root, "alignments") }
    private val store by lazy { LyricAlignmentStore(directory, limit = 2) }

    @Test
    fun `a stored alignment is read back unchanged`() {
        store.write("song", stored(offsetMs = -120, lyricOffsetMs = 1_000L))

        val read = checkNotNull(store.read("song"))

        assertEquals(1_000L, read.lyricOffsetMs)
        assertEquals(-120, read.alignment.offsetMs)
        assertTrue(read.alignment.timed)
        val line = read.alignment.lines.single()
        assertEquals(3, line.entryIndex)
        assertTrue(line.trusted)
        assertArrayEquals(intArrayOf(1, 2), line.unitEnds)
        assertArrayEquals(intArrayOf(10, 20), line.startMs)
        assertArrayEquals(intArrayOf(20, 45), line.endMs)
    }

    @Test
    fun `an unknown lyric offset stays unknown`() {
        store.write("song", stored(offsetMs = null, lyricOffsetMs = 0L))

        assertNull(checkNotNull(store.read("song")).alignment.offsetMs)
    }

    @Test
    fun `a result nobody has shown yet has no lyric offset and can be completed later`() {
        store.write("song", stored(lyricOffsetMs = null))
        assertNull(checkNotNull(store.read("song")).lyricOffsetMs)

        store.write("song", stored(lyricOffsetMs = -300L))

        assertEquals(-300L, checkNotNull(store.read("song")).lyricOffsetMs)
        assertEquals(1, directory.listFiles()!!.size)
    }

    @Test
    fun `everything can be forgotten at once`() {
        store.clear()
        store.write("song", stored(lyricOffsetMs = 0L))

        store.clear()

        assertNull(store.read("song"))
        assertEquals(0, directory.listFiles()!!.size)
    }

    @Test
    fun `results from the cache folder move to where the system does not clear them`() {
        val cached = File(folder.root, "cache/alignments")
        LyricAlignmentStore(cached).write("song", stored(lyricOffsetMs = 40L))
        val kept = File(folder.root, "files/alignments")

        assertEquals(40L, checkNotNull(LyricAlignmentStore(keptAlignments(kept, cached)).read("song")).lyricOffsetMs)
        assertFalse(cached.exists())

        LyricAlignmentStore(cached).write("other", stored())
        assertNull("an older app version wrote it, newer results are not replaced", LyricAlignmentStore(keptAlignments(kept, cached)).read("other"))
        assertEquals(40L, checkNotNull(LyricAlignmentStore(kept).read("song")).lyricOffsetMs)
    }

    @Test
    fun `nothing is created before there is a result`() {
        val kept = File(folder.root, "files/alignments")

        assertEquals(kept, keptAlignments(kept, File(folder.root, "none")))
        assertFalse(kept.exists())
    }

    @Test
    fun `a damaged file is ignored and removed`() {
        store.write("song", stored())
        val file = directory.listFiles()!!.single()
        file.writeBytes(file.readBytes().copyOf(12))

        assertNull(store.read("song"))
        assertFalse(file.exists())
    }

    @Test
    fun `a file from another version or with an impossible size is ignored`() {
        store.write("song", stored())
        val file = directory.listFiles()!!.single()
        val intact = file.readBytes()

        file.writeBytes(intact.copyOf().also { it[0] = 99 })
        assertNull(store.read("song"))

        file.writeBytes(intact.copyOf().also { it[LINE_COUNT_OFFSET] = 0x7f })
        assertNull(store.read("song"))
    }

    @Test
    fun `the result that was not used for longest is dropped first`() {
        store.write("a", stored())
        store.write("b", stored())
        directory.listFiles()!!.forEach { it.setLastModified(if (it.name.startsWith("a")) 1_000L else 2_000L) }
        assertNotNull(store.read("a"))

        store.write("c", stored())

        assertNull(store.read("b"))
        assertNotNull(store.read("a"))
        assertNotNull(store.read("c"))
    }

    @Test
    fun `it is known until when results were thrown away`() {
        store.write("a", stored())
        store.write("b", stored())
        assertNull(store.evictedUntilDay())
        val noon = { day: Long -> LocalDate.ofEpochDay(day).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }
        directory.listFiles()!!.forEach { it.setLastModified(noon(if (it.name.startsWith("a")) 10L else 20L)) }

        store.write("c", stored())
        assertEquals(10L, store.evictedUntilDay())
        assertEquals("after a restart", 10L, LyricAlignmentStore(directory, limit = 2).evictedUntilDay())

        store.write("d", stored())
        assertEquals(20L, store.evictedUntilDay())
        assertNotNull(store.read("c"))
        assertEquals("the note itself takes no place", 2, directory.listFiles()!!.count { it.name != "evicted" })

        store.clear()
        assertNull(store.evictedUntilDay())
        assertNull(LyricAlignmentStore(directory).evictedUntilDay())
    }

    @Test
    fun `a directory that cannot be written only costs the next start`() {
        directory.writeText("not a directory")

        store.write("song", stored(lyricOffsetMs = null))
        store.write("song", stored(lyricOffsetMs = -300L))

        assertEquals(-300L, checkNotNull(store.read("song")).lyricOffsetMs)
        assertNull(LyricAlignmentStore(directory).read("song"))
        store.clear()
        assertNull(store.read("song"))
    }

    @Test
    fun `only a few unsaved results are kept and saving replaces them`() {
        directory.writeText("not a directory")
        repeat(17) { store.write("song$it", stored(lyricOffsetMs = it.toLong())) }
        assertNull(store.read("song0"))
        assertEquals(16L, checkNotNull(store.read("song16")).lyricOffsetMs)

        directory.delete()
        store.write("song16", stored(lyricOffsetMs = 5L))

        assertEquals(5L, checkNotNull(store.read("song16")).lyricOffsetMs)
        assertEquals(5L, checkNotNull(LyricAlignmentStore(directory).read("song16")).lyricOffsetMs)
    }

    @Test
    fun `lyrics that never match are remembered only until the next start`() {
        assertFalse(store.rememberUnmatched("song").alignment.usable)

        // 用户调偏移时会把读到的结果原样写回去
        store.write("song", StoredAlignment(checkNotNull(store.read("song")).alignment))

        assertFalse(checkNotNull(store.read("song")).alignment.usable)
        assertFalse(directory.exists())
        assertNull(LyricAlignmentStore(directory).read("song"))
        store.clear()
        assertNull(store.read("song"))
    }

    @Test
    fun `the batch lasts until the results are cleared`() {
        val batch = store.batch()
        repeat(5) { store.write("song$it", stored()) }

        assertEquals("trimming keeps it", batch, LyricAlignmentStore(directory, limit = 2).batch())
        store.clear()
        assertNotEquals(batch, store.batch())
    }

    @Test
    fun `only the latest lyrics that never match are remembered`() {
        repeat(257) { store.rememberUnmatched("song$it") }

        assertNull(store.read("song0"))
        assertNotNull(store.read("song1"))
        assertNotNull(store.read("song256"))
    }

    @Test
    fun `the key depends on audio lyrics and model and does not reveal them`() {
        val key = alignmentKey("song-320k", "lyrics", "model")

        assertEquals(key, alignmentKey("song-320k", "lyrics", "model"))
        assertEquals(40, key.length)
        listOf(
            alignmentKey("song-flac", "lyrics", "model"),
            alignmentKey("song-320k", "other", "model"),
            alignmentKey("song-320k", "lyrics", "model2"),
            alignmentKey("song-320kl", "yrics", "model")
        ).forEach { assertNotEquals(key, it) }
    }

    private fun stored(offsetMs: Int? = 0, lyricOffsetMs: Long? = 0L) = StoredAlignment(
        LyricAlignment(
            lines = listOf(AlignedLyricLine(3, intArrayOf(1, 2), intArrayOf(10, 20), intArrayOf(20, 45), trusted = true)),
            offsetMs = offsetMs,
            timed = true
        ),
        lyricOffsetMs
    )

    private companion object {
        /** 格式、有没有歌词偏移、歌词偏移、两个标记和行偏移之后就是行数的最高字节 */
        const val LINE_COUNT_OFFSET = 1 + 1 + 8 + 1 + 1 + 4
    }
}
