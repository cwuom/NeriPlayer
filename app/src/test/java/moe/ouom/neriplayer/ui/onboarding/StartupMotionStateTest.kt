package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupMotionStateTest {
    private val device = StartupDeviceSpec(
        displayName = "Pixel Test",
        modelCode = "PX-T",
        socLabel = "Tensor G4",
        socClass = StartupSocClass.Flagship,
        sdkInt = 35,
        ramGb = 12,
        cpuCores = 8,
        maxRefreshRate = 120,
        lowRamDevice = false,
        powerSaveMode = false,
        dimensityDevice = false,
        dimensityBlurCompatibility = false
    )
    private val recommended = recommendStartupMotion(device).preset
    private val other = StartupMotionPreset.entries.first {
        startupMotionConfigFor(it, device) != startupMotionConfigFor(recommended, device)
    }
    private val stored = mutableStateOf(startupMotionConfigFor(other, device))
    private val written = mutableListOf<StartupMotionConfig>()

    @Test
    fun `it shows the recommendation and writes it only when the step is left`() = runTest {
        val motion = motion()

        assertEquals(recommended, motion.preset)
        assertEquals(startupMotionConfigFor(recommended, device), motion.shown)
        runCurrent()
        assertEquals(emptyList<StartupMotionConfig>(), written)

        motion.confirm()
        runCurrent()

        assertEquals(listOf(startupMotionConfigFor(recommended, device)), written)
    }

    @Test
    fun `a choice shows at once and is not written again when the step is left`() = runTest {
        val motion = motion()
        motion.choose(other)
        assertEquals(startupMotionConfigFor(other, device), motion.shown)

        motion.confirm()
        runCurrent()

        assertEquals(listOf(startupMotionConfigFor(other, device)), written)
    }

    @Test
    fun `a single switch away from a preset is no longer that preset`() = runTest {
        val motion = motion()
        val config = startupMotionConfigFor(recommended, device)

        motion.apply(config.copy(preferHighRefreshRate = !config.preferHighRefreshRate))

        assertNull(motion.preset)
    }

    @Test
    fun `a change that could not be saved falls back to what is stored`() = runTest {
        val motion = motion { throw IOException("disk full") }
        motion.choose(recommended)
        runCurrent()

        assertEquals(stored.value, motion.shown)
    }

    @Test
    fun `choosing what is already in use does not hide a later change in the settings`() = runTest {
        val motion = motion()
        backgroundScope.launch { motion.followStored() }
        runCurrent()

        motion.choose(other)
        settle()
        val changed = stored.value.copy(enhancedAdvancedBlur = !stored.value.enhancedAdvancedBlur)
        stored.value = changed
        settle()

        assertEquals(changed, motion.shown)
    }

    private fun TestScope.settle() {
        Snapshot.sendApplyNotifications()
        runCurrent()
    }

    private fun TestScope.motion(write: suspend (StartupMotionConfig) -> Unit = { written += it }) = StartupMotionState(
        device = device,
        scope = this,
        progress = StartupMotionProgress(mutableStateOf(false), mutableStateOf(null), mutableStateOf(false)),
        storedConfig = stored,
        write = write
    )
}
