package moe.ouom.neriplayer

import moe.ouom.neriplayer.util.format.formatDurationSec
import moe.ouom.neriplayer.common.format.formatFileSize
import org.junit.Assert.assertEquals
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun `formatFileSize chooses appropriate suffix`() {
        assertEquals("512 B", formatFileSize(512))
        assertEquals("1.0 KB", formatFileSize(1_024))
        assertEquals("2.0 MB", formatFileSize(2_097_152))
    }

    @Test
    fun `formatDurationSec adds hours when necessary`() {
        assertEquals("00:00", formatDurationSec(0))
        assertEquals("03:25", formatDurationSec(205))
        assertEquals("1:05:07", formatDurationSec(3_907))
    }
}
