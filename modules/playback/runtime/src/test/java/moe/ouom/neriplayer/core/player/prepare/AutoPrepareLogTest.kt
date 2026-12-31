package moe.ouom.neriplayer.core.player.prepare

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AutoPrepareLogTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "song-prepare/automatic") }
    private val lyrics = mapOf(PrepareItem.LYRICS to "l1")
    private val mood = mapOf(PrepareItem.MOOD to "m1")
    private val both = lyrics + mood

    @Test
    fun `what was done is still known after a restart`() {
        AutoPrepareLog(file).run {
            assertEquals(both, missing("a", both, today = 10))
            remember("a", mood, today = 10, failed = false)
            remember("b", both, today = 11, failed = false)
        }

        AutoPrepareLog(file).run {
            assertEquals("only what was switched on later is left", lyrics, missing("a", both, today = 12))
            assertEquals(emptyMap<PrepareItem, String>(), missing("b", both, today = 400))
            assertEquals(1 to 1, handledOn(10) to handledOn(11))
            assertEquals(2, prepared())
            remember("a", lyrics, today = 12, failed = false)
        }

        val again = AutoPrepareLog(file)
        assertEquals(emptyMap<PrepareItem, String>(), again.missing("a", both, today = 12))
        assertEquals("a song counts once", 2, again.prepared())
    }

    @Test
    fun `a song that failed is left alone for a week`() {
        val log = AutoPrepareLog(file)
        log.remember("a", both, today = 10, failed = true)

        assertEquals(0, log.prepared())
        assertEquals(emptyMap<PrepareItem, String>(), log.missing("a", both, today = 16))
        assertEquals(both, log.missing("a", both, today = 17))
        assertEquals("the clock was set back", both, log.missing("a", both, today = 9))

        log.remember("a", both, today = 17, failed = false)
        assertEquals(1, AutoPrepareLog(file).prepared())
    }

    @Test
    fun `a line that was cut off costs only that song`() {
        AutoPrepareLog(file).remember("a", both, today = 10, failed = false)
        file.appendText("\nb 10 do")

        AutoPrepareLog(file).run {
            assertEquals(emptyMap<PrepareItem, String>(), missing("a", both, today = 10))
            assertEquals(both, missing("b", both, today = 10))
            remember("c", both, today = 10, failed = false)
        }
        assertEquals("the next line does not stick to it", emptyMap<PrepareItem, String>(), AutoPrepareLog(file).missing("c", both, today = 10))
    }

    @Test
    fun `the file does not grow forever`() {
        file.parentFile!!.mkdirs()
        file.writeText((0 until 12_500).joinToString("\n") { "song${it % 11_000} 5 done MOOD@m1" })

        val log = AutoPrepareLog(file)

        assertEquals(10_000, log.prepared())
        assertEquals("the newest stay", emptyMap<PrepareItem, String>(), log.missing("song1499", mood, today = 5))
        assertEquals(10_000, file.readLines().size)
    }

    @Test
    fun `items a newer version added are ignored`() {
        file.parentFile!!.mkdirs()
        file.writeText("a 5 done MOOD@m1,SPATIAL@s1")

        assertEquals(lyrics, AutoPrepareLog(file).missing("a", both, today = 5))
        assertTrue(AutoPrepareLog(File(folder.root, "none")).missing("a", both, today = 5) == both)
    }

    @Test
    fun `a new model or method does the item again`() {
        AutoPrepareLog(file).remember("a", both, today = 5, failed = false)
        val newer = mapOf(PrepareItem.LYRICS to "l2")

        AutoPrepareLog(file).run {
            assertEquals("the mood is still good", newer, missing("a", mood + newer, today = 6))
            remember("a", newer, today = 6, failed = false)
        }
        assertEquals(emptyMap<PrepareItem, String>(), AutoPrepareLog(file).missing("a", mood + newer, today = 7))
        assertNotEquals(versionOf("model a|b", 10), versionOf("model a|b", 11))
        assertTrue("it has to fit into one column", versionOf("model a, b", 10).all(Char::isLetterOrDigit))
    }
}
