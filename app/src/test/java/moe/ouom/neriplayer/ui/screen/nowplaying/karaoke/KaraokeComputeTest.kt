package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelInfo
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeNpuIssue
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeNpuState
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
    private val installed = KaraokeNpuState(supported = true, offered = true, install = KaraokeInstallState.Installed, active = true)

    @Test
    fun `the note says what the chosen processor really does now`() {
        val missing = installed.copy(install = KaraokeInstallState.NotInstalled, active = false)

        assertEquals(CoreCommonR.string.karaoke_compute_auto_desc, note(KaraokeCompute.AUTO, installed))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_desc, note(KaraokeCompute.NPU, installed))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_missing, note(KaraokeCompute.AUTO, missing))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_not_offered, note(KaraokeCompute.NPU, missing.copy(offered = false)))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_not_offered, note(KaraokeCompute.AUTO, missing.copy(offered = false)))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_failed, note(KaraokeCompute.NPU, installed.copy(issue = KaraokeNpuIssue.FAILED)))
        assertEquals(CoreCommonR.string.karaoke_compute_npu_memory, note(KaraokeCompute.AUTO, installed.copy(issue = KaraokeNpuIssue.LOW_MEMORY)))
    }

    @Test
    fun `newer npu weights are offered while the installed ones keep running`() {
        val updating = installed.copy(install = KaraokeInstallState.NotInstalled, pendingBytes = 9L)

        assertEquals(CoreCommonR.string.karaoke_compute_npu_desc, note(KaraokeCompute.NPU, updating))
        assertTrue(karaokeOffersNpuDownload(stateOf(KaraokeCompute.NPU, updating)))
    }

    @Test
    fun `choosing the cpu hides everything about the npu`() {
        val broken = installed.copy(install = KaraokeInstallState.NotInstalled, active = false, issue = KaraokeNpuIssue.FAILED)
        val onCpu = stateOf(KaraokeCompute.CPU, broken)

        assertEquals(CoreCommonR.string.karaoke_compute_cpu_desc, karaokeComputeNote(onCpu))
        assertFalse(karaokeNpuIssueShown(onCpu))
        assertFalse(karaokeOffersNpuDownload(onCpu))
        assertTrue(karaokeOffersNpuDownload(stateOf(KaraokeCompute.AUTO, broken)))
    }

    @Test
    fun `choosing the cpu before its files are there says the npu is still used`() {
        assertEquals(CoreCommonR.string.karaoke_compute_cpu_missing, note(KaraokeCompute.CPU, installed))
        assertEquals(CoreCommonR.string.karaoke_compute_cpu_desc, note(KaraokeCompute.CPU, installed.copy(active = false)))
    }

    @Test
    fun `a model that is not installed yet has only one download button`() {
        val missing = stateOf(KaraokeCompute.AUTO, installed.copy(install = KaraokeInstallState.NotInstalled, active = false))

        assertTrue(karaokeOffersNpuDownload(missing))
        assertFalse(karaokeOffersNpuDownload(missing.copy(install = KaraokeInstallState.NotInstalled)))
    }

    @Test
    fun `setup explains an npu failure that left no usable model`() {
        val failed = stateOf(KaraokeCompute.AUTO, installed.copy(active = false, issue = KaraokeNpuIssue.FAILED))

        assertEquals(CoreCommonR.string.karaoke_setup_npu_failed, karaokeSetupText(failed))
        assertEquals(CoreCommonR.string.karaoke_setup_description, karaokeSetupText(stateOf(KaraokeCompute.AUTO, KaraokeNpuState())))
    }

    @Test
    fun `setup lets the cpu be chosen before anything is installed`() {
        val missing = stateOf(KaraokeCompute.AUTO, installed.copy(install = KaraokeInstallState.NotInstalled, active = false))
            .copy(install = KaraokeInstallState.Failed(KaraokeInstallFailure.CORRUPTED))

        assertTrue(karaokeSetupOffersCompute(missing))
        assertTrue(karaokeSetupOffersCompute(missing.copy(settings = KaraokeSettings(compute = KaraokeCompute.CPU))))
        assertFalse(karaokeSetupOffersCompute(missing.copy(install = KaraokeInstallState.Importing)))
        assertFalse(karaokeSetupOffersCompute(missing.copy(npu = missing.npu.copy(offered = false))))
        // NPU 出过错时下载的已经是 CPU 版
        assertFalse(karaokeSetupOffersCompute(missing.copy(npu = missing.npu.copy(issue = KaraokeNpuIssue.FAILED))))
    }

    @Test
    fun `setup offers the npu again after choosing the cpu when only the npu files are there`() {
        val failed = stateOf(KaraokeCompute.CPU, installed.copy(active = false, issue = KaraokeNpuIssue.FAILED))
        val model = KaraokeModelInfo("m", KaraokeModelTier.STANDARD, sizeBytes = 7L, installed = true, gigaMacsPerSecond = 4.6f)

        assertTrue(karaokeSetupOffersNpuRetry(failed.copy(models = listOf(model))))
        assertEquals(CoreCommonR.string.karaoke_setup_npu_failed, karaokeSetupText(failed.copy(models = listOf(model))))
        assertFalse(karaokeSetupOffersNpuRetry(failed.copy(models = listOf(model.copy(installed = false)))))
        assertFalse(karaokeSetupOffersNpuRetry(stateOf(KaraokeCompute.CPU, installed).copy(models = listOf(model))))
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

    private fun note(compute: KaraokeCompute, npu: KaraokeNpuState) = karaokeComputeNote(stateOf(compute, npu))

    private fun stateOf(compute: KaraokeCompute, npu: KaraokeNpuState) =
        KaraokeUiState(settings = KaraokeSettings(compute = compute), install = KaraokeInstallState.Installed, npu = npu)
}
