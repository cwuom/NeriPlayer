package moe.ouom.neriplayer.core.player.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NeteaseLyricFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory by lazy { File(folder.root, "lyrics_cache") }
    private val files = NeteaseLyricFiles(limit = 10, writesPerTrim = 3)

    @Test
    fun `the lyrics used longest ago go first and other files stay`() {
        (1L..13L).forEach { id ->
            files.write(directory, id, "lyrics $id")
            files.file(directory, id).setLastModified(id * 10_000L)
        }
        // 第一首刚又放过
        files.file(directory, 1L).setLastModified(1_000_000L)
        val unrelated = listOf("user.lrc", "netease_1.lrc", ".netease_2.json.tmp").map { File(directory, it) }
        unrelated.forEach {
            it.writeText("keep")
            it.setLastModified(1_000L)
        }

        files.trim(directory)

        // 超出三首，再多删一成
        val kept = (1L..13L).filter { files.file(directory, it).exists() }
        assertEquals(listOf(1L) + (6L..13L), kept)
        assertTrue(unrelated.all(File::exists))
    }

    @Test
    fun `nothing is deleted up to the limit or without a directory`() {
        files.trim(directory)
        (1L..10L).forEach { files.write(directory, it, "lyrics $it") }

        files.trim(directory)

        assertEquals(10, directory.listFiles()!!.size)
    }

    @Test
    fun `the directory is only checked now and then`() {
        assertEquals(listOf(true, false, false, true, false), List(5) { files.trimDue() })
    }

    @Test
    fun `saving again replaces the lyrics and leaves no temporary file`() {
        files.write(directory, 7L, "old")
        files.write(directory, 7L, "new")

        assertEquals("new", files.file(directory, 7L).readText())
        assertEquals(listOf("netease_7.json"), directory.list()!!.toList())
    }
}
