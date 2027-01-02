package moe.ouom.neriplayer.common.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

class EvictionMarkTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "store/evicted") }

    @Test
    fun `the latest time is kept and survives a restart`() {
        val mark = EvictionMark(file)
        assertEquals(0L, mark.untilMs)
        assertNull("nothing was ever deleted", mark.untilDay())

        mark.note(0L)
        assertEquals("nothing to remember", false, file.exists())
        mark.note(2_000L)
        mark.note(1_000L)

        assertEquals(2_000L, mark.untilMs)
        assertEquals(2_000L, EvictionMark(file).untilMs)
        mark.clear()
        assertEquals(0L, mark.untilMs)
        assertEquals(0L, EvictionMark(file).untilMs)
    }

    @Test
    fun `the day is the one on the calendar of the phone`() {
        val day = LocalDate.of(2027, 1, 1)
        val mark = EvictionMark(file).apply { note(day.atTime(23, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()) }
        assertEquals(day.toEpochDay(), mark.untilDay())
    }

    @Test
    fun `a damaged note counts as nothing deleted and a full disk only costs the next start`() {
        file.parentFile!!.mkdirs()
        file.writeText("not a time")
        assertEquals(0L, EvictionMark(file).untilMs)

        val blocked = EvictionMark(File(folder.newFile("not a folder"), "evicted"))
        blocked.note(5_000L)
        assertEquals(5_000L, blocked.untilMs)
    }
}
