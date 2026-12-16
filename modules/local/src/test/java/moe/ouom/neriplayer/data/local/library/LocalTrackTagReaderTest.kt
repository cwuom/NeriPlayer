package moe.ouom.neriplayer.data.local.library

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalTrackTagReaderTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `file that still exists but cannot be opened is not readable`() {
        val file = temporaryFolder.newFile("song.flac")
        assertTrue(canOpenForReading(file))
        val modifiedAt = file.lastModified()

        file.setReadable(false)
        // root 用户不受权限位限制，这种环境里造不出打不开的文件
        assumeFalse(file.canRead())
        assertTrue(file.exists())
        assertEquals(modifiedAt, file.lastModified())
        assertFalse(canOpenForReading(file))
        assertFalse(canOpenForReading(File(temporaryFolder.root, "missing.flac")))
    }
}
