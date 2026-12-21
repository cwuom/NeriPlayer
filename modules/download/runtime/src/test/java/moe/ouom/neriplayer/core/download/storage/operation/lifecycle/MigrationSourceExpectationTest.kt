package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import moe.ouom.neriplayer.core.download.StoredEntry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 删除前的列举和本次恢复列举到的源文件不一样，就说明期间被改过，整批都不能删 */
class MigrationSourceExpectationTest {
    private val expected = MigrationSourceExpectation(name = "song.mp3", sizeBytes = 100L, lastModifiedMs = 500L)

    private fun current(
        name: String = "song.mp3",
        size: Long = 100L,
        modified: Long = 500L,
        directory: Boolean = false
    ) = StoredEntry(name, "/src/song.mp3", "/src/song.mp3", "/src/song.mp3", size, modified, isDirectory = directory)

    @Test
    fun `unchanged source may be deleted`() {
        assertFalse(expected.differsFrom(current()))
    }

    @Test
    fun `changed size or time keeps the source`() {
        assertTrue(expected.differsFrom(current(size = 101L)))
        assertTrue(expected.differsFrom(current(modified = 501L)))
    }

    @Test
    fun `a known value turning unknown keeps the source`() {
        assertTrue(expected.differsFrom(current(modified = 0L)))
        assertTrue(expected.differsFrom(current(size = 0L, modified = 0L)))
    }

    @Test
    fun `a rename or a directory under the same reference keeps the source`() {
        assertTrue(expected.differsFrom(current(name = "other.mp3")))
        assertTrue(expected.differsFrom(current(size = 0L, modified = 0L, directory = true)))
    }

    @Test
    fun `values unknown at copy time are not compared`() {
        val unknown = MigrationSourceExpectation(name = "song.mp3", sizeBytes = 0L, lastModifiedMs = 0L)
        assertFalse(unknown.differsFrom(current(size = 9L, modified = 7L)))
    }
}
