package moe.ouom.neriplayer.common.logging

import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogClearBoundaryTest {
    @get:Rule val temporary = TemporaryFolder()

    private var now = at("2026-12-16 10:00:00.000")
    private val boundary = LogClearBoundary { now }

    @Test fun `only lines older than the last clear are covered`() {
        assertFalse(boundary.covers(line("2026-12-16 09:59:59.999")))

        assertTrue(boundary.mark(marker()))

        assertTrue(boundary.covers(line("2026-12-16 09:59:59.999")))
        assertFalse(boundary.covers(line("2026-12-16 10:00:00.000")))
        assertFalse(boundary.covers("--------- beginning of main"))
    }

    @Test fun `a new process restores the boundary and ignores a damaged marker`() {
        boundary.mark(marker())
        val restored = LogClearBoundary { now }.apply { restore(marker()) }
        assertTrue(restored.covers(line("2026-12-16 09:00:00.000")))

        marker().writeText("not a time")
        val damaged = LogClearBoundary { now }.apply { restore(marker()) }
        assertFalse(damaged.covers(line("2026-12-16 09:00:00.000")))
    }

    @Test fun `a marker that could not be saved is reported and never replaced by an older one`() {
        val unwritable = File(temporary.newFile("not-a-directory"), "marker")
        marker().writeText("2026-12-01 00:00:00.000")

        assertFalse(boundary.mark(unwritable))
        boundary.restore(marker())

        assertTrue(boundary.covers(line("2026-12-16 09:00:00.000")))
    }

    @Test fun `moving the clock back keeps new lines and still drops the cleared ones`() {
        now = at("2027-06-01 12:00:00.000")
        boundary.mark(marker())
        now = at("2026-12-16 10:00:00.000")

        assertTrue(boundary.covers(line("2027-06-01 11:00:00.000")))
        assertFalse(boundary.covers(line("2026-12-16 09:59:59.000")))
    }

    private fun marker() = File(temporary.root, "marker")

    private fun line(timestamp: String) = "$timestamp  1  2 I Tag: message"

    private fun at(timestamp: String): Long =
        checkNotNull(SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).parse(timestamp)).time
}
