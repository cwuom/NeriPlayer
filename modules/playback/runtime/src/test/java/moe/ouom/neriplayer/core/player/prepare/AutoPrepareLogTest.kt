package moe.ouom.neriplayer.core.player.prepare

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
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
    fun `what was done is still known after a restart`() = runBlocking {
        AutoPrepareLog(file).run {
            assertEquals(both, missing("a", both, today = 10))
            remember("a", mood, today = 10, failed = false)
            remember("b", both, today = 11, failed = false)
        }

        AutoPrepareLog(file).run {
            assertEquals("only what was switched on later is left", lyrics, missing("a", both, today = 12))
            assertEquals(emptyMap<PrepareItem, String>(), missing("b", both, today = 400))
            assertEquals(1 to 1, handledOn(10) to handledOn(11))
            assertEquals(2, prepared.first())
            remember("a", lyrics, today = 12, failed = false)
        }

        val again = AutoPrepareLog(file)
        assertEquals(emptyMap<PrepareItem, String>(), again.missing("a", both, today = 12))
        assertEquals("a song counts once", 2, again.prepared.first())
    }

    @Test
    fun `a song that failed is left alone for a week`() = runBlocking {
        val log = AutoPrepareLog(file)
        log.remember("a", both, today = 10, failed = true)

        assertEquals(0, log.prepared.first())
        assertEquals(emptyMap<PrepareItem, String>(), log.missing("a", both, today = 16))
        assertEquals(both, log.missing("a", both, today = 17))
        assertEquals("the clock was set back", both, log.missing("a", both, today = 9))

        log.remember("a", both, today = 17, failed = false)
        assertEquals(1, AutoPrepareLog(file).prepared.first())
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
    fun `the file does not grow forever`() = runBlocking {
        file.parentFile!!.mkdirs()
        file.writeText((0 until 12_500).joinToString("\n") { "song${it % 11_000} 5 done MOOD@m1" })

        val log = AutoPrepareLog(file)

        assertEquals(10_000, log.prepared.first())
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

    @Test
    fun `an item whose results were thrown away is done again, but not twice on one day`() {
        var evictedUntil: Long? = null
        val log = AutoPrepareLog(file) { item -> evictedUntil.takeIf { item == PrepareItem.LYRICS } }
        log.remember("old", both, today = 10, failed = false)
        log.remember("new", both, today = 12, failed = false)
        assertEquals(emptyMap<PrepareItem, String>(), log.missing("old", both, today = 13))

        evictedUntil = 11
        assertEquals("the mood is kept elsewhere", lyrics, log.missing("old", both, today = 13))
        assertEquals("used or made later", emptyMap<PrepareItem, String>(), log.missing("new", both, today = 13))

        evictedUntil = 13
        log.remember("old", lyrics, today = 13, failed = false)
        assertEquals("it was just done", emptyMap<PrepareItem, String>(), log.missing("old", both, today = 13))
        assertEquals(lyrics, log.missing("old", both, today = 14))
    }

    @Test
    fun `only the damaged item of one song is done again`() = runBlocking {
        val log = AutoPrepareLog(file)
        log.remember("a", both, today = 10, failed = false)
        log.remember("b", both, today = 10, failed = false)
        log.remember("c", mood, today = 10, failed = false)
        listOf("a", "c", "never prepared").forEach { log.forget(it, PrepareItem.LYRICS) }

        for (known in listOf(log, AutoPrepareLog(file))) {
            assertEquals("on the same day too", lyrics, known.missing("a", both, today = 10))
            assertEquals(emptyMap<PrepareItem, String>(), known.missing("b", both, today = 11))
            assertEquals(emptyMap<PrepareItem, String>(), known.missing("c", mood, today = 11))
            assertEquals("the songs still count for that day", 3, known.handledOn(10))
        }

        log.remember("a", lyrics, today = 12, failed = false)
        assertEquals(emptyMap<PrepareItem, String>(), AutoPrepareLog(file).missing("a", both, today = 13))
        log.forget("c", PrepareItem.MOOD)
        assertEquals("nothing of it is left", 2, AutoPrepareLog(file).prepared.first())
        assertEquals(mood, AutoPrepareLog(file).missing("c", mood, today = 11))
    }

    @Test
    fun `working on one item does not make the others look newer`() {
        var evictedUntil: Long? = null
        val log = { AutoPrepareLog(file) { item -> evictedUntil.takeIf { item == PrepareItem.LYRICS } } }
        log().remember("a", lyrics, today = 10, failed = false)
        log().remember("a", mood, today = 20, failed = false)
        assertEquals("the song counts for the day it was last worked on", 0 to 1, log().run { handledOn(10) to handledOn(20) })

        evictedUntil = 15
        assertEquals("the lyrics were gone before the mood was made", lyrics, log().missing("a", both, today = 21))

        log().remember("a", lyrics, today = 21, failed = false)
        evictedUntil = 20
        assertEquals(emptyMap<PrepareItem, String>(), log().missing("a", both, today = 22))
    }

    @Test
    fun `a log without a day for every item still counts`() {
        file.parentFile!!.mkdirs()
        file.writeText("a 5 done LYRICS@l1,MOOD@m1")
        val log = AutoPrepareLog(file) { item -> 5L.takeIf { item == PrepareItem.LYRICS } }

        assertEquals("they were all made on the day of the line", lyrics, log.missing("a", both, today = 6))
        assertEquals(emptyMap<PrepareItem, String>(), AutoPrepareLog(file).missing("a", both, today = 6))
    }

    @Test
    fun `the number of songs changes while it is shown`() = runBlocking {
        val log = AutoPrepareLog(file)
        val seen = async(start = CoroutineStart.UNDISPATCHED) { log.prepared.take(2).toList() }

        log.remember("a", both, today = 10, failed = true)
        log.remember("b", both, today = 10, failed = false)

        assertEquals(listOf(0, 1), seen.await())
    }
}
