package moe.ouom.neriplayer.core.player.lyrics.align

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LyricChoicesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val recalibrated by lazy { File(folder.root, "recalibrated") }
    private val kept by lazy { File(folder.root, "kept") }

    private fun choices() = LyricChoices(MarkedLyrics(recalibrated), MarkedLyrics(kept))

    private fun calibration(always: Boolean) = runBlocking { choices().calibrationOf("a", flowOf(always)).first() }

    @Test
    fun `each choice wins over the switch after a restart`() {
        assertEquals(LyricCalibration.SHIFT_FIRST, calibration(always = true))
        assertEquals(LyricCalibration.NONE, calibration(always = false))

        choices().recalibrate("a")
        assertEquals(LyricCalibration.ALL_WORDS, calibration(always = false))
        choices().keepOriginal("a")
        assertEquals(LyricCalibration.NONE, calibration(always = true))
        choices().recalibrate("a")
        assertEquals(LyricCalibration.ALL_WORDS, calibration(always = true))
    }

    @Test
    fun `stopping half way leaves the earlier or the new choice, never none`() {
        choices().recalibrate("a")
        // 换回原来的：记下了新的，旧的还没去掉
        MarkedLyrics(kept).add("a")
        assertEquals(LyricCalibration.ALL_WORDS, calibration(always = true))
    }
}
