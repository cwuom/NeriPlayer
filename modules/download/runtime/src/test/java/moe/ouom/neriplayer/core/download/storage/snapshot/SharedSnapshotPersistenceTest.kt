package moe.ouom.neriplayer.core.download.storage.snapshot

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.StoredEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class SharedSnapshotPersistenceTest {
    private val file = FakeFile()
    private val shared = SharedSnapshotPersistence { file }
    private val store get() = shared(mock(Context::class.java))

    @Test
    fun `everyone who asks at startup gets the same read`() = runTest {
        file.content = "root-a" to snapshot("a")

        val answers = List(3) { async { store.restore("root-a") } }.awaitAll()

        answers.forEach { answer -> assertSame(file.content?.second, answer?.second) }
        assertSame(file.content?.second, store.restore()?.second)
        assertEquals(1, file.reads)
    }

    @Test
    fun `the index of another folder is not handed out`() = runTest {
        file.content = "root-a" to snapshot("a")
        store.restore("root-a")

        assertNull(store.restore("root-b"))
        assertEquals(2, file.reads)
    }

    @Test
    fun `the same content is written once`() = runTest {
        assertTrue(store.persist("root-a", snapshot("a")))
        assertTrue(store.persist("root-a", snapshot("a")))
        assertEquals(1, file.writes)

        assertTrue(store.persist("root-b", snapshot("a")))
        assertTrue(store.persist("root-b", snapshot("a", "b")))
        assertEquals(3, file.writes)
        assertEquals(snapshot("a", "b"), store.restore("root-b")?.second)
        assertEquals(0, file.reads)
    }

    @Test
    fun `entries in another order are written again`() = runTest {
        fun covers(vararg names: String) = snapshot("a").copy(
            coverEntriesByName = names.associateWith { name -> StoredEntry(name, "/$name", "", null, 1L, 1L) }
        )
        store.persist("root-a", covers("x", "y"))

        assertTrue(store.persist("root-a", covers("y", "x")))

        assertEquals(2, file.writes)
        assertEquals(listOf("y", "x"), store.restore("root-a")?.second?.coverEntriesByName?.keys?.toList())
    }

    @Test
    fun `a failed write is tried again`() = runTest {
        file.writable = false
        assertFalse(store.persist("root-a", snapshot("a")))
        file.writable = true

        assertTrue(store.persist("root-a", snapshot("a")))
        assertEquals("root-a", file.content?.first)
    }

    @Test
    fun `nothing is handed out after the file was cleared`() = runTest {
        store.persist("root-a", snapshot("a"))
        store.clear()

        assertNull(store.restore("root-a"))
        assertTrue(store.persist("root-a", snapshot("a")))
        assertEquals(2, file.writes)
    }

    @Test
    fun `a read that overlaps a write or a clear is not kept`() = runTest {
        file.content = "root-a" to snapshot("old")
        val gate = CompletableDeferred<Unit>().also { file.gate = it }
        val slowRead = async { store.restore("root-a") }
        runCurrent()
        store.clear()
        gate.complete(Unit)

        assertEquals(snapshot("old"), slowRead.await()?.second)
        assertNull(store.restore("root-a"))
    }

    private fun snapshot(vararg names: String): DownloadLibrarySnapshot = ManagedDownloadSnapshotIndex.compose(
        audioEntries = names.map { name -> StoredEntry(name, "/music/$name", "", "/music/$name", 1L, 1L) },
        metadataEntries = emptyList(),
        metadataByAudioName = emptyMap(),
        coverEntries = emptyList(),
        lyricEntries = emptyList()
    )

    private class FakeFile : ManagedDownloadSnapshotPersistenceStore {
        var content: Pair<String, DownloadLibrarySnapshot>? = null
        var gate: CompletableDeferred<Unit>? = null
        var writable = true
        var reads = 0
        var writes = 0

        override suspend fun restore(expectedKey: String?): Pair<String, DownloadLibrarySnapshot>? {
            reads++
            val read = content?.takeIf { expectedKey == null || it.first == expectedKey }
            gate?.await()
            return read
        }

        override suspend fun persist(cacheKey: String, snapshot: DownloadLibrarySnapshot): Boolean {
            if (!writable) return false
            writes++
            content = cacheKey to snapshot
            return true
        }

        override suspend fun clear(): Boolean {
            if (writable) content = null
            return writable
        }
    }
}
