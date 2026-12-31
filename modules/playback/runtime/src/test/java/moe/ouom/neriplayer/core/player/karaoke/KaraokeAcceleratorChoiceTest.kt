package moe.ouom.neriplayer.core.player.karaoke

import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator.GPU
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator.NPU
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAcceleratorIssue
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KaraokeAcceleratorChoiceTest {
    private val downloading = KaraokeInstallState.Downloading(KaraokeDownloadStage.MODEL, 5, 10)

    @Test
    fun `a refresh keeps a download that is still running and shows the result once it has ended`() {
        val status = KaraokeAcceleratorStatus(install = downloading)

        val files = KaraokeAcceleratorFiles(installedIds = setOf("m"))
        assertEquals(downloading, status.refreshed(files, "m", keepRunning = true).install)
        assertEquals(KaraokeInstallState.Installed, status.refreshed(files, "m", keepRunning = false).install)
        assertEquals(KaraokeInstallState.NotInstalled, downloading.refreshed(installed = false, keepRunning = false))
    }

    @Test
    fun `newer npu weights can be downloaded while the old ones keep running`() {
        val files = KaraokeAcceleratorFiles(installedIds = setOf("m"), pendingBytes = 9L)
        val status = KaraokeAcceleratorStatus(install = KaraokeInstallState.Installed).refreshed(files, "m", keepRunning = false)

        assertEquals(KaraokeInstallState.NotInstalled, status.install)
        assertTrue(status.runs("m", KaraokeCompute.NPU, cpuIds = emptySet()))
    }

    @Test
    fun `a model with only its npu files runs on the npu until the cpu ones are there`() {
        val status = KaraokeAcceleratorStatus(installedIds = setOf("m"))

        assertTrue(status.runs("m", KaraokeCompute.CPU, cpuIds = emptySet()))
        assertFalse(status.covers("m", KaraokeCompute.CPU, cpuIds = emptySet()))
        assertTrue(status.covers("m", KaraokeCompute.AUTO, cpuIds = emptySet()))
        assertFalse(status.runs("m", KaraokeCompute.CPU, cpuIds = setOf("m")))
    }

    @Test
    fun `after an npu failure only models with their cpu files are usable`() {
        val status = KaraokeAcceleratorStatus(installedIds = setOf("m"), issue = KaraokeAcceleratorIssue.FAILED)

        assertEquals(setOf("p"), status.usableIds(KaraokeCompute.AUTO, cpuIds = setOf("p")))
        assertFalse(status.covers("m", KaraokeCompute.NPU, cpuIds = setOf("p")))
        assertFalse(status.isPreferred(KaraokeCompute.AUTO, available = true))
    }

    @Test
    fun `the npu version is fetched first unless the cpu was chosen or there is none`() {
        val status = KaraokeAcceleratorStatus()

        assertTrue(status.isPreferred(KaraokeCompute.AUTO, available = true))
        assertFalse(status.isPreferred(KaraokeCompute.CPU, available = true))
        assertFalse(status.isPreferred(KaraokeCompute.NPU, available = false))
    }

    @Test
    fun `the gpu is used only when it was chosen`() {
        val status = KaraokeAcceleratorStatus(GPU, installedIds = setOf("m"))

        assertTrue(status.runs("m", KaraokeCompute.GPU, cpuIds = setOf("m")))
        assertFalse(status.runs("m", KaraokeCompute.AUTO, cpuIds = setOf("m")))
        assertFalse(status.isPreferred(KaraokeCompute.AUTO, available = true))
        assertTrue(status.isPreferred(KaraokeCompute.GPU, available = true))
        // 没有 CPU 版也不会悄悄用它
        for (compute in listOf(KaraokeCompute.AUTO, KaraokeCompute.CPU)) {
            assertFalse(status.runs("m", compute, cpuIds = emptySet()))
            assertFalse(status.covers("m", compute, cpuIds = emptySet()))
            assertEquals(emptySet<String>(), status.usableIds(compute, cpuIds = emptySet()))
        }
        assertEquals(setOf("m"), status.usableIds(KaraokeCompute.GPU, cpuIds = emptySet()))
    }

    @Test
    fun `an npu that is still on trial is used only when it was chosen`() {
        val status = KaraokeAcceleratorStatus(NPU, automatic = false, installedIds = setOf("m"))

        assertTrue(status.runs("m", KaraokeCompute.NPU, cpuIds = setOf("m")))
        assertTrue(status.isPreferred(KaraokeCompute.NPU, available = true))
        for (compute in listOf(KaraokeCompute.AUTO, KaraokeCompute.CPU)) {
            assertFalse(status.runs("m", compute, cpuIds = emptySet()))
            assertFalse(status.isPreferred(compute, available = true))
            assertEquals(emptySet<String>(), status.usableIds(compute, cpuIds = emptySet()))
        }
    }

    @Test
    fun `the choices and the accelerator they mean follow what the phone has`() {
        val both = setOf(NPU, GPU)

        assertEquals(KaraokeCompute.entries, computeChoicesFor(both))
        assertEquals(listOf(KaraokeCompute.AUTO, KaraokeCompute.GPU, KaraokeCompute.CPU), computeChoicesFor(setOf(GPU)))
        assertTrue(computeChoicesFor(emptySet()).isEmpty())
        assertEquals(NPU, KaraokeCompute.AUTO.accelerator(both))
        assertEquals(GPU, KaraokeCompute.GPU.accelerator(both))
        assertEquals(GPU, KaraokeCompute.AUTO.accelerator(setOf(GPU)))
    }

    @Test
    fun `a choice restored from another phone counts as automatic when this one cannot do it`() {
        assertEquals(KaraokeCompute.AUTO, KaraokeCompute.GPU.on(setOf(NPU)))
        assertEquals(KaraokeCompute.AUTO, KaraokeCompute.NPU.on(setOf(GPU)))
        for (compute in KaraokeCompute.entries) assertEquals(compute, compute.on(setOf(NPU, GPU)))
        assertEquals(KaraokeCompute.CPU, KaraokeCompute.CPU.on(setOf(GPU)))
    }
}
