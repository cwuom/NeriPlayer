package moe.ouom.neriplayer.core.player.lyrics.align

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MarkedLyricsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "files/recalibrated") }

    @Test
    fun `choices survive a restart until they are taken back`() {
        val lyrics = MarkedLyrics(file)
        assertTrue(lyrics.fingerprints.value.isEmpty())

        lyrics.add("a")
        lyrics.add("b")
        assertEquals(listOf("a", "b"), MarkedLyrics(file).fingerprints.value)

        lyrics.remove("a")
        assertEquals(listOf("b"), lyrics.fingerprints.value)
        assertEquals(listOf("b"), MarkedLyrics(file).fingerprints.value)

        lyrics.remove("b")
        assertTrue(MarkedLyrics(file).fingerprints.value.isEmpty())
    }

    @Test
    fun `the oldest choice is forgotten first and choosing again keeps it`() {
        val lyrics = MarkedLyrics(file, limit = 2)

        listOf("a", "b", "a", "c").forEach(lyrics::add)

        assertEquals(listOf("a", "c"), lyrics.fingerprints.value)
    }

    @Test
    fun `a file that cannot be used does not stop the choice from working now`() {
        file.mkdirs()
        File(file, "in the way").writeText("x")
        val lyrics = MarkedLyrics(file)

        lyrics.add("a")

        assertEquals(listOf("a"), lyrics.fingerprints.value)
        assertTrue(MarkedLyrics(file).fingerprints.value.isEmpty())
    }
}
