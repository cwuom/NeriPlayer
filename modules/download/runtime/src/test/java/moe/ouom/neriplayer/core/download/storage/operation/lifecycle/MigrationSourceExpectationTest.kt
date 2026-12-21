package moe.ouom.neriplayer.core.download.storage.operation.lifecycle

import moe.ouom.neriplayer.core.download.StoredEntry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 删除前的列举和复制时看到的源文件不一样，就说明复制后被改过，不能删 */
class MigrationSourceExpectationTest {
    private fun current(size: Long, modified: Long) =
        StoredEntry("song.mp3", "/src/song.mp3", "/src/song.mp3", "/src/song.mp3", size, modified)

    @Test
    fun `unchanged source may be deleted`() {
        assertFalse(MigrationSourceExpectation(5L, 1_000L).differsFrom(current(5L, 1_000L)))
    }

    @Test
    fun `changed size or time keeps the source`() {
        assertTrue(MigrationSourceExpectation(5L, 1_000L).differsFrom(current(6L, 1_000L)))
        assertTrue(MigrationSourceExpectation(5L, 1_000L).differsFrom(current(5L, 2_000L)))
    }

    @Test
    fun `values the provider did not report are not compared`() {
        assertFalse(MigrationSourceExpectation(0L, 1_000L).differsFrom(current(9L, 1_000L)))
        assertFalse(MigrationSourceExpectation(5L, 0L).differsFrom(current(5L, 7L)))
        assertFalse(MigrationSourceExpectation(5L, 1_000L).differsFrom(current(0L, 0L)))
    }
}
