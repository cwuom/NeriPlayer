package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator.GPU
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAcceleratorIssue
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAcceleratorState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelInfo
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeRuntimeStats
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettings
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.common.R as CoreCommonR

class KaraokeComputeTest {
    private val installed = KaraokeAcceleratorState(offered = true, install = KaraokeInstallState.Installed, active = true)

    @Test
    fun `the note says what the chosen processor really does now`() {
        val missing = installed.copy(install = KaraokeInstallState.NotInstalled, active = false)

        assertEquals(CoreCommonR.string.karaoke_compute_auto_desc, note(KaraokeCompute.AUTO, installed))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_desc, note(KaraokeCompute.NPU, installed))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_missing, note(KaraokeCompute.AUTO, missing))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_not_offered, note(KaraokeCompute.NPU, missing.copy(offered = false)))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_not_offered, note(KaraokeCompute.AUTO, missing.copy(offered = false)))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_failed, note(KaraokeCompute.NPU, installed.copy(issue = KaraokeAcceleratorIssue.FAILED)))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_memory, note(KaraokeCompute.AUTO, installed.copy(issue = KaraokeAcceleratorIssue.LOW_MEMORY)))
    }

    @Test
    fun `newer npu weights are offered while the installed ones keep running`() {
        val updating = installed.copy(install = KaraokeInstallState.NotInstalled, pendingBytes = 9L)

        assertEquals(CoreCommonR.string.karaoke_compute_npu_desc, note(KaraokeCompute.NPU, updating))
        assertTrue(karaokeOffersAcceleratorDownload(stateOf(KaraokeCompute.NPU, updating)))
    }

    @Test
    fun `choosing the cpu hides everything about the npu`() {
        val broken = installed.copy(install = KaraokeInstallState.NotInstalled, active = false, issue = KaraokeAcceleratorIssue.FAILED)
        val onCpu = stateOf(KaraokeCompute.CPU, broken)

        assertEquals(CoreCommonR.string.karaoke_compute_cpu_desc, karaokeComputeNote(onCpu))
        assertFalse(karaokeAcceleratorIssueShown(onCpu))
        assertFalse(karaokeOffersAcceleratorDownload(onCpu))
        assertTrue(karaokeOffersAcceleratorDownload(stateOf(KaraokeCompute.AUTO, broken)))
    }

    @Test
    fun `choosing the cpu before its files are there says the npu is still used`() {
        assertEquals(CoreCommonR.string.karaoke_compute_cpu_missing, note(KaraokeCompute.CPU, installed))
        assertEquals(CoreCommonR.string.karaoke_compute_cpu_desc, note(KaraokeCompute.CPU, installed.copy(active = false)))
    }

    @Test
    fun `a model that is not installed yet has only one download button`() {
        val missing = stateOf(KaraokeCompute.AUTO, installed.copy(install = KaraokeInstallState.NotInstalled, active = false))

        assertTrue(karaokeOffersAcceleratorDownload(missing))
        assertFalse(karaokeOffersAcceleratorDownload(missing.copy(install = KaraokeInstallState.NotInstalled)))
    }

    @Test
    fun `setup explains an npu failure that left no usable model`() {
        val failed = stateOf(KaraokeCompute.AUTO, installed.copy(active = false, issue = KaraokeAcceleratorIssue.FAILED))

        assertEquals(CoreCommonR.string.karaoke_setup_npu_failed, karaokeSetupText(failed))
        assertEquals(CoreCommonR.string.karaoke_setup_description, karaokeSetupText(stateOf(KaraokeCompute.AUTO, KaraokeAcceleratorState())))
    }

    @Test
    fun `setup lets the cpu be chosen before anything is installed`() {
        val missing = stateOf(KaraokeCompute.AUTO, installed.copy(install = KaraokeInstallState.NotInstalled, active = false))
            .copy(install = KaraokeInstallState.Failed(KaraokeInstallFailure.CORRUPTED))

        assertTrue(karaokeSetupOffersCompute(missing))
        assertTrue(karaokeSetupOffersCompute(missing.copy(settings = KaraokeSettings(compute = KaraokeCompute.CPU))))
        assertFalse(karaokeSetupOffersCompute(missing.copy(install = KaraokeInstallState.Importing)))
        assertFalse(karaokeSetupOffersCompute(missing.copy(accelerated = missing.accelerated.copy(offered = false))))
        // NPU 出过错时下载的已经是 CPU 版；还有 GPU 可以选时，要能换过去
        val failed = missing.copy(accelerated = missing.accelerated.copy(issue = KaraokeAcceleratorIssue.FAILED))
        assertFalse(karaokeSetupOffersCompute(failed.copy(computeChoices = KaraokeCompute.entries - KaraokeCompute.GPU)))
        assertTrue(karaokeSetupOffersCompute(failed))
    }

    @Test
    fun `setup offers the npu again after choosing the cpu when only the npu files are there`() {
        val failed = stateOf(KaraokeCompute.CPU, installed.copy(active = false, issue = KaraokeAcceleratorIssue.FAILED))
        val model = KaraokeModelInfo("m", KaraokeModelTier.STANDARD, sizeBytes = 7L, installed = true, gigaMacsPerSecond = 4.6f)

        assertTrue(karaokeSetupOffersRetry(failed.copy(models = listOf(model))))
        assertEquals(CoreCommonR.string.karaoke_setup_npu_failed, karaokeSetupText(failed.copy(models = listOf(model))))
        assertFalse(karaokeSetupOffersRetry(failed.copy(models = listOf(model.copy(installed = false)))))
        assertFalse(karaokeSetupOffersRetry(stateOf(KaraokeCompute.CPU, installed).copy(models = listOf(model))))
    }

    @Test
    fun `cpu use is averaged over recent samples`() {
        val usage = AppCpuUsage(processors = 8)

        assertNull(usage.add(wallMs = 0L, cpuMs = 500L))
        assertEquals(5, usage.add(wallMs = 2_000L, cpuMs = 1_300L))
        // 很久以前的读数不再参与
        var latest: Int? = null
        for (second in 4L..40L step 2L) latest = usage.add(second * 1_000L, 1_300L)
        assertEquals(0, latest)
    }

    @Test
    fun `the busy share follows the measured speed`() {
        assertEquals(0, KaraokeRuntimeStats().busyPercent)
        assertEquals(6, KaraokeRuntimeStats(speedFactor = 16f).busyPercent)
        assertEquals(100, KaraokeRuntimeStats(speedFactor = 0.5f).busyPercent)
    }

    @Test
    fun `on a phone with only a gpu the automatic choice says that the cpu is used`() {
        val choices = listOf(KaraokeCompute.AUTO, KaraokeCompute.GPU, KaraokeCompute.CPU)
        val missing = installed.copy(accelerator = GPU, install = KaraokeInstallState.NotInstalled, active = false)
        fun on(compute: KaraokeCompute) = stateOf(compute, missing).copy(computeChoices = choices)

        assertEquals(CoreCommonR.string.karaoke_compute_auto_cpu_desc, karaokeComputeNote(on(KaraokeCompute.AUTO)))
        assertEquals(CoreCommonR.string.karaoke_compute_cpu_plain_desc, karaokeComputeNote(on(KaraokeCompute.CPU)))
        assertFalse(karaokeOffersAcceleratorDownload(on(KaraokeCompute.AUTO)))
        assertEquals(CoreCommonR.string.karaoke_compute_gpu_missing, karaokeComputeNote(on(KaraokeCompute.GPU)))
        assertTrue(karaokeOffersAcceleratorDownload(on(KaraokeCompute.GPU)))
    }

    @Test
    fun `an ai chip that was never tried on such a phone is only used when chosen`() {
        val choices = listOf(KaraokeCompute.AUTO, KaraokeCompute.NPU, KaraokeCompute.CPU)
        val missing = installed.copy(trial = true, install = KaraokeInstallState.NotInstalled, active = false)
        fun on(compute: KaraokeCompute, state: KaraokeAcceleratorState = missing) = stateOf(compute, state).copy(computeChoices = choices)

        assertEquals(CoreCommonR.string.karaoke_compute_auto_trial_npu_desc, karaokeComputeNote(on(KaraokeCompute.AUTO)))
        assertFalse(karaokeOffersAcceleratorDownload(on(KaraokeCompute.AUTO)))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_missing, karaokeComputeNote(on(KaraokeCompute.NPU)))
        assertTrue(karaokeOffersAcceleratorDownload(on(KaraokeCompute.NPU)))
        assertEquals(CoreCommonR.string.karaoke_compute_trial_npu_desc, karaokeComputeNote(on(KaraokeCompute.NPU, installed.copy(trial = true))))
    }

    @Test
    fun `problems of the gpu are explained with its own name`() {
        val gpu = installed.copy(accelerator = GPU)

        assertEquals(CoreCommonR.string.karaoke_compute_gpu_desc, note(KaraokeCompute.GPU, gpu))
        assertEquals(CoreCommonR.string.karaoke_compute_gpu_failed, note(KaraokeCompute.GPU, gpu.copy(issue = KaraokeAcceleratorIssue.FAILED)))
        assertEquals(CoreCommonR.string.karaoke_compute_gpu_memory, note(KaraokeCompute.GPU, gpu.copy(issue = KaraokeAcceleratorIssue.LOW_MEMORY)))
    }

    private fun note(compute: KaraokeCompute, accelerated: KaraokeAcceleratorState) = karaokeComputeNote(stateOf(compute, accelerated))

    private fun stateOf(compute: KaraokeCompute, accelerated: KaraokeAcceleratorState) = KaraokeUiState(
        settings = KaraokeSettings(compute = compute),
        install = KaraokeInstallState.Installed,
        computeChoices = KaraokeCompute.entries,
        accelerated = accelerated
    )
}
