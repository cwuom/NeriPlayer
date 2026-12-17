package moe.ouom.neriplayer.core.player.karaoke

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDownloader
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeImportSource
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstaller
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRuntimeCatalog
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerCondition
import moe.ouom.neriplayer.core.player.karaoke.device.adviseKaraoke
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokeStreamProgress
import moe.ouom.neriplayer.core.player.karaoke.engine.MixGains
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeEngineStatus
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeMixPreset
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeRuntimeStats
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettings
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettingsCodec
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch

@OptIn(ExperimentalCoroutinesApi::class)
class KaraokeControllerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val port = FakePort()
    private val power = MutableStateFlow(KaraokePowerCondition())
    private val stored = MutableStateFlow("")
    private val saved = ArrayList<String>()
    private val enabledChanges = ArrayList<Boolean>()
    private var pcmRefreshes = 0
    private lateinit var root: File

    @Before
    fun setUp() {
        root = folder.newFolder("karaoke")
    }

    @Test
    fun `karaoke cannot be turned on before a model is installed`() = controllerTest { controller ->
        assertFalse(controller.setEnabled(true))
        assertFalse(controller.state.value.enabled)
        assertFalse(controller.state.value.ready)
        assertEquals(KaraokeInstallState.NotInstalled, controller.state.value.install)
        assertTrue(enabledChanges.isEmpty())
    }

    @Test
    fun `turning karaoke on publishes the model and levels to the player`() = controllerTest(installed = true) { controller ->
        assertTrue(controller.state.value.ready)

        assertTrue(controller.setEnabled(true))

        assertTrue(port.last.wanted)
        assertEquals(MixGains(vocal = 0f, accompaniment = 1f), port.last.gains)
        assertEquals("m", port.last.model?.id)
        assertNull(port.last.blocker)
        assertEquals(listOf(true), enabledChanges)
        assertEquals(1, pcmRefreshes)
        assertTrue(controller.setEnabled(true))
        assertEquals(1, pcmRefreshes)
    }

    @Test
    fun `levels apply at once and are stored after a pause`() = controllerTest(installed = true) { controller ->
        controller.updateSettings { it.copy(vocalLevel = 0.2f) }
        controller.updateSettings(KaraokeMixPreset.GUIDE_VOCAL::applyTo)

        assertEquals(0.3f, port.last.gains.vocal, 0f)
        assertTrue(saved.isEmpty())
        advanceTimeBy(1_000)

        assertEquals(1, saved.size)
        assertEquals(0.3f, KaraokeSettingsCodec.decode(saved.single()).vocalLevel, 0f)
    }

    @Test
    fun `settings restored from a backup replace the current ones`() = controllerTest(installed = true) { controller ->
        stored.value = KaraokeSettingsCodec.encode(KaraokeSettings(vocalLevel = 0.5f, accompanimentLevel = 0.75f))
        runCurrent()

        assertEquals(0.5f, controller.state.value.settings.vocalLevel, 0f)
        assertEquals(MixGains(0.5f, 0.75f), port.last.gains)
    }

    @Test
    fun `overheating pauses separation until the device has cooled down`() = controllerTest(installed = true) { controller ->
        controller.setEnabled(true)

        power.value = KaraokePowerCondition(thermalStatus = 3)
        runCurrent()
        assertEquals(KaraokeBlocker.THERMAL, port.last.blocker)
        power.value = KaraokePowerCondition(thermalStatus = 2)
        runCurrent()
        assertEquals(KaraokeBlocker.THERMAL, port.last.blocker)
        power.value = KaraokePowerCondition(thermalStatus = 1)
        runCurrent()

        assertNull(port.last.blocker)
        assertTrue(controller.state.value.enabled)
    }

    @Test
    fun `a load failure is shown and cleared when karaoke is turned on again`() = controllerTest(installed = true) { controller ->
        controller.setEnabled(true)
        port.onLoadFailure("m")
        runCurrent()
        assertEquals(KaraokeBlocker.LOAD_FAILED, port.last.blocker)

        controller.setEnabled(false)
        controller.setEnabled(true)

        assertNull(port.last.blocker)
        assertTrue(port.retries > 0)
    }

    @Test
    fun `a late failure of another model does not block the current one`() = controllerTest(installed = true) { controller ->
        controller.setEnabled(true)

        port.onLoadFailure("replaced")
        runCurrent()

        assertNull(port.last.blocker)
        assertEquals("m", port.last.model?.id)
    }

    @Test
    fun `importing the first model shows progress and then turns karaoke on`() = controllerTest { controller ->
        val bytes = byteArrayOf(1, 2, 3)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val manifest = manifestJson(hash, bytes.size)
        val mayRead = CountDownLatch(1)
        writeFakeRuntime()

        controller.importFiles(
            listOf(manifest.toByteArray(), bytes).map { content ->
                KaraokeImportSource {
                    mayRead.await()
                    content.inputStream()
                }
            }
        )
        controller.state.first { it.install == KaraokeInstallState.Importing }
        mayRead.countDown()
        controller.state.first { !it.install.busy }

        assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
        assertTrue(controller.state.value.enabled)
    }

    @Test
    fun `a file that is not a model leaves karaoke off with a reason`() = controllerTest { controller ->
        controller.importFiles(listOf(KaraokeImportSource { "hello".byteInputStream() }))
        controller.state.first { !it.install.busy }

        assertEquals(
            KaraokeInstallState.Failed(KaraokeInstallFailure.UNRECOGNIZED_FILE),
            controller.state.value.install
        )
        assertFalse(controller.state.value.enabled)
    }

    @Test
    fun `deleting the model in use turns karaoke off`() = controllerTest(installed = true) { controller ->
        controller.setEnabled(true)

        controller.deleteModel("m")
        runCurrent()

        assertFalse(controller.state.value.enabled)
        assertFalse(controller.state.value.ready)
        assertNull(port.last.model)
        assertEquals(listOf(true, false), enabledChanges)
    }

    @Test
    fun `status explains what the player is doing`() {
        val snapshot = KaraokeRuntimeSnapshot(
            enabled = true,
            gains = MixGains(0f, 1f),
            model = KaraokeModelSpec("m", File("m"), KaraokeStftLayout(), File("r"))
        )
        val wet = KaraokeStreamProgress(bufferedVocalFrames = 10, wet = true, holding = false, starved = false)
        val dry = wet.copy(wet = false, starved = true)

        assertEquals(KaraokeEngineStatus.OFF, status(KaraokeRuntimeSnapshot(), wet))
        assertEquals(KaraokeEngineStatus.ACTIVE, status(snapshot, wet))
        assertEquals(KaraokeEngineStatus.ACTIVE, status(snapshot, null))
        assertEquals(KaraokeEngineStatus.PREPARING, status(snapshot, dry))
        assertEquals(KaraokeEngineStatus.CATCHING_UP, status(snapshot, dry, wetSeen = true))
        assertEquals(
            KaraokeEngineStatus.BLOCKED to KaraokeBlocker.UNSUPPORTED_FORMAT,
            karaokeStatusOf(snapshot, formatSupported = false, progress = null, wetSeen = false)
        )
    }

    private fun status(snapshot: KaraokeRuntimeSnapshot, progress: KaraokeStreamProgress?, wetSeen: Boolean = false) =
        karaokeStatusOf(snapshot, formatSupported = true, progress = progress, wetSeen = wetSeen).first

    private fun controllerTest(installed: Boolean = false, body: suspend TestScope.(KaraokeController) -> Unit) =
        runTest(UnconfinedTestDispatcher()) {
            if (installed) installFakeModel()
            val controller = KaraokeController(
                KaraokeEnvironment(
                    scope = backgroundScope,
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    runtime = port,
                    runtimeStats = MutableStateFlow(KaraokeRuntimeStats()),
                    installer = KaraokeInstaller(KaraokeAssetStore(root), KaraokeDownloader(OkHttpClient()), ABI),
                    advice = adviseKaraoke(KaraokeDeviceProfile(List(8) { 2_800_000 }, 8, 8_000, "test", ABI)),
                    powerCondition = power,
                    storedSettings = stored,
                    saveSettings = { saved += it },
                    onEnabledChanged = { enabledChanges += it },
                    onPcmDemandChanged = { pcmRefreshes++ }
                )
            )
            controller.start()
            runCurrent()
            body(controller)
        }

    // 总控只看文件是否齐全，内容的校验在安装和载入时进行
    private fun installFakeModel() {
        File(root, "models").mkdirs()
        writeFakeRuntime()
        val hash = "ab".repeat(32)
        File(root, "models/${hash.take(12)}-m.pte").writeBytes(ByteArray(5))
        File(root, "manifest.json").writeText(manifestJson(hash, size = 5))
    }

    private fun writeFakeRuntime() {
        val runtime = File(root, "runtime/${KaraokeRuntimeCatalog.RUNTIME_ID}/$ABI").apply { mkdirs() }
        checkNotNull(KaraokeRuntimeCatalog.librariesFor(ABI)).forEach { File(runtime, it.fileName).writeText("x") }
    }

    private fun manifestJson(hash: String, size: Int): String =
        """{"schema":1,"runtime":{"id":"${KaraokeRuntimeCatalog.RUNTIME_ID}","packages":{}},""" +
            """"models":[{"id":"m","tier":"standard","file":"m.pte","size":$size,"sha256":"$hash"}]}"""

    private class FakePort : KaraokeRuntimePort {
        var last = KaraokeRuntimeSnapshot()
        var retries = 0
        var onLoadFailure: (String) -> Unit = {}

        override fun publish(snapshot: KaraokeRuntimeSnapshot) {
            last = snapshot
        }

        override fun retryLoading() {
            retries++
        }

        override fun setCallbacks(onWindowMeasured: (Double, Double) -> Unit, onLoadFailure: (String) -> Unit) {
            this.onLoadFailure = onLoadFailure
        }
    }

    private companion object {
        const val ABI = "arm64-v8a"
    }
}
