package moe.ouom.neriplayer.util.crash

import java.io.File
import moe.ouom.neriplayer.util.crash.SystemRecordFiles.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SystemRecordFilesTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val records by lazy { File(temporaryFolder.root, "system_records") }

    @Test
    fun `only the newest records of each kind are kept`() {
        val traces = (1..4).map { store(Kind.HangTrace, "trace$it.perfetto-trace", it) }
        val snapshots = (5..6).map { store(Kind.MemorySnapshot, "heap$it.perfetto-java-heap-dump", it) }

        assertEquals(listOf(snapshots[1], traces[3], traces[2], traces[1]), SystemRecordFiles.list(records))
        assertTrue(traces[3].name.matches(Regex("anr_trace_\\d{8}_\\d{6}\\.perfetto-trace")))
        assertTrue(SystemRecordFiles.isMemorySnapshot(snapshots[1]))
        assertFalse(SystemRecordFiles.isMemorySnapshot(traces[3]))
        assertEquals(4, SystemRecordFiles.clear(records))
        assertEquals(emptyList<File>(), SystemRecordFiles.list(records))
    }

    @Test
    fun `a missing source or an unusable directory keeps nothing`() {
        assertNull(SystemRecordFiles.store(records, File(temporaryFolder.root, "gone"), Kind.HangTrace))
        val occupied = temporaryFolder.newFile("occupied")
        val source = temporaryFolder.newFile("trace.perfetto-trace")
        assertNull(SystemRecordFiles.store(occupied, source, Kind.HangTrace))
        assertTrue(source.exists())
    }

    private fun store(kind: Kind, name: String, minute: Int): File {
        val source = temporaryFolder.newFile(name).apply { setLastModified(1_000_000_000_000L + minute * 60_000L) }
        return checkNotNull(SystemRecordFiles.store(records, source, kind)).also { assertFalse(source.exists()) }
    }
}
