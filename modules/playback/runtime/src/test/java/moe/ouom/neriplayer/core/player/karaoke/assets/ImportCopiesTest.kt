package moe.ouom.neriplayer.core.player.karaoke.assets

import org.junit.Assert.assertEquals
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
