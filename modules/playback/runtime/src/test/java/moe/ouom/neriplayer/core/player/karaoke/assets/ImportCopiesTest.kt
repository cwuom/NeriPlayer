package moe.ouom.neriplayer.core.player.karaoke.assets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CancellationException

class ImportCopiesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val copies get() = folder.root.resolve("downloads").listFiles().orEmpty().toList()

    @Test
    fun `a file that is too large leaves nothing behind for the next one`() {
        ImportCopies(KaraokeAssetStore(folder.root), maxBytes = 100).use { imports ->
            assertNull(imports.add(ByteArray(101).inputStream()))
            assertTrue(copies.isEmpty())

            assertNotNull(imports.add(ByteArray(100).inputStream()))
            assertEquals(1, copies.size)
        }
        assertTrue(copies.isEmpty())
    }

    @Test
    fun `only copies left by an earlier process are cleared at startup`() {
        val store = KaraokeAssetStore(folder.root)
        val dayAgo = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        val leftover = store.newImportFile(0).apply { writeText("old"); setLastModified(dayAgo) }
        val importing = store.newImportFile(1).apply { writeText("new") }
        val partial = store.partFile(KaraokeRemoteFile("m.pte", 10L, "ab".repeat(32)))
            .apply { writeText("half"); setLastModified(dayAgo) }

        store.clearLeftoverImports()

        assertFalse(leftover.exists())
        assertTrue(importing.isFile)
        assertTrue(partial.isFile)
    }

    @Test
    fun `an import never reuses the path of a copy left by an earlier process`() {
        val leftover = KaraokeAssetStore(folder.root).newImportFile(0)
        Thread.sleep(5)

        assertNotEquals(leftover, KaraokeAssetStore(folder.root).newImportFile(0))
    }

    @Test
    fun `copying stops as soon as it is cancelled`() {
        var active = true
        val endless = object : java.io.InputStream() {
            override fun read(): Int = 1.also { active = false }
        }
        ImportCopies(KaraokeAssetStore(folder.root), checkActive = { if (!active) throw CancellationException() }).use { imports ->
            assertThrows(CancellationException::class.java) { imports.add(endless) }
        }
        assertTrue(copies.isEmpty())
    }
}
