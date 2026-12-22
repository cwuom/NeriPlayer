package moe.ouom.neriplayer.core.player.karaoke

import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeNpuIssue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KaraokeNpuChoiceTest {
    private val downloading = KaraokeInstallState.Downloading(KaraokeDownloadStage.MODEL, 5, 10)

    @Test
    fun `a refresh keeps a download that is still running and shows the result once it has ended`() {
        val status = KaraokeNpuStatus(install = downloading)

        val files = KaraokeInstalledFiles(npuIds = setOf("m"))
        assertEquals(downloading, status.refreshed(files, "m", keepRunning = true).install)
        assertEquals(KaraokeInstallState.Installed, status.refreshed(files, "m", keepRunning = false).install)
        assertEquals(KaraokeInstallState.NotInstalled, downloading.refreshed(installed = false, keepRunning = false))
    }

    @Test
    fun `newer npu weights can be downloaded while the old ones keep running`() {
        val files = KaraokeInstalledFiles(npuIds = setOf("m"), npuPendingBytes = 9L)
        val status = KaraokeNpuStatus(install = KaraokeInstallState.Installed).refreshed(files, "m", keepRunning = false)

        assertEquals(KaraokeInstallState.NotInstalled, status.install)
        assertTrue(status.runs("m", KaraokeCompute.NPU, cpuIds = emptySet()))
    }

    @Test
    fun `a model with only its npu files runs on the npu until the cpu ones are there`() {
        val status = KaraokeNpuStatus(installedIds = setOf("m"))

        assertTrue(status.runs("m", KaraokeCompute.CPU, cpuIds = emptySet()))
        assertFalse(status.covers("m", KaraokeCompute.CPU, cpuIds = emptySet()))
        assertTrue(status.covers("m", KaraokeCompute.AUTO, cpuIds = emptySet()))
        assertFalse(status.runs("m", KaraokeCompute.CPU, cpuIds = setOf("m")))
    }

    @Test
    fun `after an npu failure only models with their cpu files are usable`() {
        val status = KaraokeNpuStatus(installedIds = setOf("m"), issue = KaraokeNpuIssue.FAILED)

        assertEquals(setOf("p"), status.usableIds(cpuIds = setOf("p")))
        assertFalse(status.covers("m", KaraokeCompute.NPU, cpuIds = setOf("p")))
        assertFalse(status.prefersNpu(KaraokeCompute.AUTO, available = true))
    }

    @Test
    fun `the npu version is fetched first unless the cpu was chosen or there is none`() {
        val status = KaraokeNpuStatus()

        assertTrue(status.prefersNpu(KaraokeCompute.AUTO, available = true))
        assertFalse(status.prefersNpu(KaraokeCompute.CPU, available = true))
        assertFalse(status.prefersNpu(KaraokeCompute.NPU, available = false))
    }
}
