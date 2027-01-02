package moe.ouom.neriplayer.core.player.karaoke

import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import moe.ouom.neriplayer.core.player.assets.BackgroundDownload
import moe.ouom.neriplayer.core.player.assets.ModelDownload
import moe.ouom.neriplayer.core.player.assets.ModelDownloadRequest
import moe.ouom.neriplayer.core.player.assets.RecordingDownloadWork
import moe.ouom.neriplayer.core.player.karaoke.assets.KARAOKE_MANIFEST_NAME
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAcceleratorGuard
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAcceleratorRuntime
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDownloader
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDimensityCatalog
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeGpuCatalog
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeImportSource
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstaller
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNpuCatalog
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRemoteFile
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRuntimeCatalog
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerCondition
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokeStreamProgress
import moe.ouom.neriplayer.core.player.karaoke.engine.MixGains
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator.GPU
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator.NPU
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAcceleratorIssue
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeEngineStatus
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeFallback
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeMixPreset
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokePerformanceMode
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeRuntimeStats
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettings
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeSettingsCodec
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val SAVE_WAIT_MS = 5_000L

@OptIn(ExperimentalCoroutinesApi::class)
class KaraokeControllerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val port = FakePort()
    private val work = RecordingDownloadWork()
    private val power = MutableStateFlow(KaraokePowerCondition())

    /** 开启时会同步读一次当前温度 */
    private var whenEnabled: () -> Unit = {}
    private val stored = MutableStateFlow("")

    /** 不为空时代替 [stored] */
    private var storedSettings: Flow<String>? = null
    private val saved = MutableStateFlow<List<String>>(emptyList())
    private val enabledChanges = ArrayList<Boolean>()
    private var pcmRefreshes = 0
    private lateinit var root: File

    /** 这台设备能用的加速处理器 */
    private var accelerators: List<KaraokeAcceleratorRuntime> = emptyList()
    private val npuRuntime = checkNotNull(KaraokeNpuCatalog.runtime("v81"))
    private val gpuRuntime = checkNotNull(KaraokeGpuCatalog.runtimeFor(profileOf("SM8450"), sdk = 31))
    private val dimensityRuntime = checkNotNull(KaraokeDimensityCatalog.runtimeFor(profileOf("MT6991"), sdk = 31))

    /** 读写文件的任务排到后面执行，用来检查先后顺序 */
    private var ioRunsLater = false

    /** 不为 null 时总控在它上面运行 */
    private var controllerThread: HeldDispatcher? = null

    /** 不为空时从这个地址下载，否则用发布页 */
    private var releaseUrl: String? = null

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

        assertTrue(port.last.separates)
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
        assertTrue(saved.value.isEmpty())
        advanceTimeBy(1_000)

        assertEquals(1, saved.value.size)
        assertEquals(0.3f, KaraokeSettingsCodec.decode(saved.value.single()).vocalLevel, 0f)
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
        fun blockerAt(thermalStatus: Int): KaraokeBlocker? {
            power.value = KaraokePowerCondition(thermalStatus = thermalStatus)
            runCurrent()
            return port.last.blocker
        }

        // 系统明显降频时只降低负载，不停
        assertNull(blockerAt(3))
        assertTrue(port.last.separates)
        assertTrue(port.last.powerLimited)
        assertEquals(KaraokeBlocker.THERMAL, blockerAt(4))
        assertFalse(port.last.separates)
        assertEquals(KaraokeBlocker.THERMAL, blockerAt(3))
        assertNull(blockerAt(2))
        assertTrue(port.last.separates)
        assertTrue(port.last.powerLimited)
        assertTrue(controller.state.value.enabled)
    }

    @Test
    fun `a warm device keeps its budget until fully cool even with only one model`() = controllerTest(installed = true) { controller ->
        controller.setEnabled(true)
        power.value = KaraokePowerCondition(thermalStatus = 2)
        runCurrent()
        repeat(8) { port.listener.onWindowMeasured("m", 3.0, 2.0) }
        runCurrent()
        assertEquals(2, port.last.tuning.threads)
        assertEquals(50, port.last.tuning.cpuBudgetPercent)
        assertTrue(port.last.powerLimited)
        power.value = KaraokePowerCondition(thermalStatus = 1)
        runCurrent()
        assertEquals(50, port.last.tuning.cpuBudgetPercent)
        power.value = KaraokePowerCondition()
        runCurrent()
        assertEquals(2, port.last.tuning.threads)
        assertEquals(100, port.last.tuning.cpuBudgetPercent)
        assertFalse(port.last.powerLimited)
        assertNull(controller.state.value.fallback)
    }

    @Test
    fun `only automatic mode caps a battery saver but severe heat limits every mode`() = heavyModelTest { controller ->
        power.value = KaraokePowerCondition(powerSave = true)
        runCurrent()
        repeat(10) { port.listener.onWindowMeasured("m", 1.0, 2.0) }
        runCurrent()
        assertEquals("m", port.last.model?.id)
        assertTrue(port.last.powerLimited)
        assertEquals(70, port.last.tuning.cpuBudgetPercent)
        controller.updateSettings { it.copy(performanceMode = KaraokePerformanceMode.QUALITY) }
        assertFalse(port.last.powerLimited)
        assertEquals("p", port.last.model?.id)
        assertEquals(100, port.last.tuning.cpuBudgetPercent)
        for (thermalStatus in listOf(3, 2)) {
            power.value = KaraokePowerCondition(powerSave = true, thermalStatus = thermalStatus)
            runCurrent()
            assertNull(port.last.blocker)
            assertTrue(port.last.powerLimited)
            assertEquals("m", port.last.model?.id)
            assertEquals(KaraokeFallback.WARM, controller.state.value.fallback)
            assertEquals(50, port.last.tuning.cpuBudgetPercent)
        }
        power.value = KaraokePowerCondition(powerSave = true, thermalStatus = 1)
        runCurrent()
        assertFalse(port.last.powerLimited)
        assertEquals("p", port.last.model?.id)
        assertEquals(100, port.last.tuning.cpuBudgetPercent)
        power.value = KaraokePowerCondition(powerSave = true, thermalStatus = 2)
        runCurrent()
        assertFalse(port.last.powerLimited)
        power.value = KaraokePowerCondition(powerSave = true, thermalStatus = 4)
        runCurrent()
        assertEquals(KaraokeBlocker.THERMAL, port.last.blocker)
        assertFalse(port.last.separates)
    }

    @Test
    fun `a load failure is shown and cleared when karaoke is turned on again`() = controllerTest(installed = true) { controller ->
        controller.setEnabled(true)
        port.listener.onLoadFailed(modelInUse())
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

        port.listener.onLoadFailed(modelInUse().copy(id = "replaced"))
        runCurrent()

        assertNull(port.last.blocker)
        assertEquals("m", port.last.model?.id)
    }

    @Test
    fun `a warm device uses the lighter model until it has cooled down completely`() = heavyModelTest { controller ->
        assertEquals("p", port.last.model?.id)

        power.value = KaraokePowerCondition(thermalStatus = 2)
        runCurrent()
        assertEquals("m", port.last.model?.id)
        assertEquals(KaraokeFallback.WARM, controller.state.value.fallback)
        power.value = KaraokePowerCondition(thermalStatus = 1)
        runCurrent()
        assertEquals("m", port.last.model?.id)

        power.value = KaraokePowerCondition(thermalStatus = 0)
        runCurrent()
        assertEquals("p", port.last.model?.id)
        assertNull(controller.state.value.fallback)
    }

    @Test
    fun `reopening while still cooling cannot restore the heavier model or full budget`() = heavyModelTest { controller ->
        power.value = KaraokePowerCondition(thermalStatus = 2)
        runCurrent()
        power.value = KaraokePowerCondition(thermalStatus = 1)
        runCurrent()
        controller.setEnabled(false)
        runCurrent()
        whenEnabled = { power.value = KaraokePowerCondition(thermalStatus = 1) }
        controller.setEnabled(true)
        runCurrent()
        assertEquals("m", port.last.model?.id)
        assertTrue(port.last.powerLimited)
        assertEquals(50, port.last.tuning.cpuBudgetPercent)
        controller.setEnabled(false)
        runCurrent()
        whenEnabled = { power.value = KaraokePowerCondition() }
        controller.setEnabled(true)
        runCurrent()
        assertEquals("p", port.last.model?.id)
        assertFalse(port.last.powerLimited)
    }

    @Test
    fun `a device that is already warm starts with the lighter model`() = heavyModelTest { controller ->
        controller.setEnabled(false)
        whenEnabled = { power.value = KaraokePowerCondition(thermalStatus = 2) }
        controller.setEnabled(true)

        assertEquals("m", port.last.model?.id)
        assertEquals(KaraokeFallback.WARM, controller.state.value.fallback)

        controller.setEnabled(false)
        whenEnabled = { power.value = KaraokePowerCondition(thermalStatus = 4) }
        controller.setEnabled(true)
        assertEquals(KaraokeBlocker.THERMAL, port.last.blocker)
    }

    @Test
    fun `a model that stays too slow gives way until the user chooses again`() = heavyModelTest { controller ->
        repeat(6) { port.listener.onWindowMeasured("p", 1.0, 2.0) }
        runCurrent()

        assertEquals("m", port.last.model?.id)
        assertEquals(KaraokeFallback.TOO_SLOW, controller.state.value.fallback)
        // 换模型之前的测量结果晚到，不影响新模型的参数
        val tuning = port.last.tuning
        repeat(6) { port.listener.onWindowMeasured("p", 1.0, 2.0) }
        runCurrent()
        assertEquals(tuning, port.last.tuning)
        assertEquals("p", controller.state.value.selectedModelId)
        // 较轻的模型也跟不上时留在它上面，换回更重的只会更慢
        repeat(6) { port.listener.onWindowMeasured("m", 1.0, 2.0) }
        runCurrent()
        assertEquals("m", port.last.model?.id)

        controller.updateSettings { it.copy(performanceMode = KaraokePerformanceMode.BALANCED) }
        assertEquals("p", port.last.model?.id)
    }

    @Test
    fun `short memory falls back and blocks only when nothing lighter is left`() = heavyModelTest { controller ->
        port.listener.onMemoryShort(modelInUse())
        runCurrent()
        assertEquals("m", port.last.model?.id)
        assertEquals(KaraokeFallback.LOW_MEMORY, controller.state.value.fallback)
        assertNull(port.last.blocker)

        port.listener.onMemoryShort(modelInUse())
        runCurrent()
        assertEquals(KaraokeBlocker.LOW_MEMORY, port.last.blocker)

        controller.setEnabled(false)
        controller.setEnabled(true)
        assertEquals("p", port.last.model?.id)
        assertNull(port.last.blocker)
    }

    @Test
    fun `the chosen tier is kept when a newer release replaces the model`() = heavyModelTest { controller ->
        // 新版装好后旧版的文件会被删掉，下一次读到的清单里就没有它了
        val oldHash = "cd".repeat(32)
        File(root, "models/${oldHash.take(12)}-p.pte").delete()
        val next = File(root, "manifest.json").readText().replace("\"id\":\"p\"", "\"id\":\"p2\"").replace(oldHash, "ef".repeat(32))

        // 导入在真实的 IO 线程上复制文件，之后的处理也留在那个线程
        // 先让选极致档时排下的保存落盘，导入期间测试线程上就没有别的任务和它同时改状态
        advanceTimeBy(SAVE_WAIT_MS)
        val previousSaves = saved.value.size
        controller.importFiles(listOf(KaraokeImportSource { next.byteInputStream() }), thenEnable = true)
        controller.state.first { it.models.any { model -> model.id == "p2" } && !it.install.busy }
        // 真实 IO 线程可能还没把保存任务排进虚拟时钟，等这次写入完成再检查
        val updated = saved.first { it.size > previousSaves }

        assertEquals("p2", controller.state.value.selectedModelId)
        assertEquals("p2", KaraokeSettingsCodec.decode(updated.last()).preferredModelId)
    }

    @Test
    fun `downloading a chosen model that a newer release replaced fetches the same tier`() {
        val weights = ByteArray(5) { 7 }
        val served = HashMap<String, ByteArray>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                served[request.url.pathSegments.last()]?.let { MockResponse.Builder().body(Buffer().write(it)).build() }
                    ?: MockResponse(code = 404)
        }
        server.start()
        releaseUrl = server.url("/release/").toString()
        try {
            controllerTest(installed = true, withHeavy = true) { controller ->
                // 选了还没下载的极致档，这台设备推荐的是标准档；发布页已经换成新版，面板还没刷新过清单
                assertEquals(KaraokeModelTier.STANDARD, controller.state.value.advice?.recommendedTier)
                controller.updateSettings { it.copy(preferredModelId = "p") }
                File(root, "models/${"cd".repeat(32).take(12)}-p.pte").delete()
                val hash = MessageDigest.getInstance("SHA-256").digest(weights).joinToString("") { "%02x".format(it) }
                served[KARAOKE_MANIFEST_NAME] = File(root, "manifest.json").readText()
                    .replace("\"id\":\"p\"", "\"id\":\"p2\"").replace("\"file\":\"p.pte\"", "\"file\":\"p2.pte\"")
                    .replace("cd".repeat(32), hash).toByteArray()
                served["p2.pte"] = weights

                controller.install(thenEnable = false)
                controller.state.first { !it.install.busy }

                assertEquals("p2", controller.state.value.selectedModelId)
                assertTrue(controller.state.value.models.single { it.id == "p2" }.installed)
            }
        } finally {
            server.close()
        }
    }

    @Test
    fun `automatic recommendations use manifest memory while explicit selections stay available`() = controllerTest(
        installed = true,
        withHeavy = true,
        profile = KaraokeDeviceProfile(List(8) { 3_400_000 }, 8, 12_288, "test", ABI, matrixUnit = true)
    ) { controller ->
        assertEquals(KaraokeModelTier.STANDARD, controller.state.value.advice?.recommendedTier)
        assertEquals("m", controller.state.value.selectedModelId)
        controller.updateSettings { it.copy(preferredModelId = "p") }
        runCurrent()
        assertEquals("p", controller.state.value.selectedModelId)
        assertFalse(controller.state.value.models.single { it.id == "p" }.fitsMemory)
    }

    @Test
    fun `models show what they cost before they are downloaded`() = heavyModelTest { controller ->
        val heavy = controller.state.value.models.single { it.id == "p" }

        assertEquals(900, heavy.memoryMb)
        assertFalse(heavy.fitsMemory)
        assertTrue(controller.state.value.models.single { it.id == "m" }.fitsMemory)
    }

    @Test
    fun `turning off saved vocals deletes them`() = controllerTest(installed = true) { controller ->
        assertTrue(port.last.reuseResults)

        controller.updateSettings { it.copy(reuseResults = false) }
        runCurrent()

        assertFalse(port.last.reuseResults)
        assertEquals(1, port.cleared)
        controller.updateSettings { it.copy(reuseResults = true) }
        runCurrent()
        assertEquals(1, port.cleared)
    }

    @Test
    fun `saved vocals are also deleted when the stored settings do not want them`() = controllerTest(installed = true) {
        stored.value = KaraokeSettingsCodec.encode(KaraokeSettings(vocalLevel = 0.5f))
        runCurrent()
        assertEquals(0, port.cleared)

        stored.value = KaraokeSettingsCodec.encode(KaraokeSettings(reuseResults = false))
        runCurrent()

        assertFalse(port.last.reuseResults)
        assertEquals(1, port.cleared)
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
            },
            thenEnable = true
        )
        controller.state.first { it.install == KaraokeInstallState.Importing }
        mayRead.countDown()
        controller.state.first { !it.install.busy }

        assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
        assertTrue(controller.state.value.enabled)
    }

    @Test
    fun `importing the first model outside the player only gets it ready`() = controllerTest { controller ->
        val bytes = byteArrayOf(1, 2, 3)
        writeFakeRuntime()

        controller.importFiles(
            listOf(manifestJson(sha256(bytes), bytes.size).toByteArray(), bytes).map { KaraokeImportSource { it.inputStream() } },
            thenEnable = false
        )
        controller.state.first { !it.install.busy && it.ready }

        assertFalse(controller.state.value.enabled)
    }

    @Test
    fun `a file that is not a model leaves karaoke off with a reason`() = controllerTest { controller ->
        controller.importFiles(listOf(KaraokeImportSource { "hello".byteInputStream() }), thenEnable = true)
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

        val muted = KaraokeRuntimeSnapshot(enabled = true, gains = MixGains(0f, 0f), blocker = KaraokeBlocker.THERMAL)
        assertEquals(KaraokeEngineStatus.ACTIVE, status(muted, dry))
        assertEquals(
            KaraokeEngineStatus.BLOCKED to KaraokeBlocker.UNSUPPORTED_FORMAT,
            karaokeStatusOf(muted, formatSupported = false, progress = dry, wetSeen = false)
        )
        assertEquals(KaraokeEngineStatus.OFF, status(KaraokeRuntimeSnapshot(), wet))
        assertEquals(KaraokeEngineStatus.ACTIVE, status(snapshot, wet))
        assertEquals(KaraokeEngineStatus.ACTIVE, status(snapshot, null))
        assertEquals(KaraokeEngineStatus.PREPARING, status(snapshot, dry))
        assertEquals(KaraokeEngineStatus.CATCHING_UP, status(snapshot, dry, wetSeen = true))
        // 两路响度相同时没有需要等的分离结果
        val level = KaraokeRuntimeSnapshot(enabled = true, gains = MixGains(0.5f, 0.5f), model = snapshot.model)
        // 没有模型时整体音量仍然生效，要靠解码后的声音才改得了
        assertTrue(muted.needsPcm)
        assertFalse(KaraokeRuntimeSnapshot(enabled = true, gains = MixGains(0f, 1f)).needsPcm)
        assertFalse(KaraokeRuntimeSnapshot(gains = MixGains(0f, 0f), model = snapshot.model).needsPcm)
        assertEquals(KaraokeEngineStatus.ACTIVE, status(level, dry))
        assertEquals(
            KaraokeEngineStatus.BLOCKED to KaraokeBlocker.UNSUPPORTED_FORMAT,
            karaokeStatusOf(snapshot, formatSupported = false, progress = null, wetSeen = false)
        )
    }

    @Test
    fun `the npu version is used by default and the choice can be changed while playing`() = npuTest { controller ->
        assertTrue(controller.state.value.accelerated.active)
        assertEquals("npu.gguf", port.last.model?.accelerated?.file?.name?.substringAfter('-'))
        assertEquals(470, port.last.model?.workingMemoryMb)
        assertEquals(1, port.last.threads)

        controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }

        assertNull(port.last.model?.accelerated)
        assertFalse(controller.state.value.accelerated.active)
        controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
        assertTrue(controller.state.value.accelerated.active)
        assertNull(port.last.blocker)
    }

    @Test
    fun `a model that failed to load on the cpu is tried again on the npu`() = npuTest { controller ->
        controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }
        port.listener.onLoadFailed(modelInUse())
        runCurrent()
        assertEquals(KaraokeBlocker.LOAD_FAILED, port.last.blocker)

        controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }

        assertNull(port.last.blocker)
        assertNotNull(port.last.model?.accelerated)
    }

    @Test
    fun `karaoke moves to the cpu when the npu fails and tries again only when asked`() = npuTest { controller ->
        port.listener.onAcceleratorUnavailable(modelInUse(), KaraokeAcceleratorIssue.FAILED)
        runCurrent()

        assertEquals("m", port.last.model?.id)
        assertNull(port.last.model?.accelerated)
        assertNull(port.last.blocker)
        assertEquals(KaraokeAcceleratorIssue.FAILED, controller.state.value.accelerated.issue)
        controller.updateSettings { it.copy(vocalLevel = 0.4f) }
        assertNull(port.last.model?.accelerated)

        controller.retryAccelerator()

        assertNull(controller.state.value.accelerated.issue)
        assertTrue(controller.state.value.accelerated.active)
    }

    @Test
    fun `an npu that closed the app before is not used after a restart`() {
        repeat(2) { KaraokeAcceleratorGuard(File(root, "npu-attempts")).begin() }

        npuTest { controller ->
            assertEquals(KaraokeAcceleratorIssue.FAILED, controller.state.value.accelerated.issue)
            assertNull(port.last.model?.accelerated)
            assertTrue(controller.state.value.enabled)
        }
    }

    @Test
    fun `earlier npu crashes are forgotten before the npu is tried again`() {
        val attempts = File(root, "npu-attempts")
        val guard = KaraokeAcceleratorGuard(attempts)
        repeat(2) { guard.begin() }
        ioRunsLater = true

        npuTest { controller ->
            // 推理线程一看到要用 NPU，就会记下新的一次尝试
            port.onPublish = { if (it.model?.accelerated != null) guard.begin() }

            controller.retryAccelerator()
            controller.retryAccelerator()
            runCurrent()

            assertTrue(controller.state.value.accelerated.active)
            assertEquals("1", attempts.readText())
        }
    }

    @Test
    fun `importing or installing other files keeps an npu that closed the app blocked`() {
        val attempts = File(root, "npu-attempts")
        repeat(2) { KaraokeAcceleratorGuard(attempts).begin() }

        npuTest { controller ->
            val manifest = File(root, "manifest.json").readText()
            controller.importFiles(listOf(KaraokeImportSource { manifest.byteInputStream() }), thenEnable = true)
            controller.state.first { !it.install.busy }
            runCurrent()

            assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
            assertEquals(KaraokeAcceleratorIssue.FAILED, controller.state.value.accelerated.issue)
            assertNull(port.last.model?.accelerated)
            assertEquals("2", attempts.readText())
        }
    }

    @Test
    fun `only choosing the processor again retries an npu that closed the app`() {
        val attempts = File(root, "npu-attempts")
        repeat(2) { KaraokeAcceleratorGuard(attempts).begin() }

        npuTest { controller ->
            controller.updateSettings { it.copy(performanceMode = KaraokePerformanceMode.EFFICIENT) }
            runCurrent()
            assertEquals(KaraokeAcceleratorIssue.FAILED, controller.state.value.accelerated.issue)
            assertEquals("2", attempts.readText())

            controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
            runCurrent()
            assertNull(controller.state.value.accelerated.issue)
            assertTrue(controller.state.value.accelerated.active)
            assertFalse(attempts.exists())
        }
    }

    @Test
    fun `an npu failure of a model that is no longer used keeps the current one on the npu`() = npuTest { controller ->
        port.listener.onAcceleratorUnavailable(modelInUse().copy(id = "p"), KaraokeAcceleratorIssue.FAILED)
        runCurrent()

        assertNull(controller.state.value.accelerated.issue)
        assertTrue(controller.state.value.accelerated.active)
    }

    @Test
    fun `a late failure of replaced weights or of the other processor does not count against the files in use`() =
        npuTest(cpuFiles = false) { controller ->
            val current = modelInUse()
            val retries = port.retries

            port.listener.onAcceleratorUnavailable(current.copy(accelerated = current.accelerated?.copy(file = File(root, "models/old.gguf"))), KaraokeAcceleratorIssue.FAILED)
            port.listener.onLoadFailed(current.weights)
            runCurrent()

            assertNull(controller.state.value.accelerated.issue)
            assertTrue(controller.state.value.accelerated.active)
            assertNull(port.last.blocker)
            // 推理线程也要忘掉，否则以后换回那份文件时不会再试
            assertEquals(retries + 2, port.retries)
        }

    @Test
    fun `the gpu runs only after it was chosen and a phone with just a gpu starts on the cpu`() = npuTest(runtimes = listOf(gpuRuntime)) { controller ->
        assertEquals(listOf(KaraokeCompute.AUTO, KaraokeCompute.GPU, KaraokeCompute.CPU), controller.state.value.computeChoices)
        assertFalse(controller.state.value.accelerated.active)
        assertNull(port.last.model?.accelerated)

        controller.updateSettings { it.copy(compute = KaraokeCompute.GPU) }
        runCurrent()

        assertEquals(GPU, controller.state.value.activeAccelerator)
        val spec = checkNotNull(port.last.model?.accelerated)
        assertEquals("libnvsgpu.so", spec.runtime.libraries.single().fileName)
        assertEquals(npuWeights(ByteArray(7)), spec.file)
    }

    @Test
    fun `with only the gpu files nothing runs until the gpu is chosen`() = npuTest(cpuFiles = false, runtimes = listOf(gpuRuntime)) { controller ->
        assertFalse(controller.state.value.ready)
        assertNull(port.last.model)

        controller.updateSettings { it.copy(compute = KaraokeCompute.GPU) }
        controller.setEnabled(true)
        runCurrent()
        assertEquals(GPU, controller.state.value.activeAccelerator)

        for (other in listOf(KaraokeCompute.CPU, KaraokeCompute.AUTO)) {
            val refreshes = pcmRefreshes
            controller.updateSettings { it.copy(compute = other) }
            runCurrent()
            assertNull(port.last.model)
            assertEquals(KaraokeBlocker.NOT_INSTALLED, port.last.blocker)
            // 开关一直开着，播放器要跟着知道现在用不上解码后的声音，换回来又要用
            assertEquals(refreshes + 1, pcmRefreshes)
            assertTrue(controller.state.value.models.single().installed)

            controller.updateSettings { it.copy(compute = KaraokeCompute.GPU) }
            runCurrent()
            assertEquals(GPU, controller.state.value.activeAccelerator)
            assertEquals(refreshes + 2, pcmRefreshes)
        }
    }

    @Test
    fun `an npu on trial starts only after it was chosen and a new try forgets that it was wrong`() =
        npuTest(runtimes = listOf(dimensityRuntime)) { controller ->
            assertEquals(listOf(KaraokeCompute.AUTO, KaraokeCompute.NPU, KaraokeCompute.CPU), controller.state.value.computeChoices)
            assertTrue(controller.state.value.accelerated.trial)
            assertNull(port.last.model?.accelerated)

            controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
            runCurrent()
            val spec = checkNotNull(port.last.model?.accelerated)
            assertEquals(dimensityRuntime.id, spec.runtime.id)
            assertEquals(200, spec.setupMemoryMb)

            val networks = checkNotNull(spec.networks).apply { mkdirs() }
            val rejected = File(networks, "a.rejected").apply { writeText("wrong results") }
            File(networks, "a.bin").writeText("network")
            assertEquals(0, spec.setupMemoryMb)
            assertEquals(spec.memoryMb, port.last.model?.loadingMemoryMb)
            port.listener.onAcceleratorUnavailable(modelInUse(), KaraokeAcceleratorIssue.FAILED)
            runCurrent()
            assertNull(port.last.model?.accelerated)
            assertTrue(rejected.exists())

            controller.retryAccelerator()
            runCurrent()
            assertFalse(rejected.exists())
            assertNotNull(port.last.model?.accelerated)

        }

    @Test
    fun `an npu that was wrong before the restart runs again as soon as it is chosen`() {
        val weights = KaraokeRemoteFile("npu.gguf", 7L, sha256(ByteArray(7)))
        val networks = checkNotNull(KaraokeAssetStore(root, catalog).networksDirectory(dimensityRuntime, weights)).apply { mkdirs() }
        val rejected = File(networks, "a.rejected").apply { writeText("wrong results") }
        val unfinished = File(networks, "a.part").apply { writeText("half a network") }
        npuTest(runtimes = listOf(dimensityRuntime)) { controller ->
            assertEquals(KaraokeAcceleratorIssue.FAILED, controller.state.value.accelerated.issue)
            assertFalse(unfinished.exists())

            controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
            runCurrent()

            assertFalse(rejected.exists())
            assertNull(controller.state.value.accelerated.issue)
            assertNotNull(port.last.model?.accelerated)
        }
    }

    @Test
    fun `too little memory to compile the network offers the version for the processor`() =
        npuTest(cpuFiles = false, runtimes = listOf(dimensityRuntime)) { controller ->
            controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
            runCurrent()
            port.listener.onAcceleratorUnavailable(modelInUse(), KaraokeAcceleratorIssue.LOW_MEMORY)
            runCurrent()

            assertEquals(KaraokeAcceleratorIssue.LOW_MEMORY, controller.state.value.accelerated.issue)
            assertNull(port.last.model)

            // 内存是被另一次没人要的编译占着的：它结束以后就够了
            port.listener.onSetupEnded()
            runCurrent()
            val spec = checkNotNull(port.last.model?.accelerated)
            assertNull(controller.state.value.accelerated.issue)

            // 编译好以后和 CPU 版要的差不多，不必为此去下载
            File(checkNotNull(spec.networks).apply { mkdirs() }, "a.bin").writeText("network")
            port.listener.onAcceleratorUnavailable(modelInUse(), KaraokeAcceleratorIssue.LOW_MEMORY)
            runCurrent()
            assertNull(controller.state.value.accelerated.issue)
            assertEquals(KaraokeBlocker.LOW_MEMORY, port.last.blocker)
        }

    @Test
    fun `a network that turns out wrong after moving on is known to be wrong`() = npuTest(runtimes = listOf(dimensityRuntime)) { controller ->
        controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
        runCurrent()
        val networks = checkNotNull(port.last.model?.accelerated?.networks).apply { mkdirs() }
        controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }
        val rejected = File(networks, "a.rejected").apply { writeText("wrong results") }
        port.listener.onSetupEnded()
        runCurrent()
        assertEquals(KaraokeAcceleratorIssue.FAILED, controller.state.value.accelerated.issue)
        assertNull(modelInUse().accelerated)

        controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
        runCurrent()
        assertFalse(rejected.exists())
        assertNotNull(port.last.model?.accelerated)
    }

    @Test
    fun `trying again is not undone by an older answer that arrives late`() = lateRefusalTest(reportedBefore = true)

    @Test
    fun `an older answer does not count either when the failure was reported while asking`() = lateRefusalTest(reportedBefore = false)

    /** 刷新时读到了“算不对”的记录，可是用户重试完才轮到它处理 */
    private fun lateRefusalTest(reportedBefore: Boolean) {
        stored.value = """{"compute":"NPU"}"""
        ioRunsLater = true
        val thread = HeldDispatcher().also { controllerThread = it }

        npuTest(runtimes = listOf(dimensityRuntime)) { controller ->
            val model = modelInUse()
            val networks = checkNotNull(model.accelerated?.networks).apply { mkdirs() }
            File(networks, "a.rejected").writeText("wrong results")
            if (reportedBefore) port.listener.onAcceleratorUnavailable(model, KaraokeAcceleratorIssue.FAILED)

            thread.holding = true
            port.listener.onSetupEnded()
            thread.waiting.removeFirst().run()
            runCurrent()
            val olderAnswer = thread.waiting.removeFirst()
            if (!reportedBefore) port.listener.onAcceleratorUnavailable(model, KaraokeAcceleratorIssue.FAILED)
            finishWaiting(thread)
            assertEquals(KaraokeAcceleratorIssue.FAILED, controller.state.value.accelerated.issue)
            controller.retryAccelerator()
            finishWaiting(thread)
            assertNull(controller.state.value.accelerated.issue)

            thread.holding = false
            olderAnswer.run()
            runCurrent()
            assertNull(controller.state.value.accelerated.issue)
            assertTrue(controller.state.value.accelerated.active)
        }
    }

    private fun TestScope.finishWaiting(thread: HeldDispatcher) {
        while (thread.waiting.isNotEmpty()) {
            thread.waiting.removeFirst().run()
            runCurrent()
        }
    }

    @Test
    fun `a model that ran short of memory is tried again when the setup has ended`() = npuTest(runtimes = listOf(dimensityRuntime)) { controller ->
        val onCpu = modelInUse()
        port.listener.onMemoryShort(onCpu)
        runCurrent()
        assertEquals(KaraokeBlocker.LOW_MEMORY, port.last.blocker)

        port.listener.onSetupEnded()
        runCurrent()

        assertNull(port.last.blocker)
        assertEquals(onCpu, port.last.model)
        assertNull(controller.state.value.accelerated.issue)
    }

    @Test
    fun `the size shown includes a network that was just compiled`() = npuTest(runtimes = listOf(dimensityRuntime)) { controller ->
        controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
        runCurrent()
        val spec = checkNotNull(port.last.model?.accelerated)
        val before = controller.state.value.models.single().sizeBytes

        File(checkNotNull(spec.networks).apply { mkdirs() }, "a.bin").writeText("network")
        port.listener.onSetupEnded()
        runCurrent()

        assertEquals(before + "network".length, controller.state.value.models.single().sizeBytes)
    }

    @Test
    fun `without a model the player still needs pcm while the volume is changed`() = npuTest(cpuFiles = false) { controller ->
        controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }
        port.listener.onAcceleratorUnavailable(modelInUse(), KaraokeAcceleratorIssue.FAILED)
        runCurrent()
        assertNull(port.last.model)
        assertFalse(port.last.needsPcm)
        val refreshes = pcmRefreshes

        controller.updateSettings { it.copy(vocalLevel = 0f, accompanimentLevel = 0f) }

        assertTrue(port.last.needsPcm)
        assertEquals(refreshes + 1, pcmRefreshes)
    }

    @Test
    fun `settings restored from a backup drop a waiting download for another processor`() {
        stored.value = """{"compute":"GPU"}"""
        npuTest(runtimes = listOf(npuRuntime, gpuRuntime)) { controller ->
            val dropped = work.dropped
            stored.value = """{"compute":"GPU","vocalLevel":0.5}"""
            runCurrent()
            assertEquals(dropped, work.dropped)

            stored.value = """{"compute":"CPU"}"""
            runCurrent()
            assertEquals(dropped + 1, work.dropped)
        }
    }

    @Test
    fun `a gpu choice restored on a phone without one works like automatic`() {
        stored.value = """{"compute":"GPU"}"""

        npuTest { controller ->
            assertEquals(KaraokeCompute.AUTO, controller.state.value.settings.compute)
            assertEquals(NPU, controller.state.value.activeAccelerator)
        }
    }

    @Test
    fun `a gpu download that goes on after a restart is not taken for the npu one`() = npuTest(runtimes = listOf(npuRuntime, gpuRuntime)) { controller ->
        check(File(root, "runtime/${gpuRuntime.id}").deleteRecursively())
        controller.cancelInstall()
        runCurrent()

        assertEquals(KaraokeInstallState.Installed, controller.downloads(ModelDownloadRequest(accelerator = NPU)).first())
        assertEquals(KaraokeInstallState.NotInstalled, controller.downloads(ModelDownloadRequest(accelerator = GPU)).first())
    }

    @Test
    fun `nothing is reported before the stored choice is known`() {
        val late = MutableSharedFlow<String>()
        storedSettings = late

        controllerTest(installed = true) { controller ->
            assertEquals(KaraokeInstallState.Unknown, controller.state.value.install)
            late.emit("")
            runCurrent()
            assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
        }
    }

    @Test
    fun `a gpu that fails leaves the npu alone and is tried again only when asked`() = npuTest(runtimes = listOf(npuRuntime, gpuRuntime)) { controller ->
        controller.updateSettings { it.copy(compute = KaraokeCompute.GPU) }
        runCurrent()
        assertEquals(GPU, port.last.model?.accelerated?.runtime?.accelerator)

        port.listener.onAcceleratorUnavailable(modelInUse(), KaraokeAcceleratorIssue.FAILED)
        runCurrent()
        assertNull(port.last.model?.accelerated)
        assertEquals(KaraokeAcceleratorIssue.FAILED, controller.state.value.accelerated.issue)

        controller.updateSettings { it.copy(compute = KaraokeCompute.AUTO) }
        runCurrent()
        assertNull(controller.state.value.accelerated.issue)
        assertEquals(NPU, controller.state.value.activeAccelerator)

        controller.updateSettings { it.copy(compute = KaraokeCompute.GPU) }
        runCurrent()
        assertEquals(GPU, controller.state.value.activeAccelerator)
    }

    @Test
    fun `choosing the npu right after the gpu tries both again`() {
        val attempts = listOf("npu-attempts", "gpu-attempts").map { File(root, it) }
        attempts.forEach { file -> repeat(2) { KaraokeAcceleratorGuard(file).begin() } }
        ioRunsLater = true

        npuTest(runtimes = listOf(npuRuntime, gpuRuntime)) { controller ->
            assertEquals(KaraokeAcceleratorIssue.FAILED, controller.state.value.accelerated.issue)

            // 第一次的记录还没有擦完，就又改了主意
            controller.updateSettings { it.copy(compute = KaraokeCompute.GPU) }
            controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
            runCurrent()

            assertEquals(NPU, controller.state.value.activeAccelerator)
            assertTrue(attempts.none { it.exists() })
        }
    }

    @Test
    fun `a gpu that closed the app before stays off while the npu keeps working`() {
        repeat(2) { KaraokeAcceleratorGuard(File(root, "gpu-attempts")).begin() }

        npuTest(runtimes = listOf(npuRuntime, gpuRuntime)) { controller ->
            assertEquals(NPU, controller.state.value.activeAccelerator)

            controller.updateSettings { it.copy(compute = KaraokeCompute.GPU) }
            runCurrent()

            // 用户亲自选了它，才算要求再试一次
            assertEquals(GPU, controller.state.value.activeAccelerator)
            assertFalse(File(root, "gpu-attempts").exists())
        }
    }

    @Test
    fun `choosing another processor stops the download for the first one`() {
        val asked = CountDownLatch(1)
        val mayAnswer = CountDownLatch(1)
        serveRelease(emptyMap(), beforeAnswer = {
            asked.countDown()
            mayAnswer.await()
        }) {
            npuTest(runtimes = listOf(npuRuntime, gpuRuntime)) { controller ->
                check(File(root, "runtime/${gpuRuntime.id}").deleteRecursively())
                controller.updateSettings { it.copy(compute = KaraokeCompute.GPU) }
                controller.installAccelerator()
                asked.await()
                assertTrue(controller.state.value.accelerated.install.busy)

                controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }

                // 界面状态稍后才跟上，要等到换过去的那一刻再看
                val npu = controller.state.first { it.accelerated.accelerator == NPU }
                assertFalse(npu.accelerated.install.busy)
                assertEquals(NPU, npu.activeAccelerator)
                controller.updateSettings { it.copy(compute = KaraokeCompute.GPU) }
                controller.state.first { it.accelerated.accelerator == GPU && !it.accelerated.install.busy }
                mayAnswer.countDown()
            }
        }
    }

    @Test
    fun `settings restored from a backup stop a download for another processor`() {
        stored.value = """{"compute":"GPU"}"""
        val asked = CountDownLatch(1)
        val mayAnswer = CountDownLatch(1)
        serveRelease(emptyMap(), beforeAnswer = {
            asked.countDown()
            mayAnswer.await()
        }) {
            npuTest(runtimes = listOf(npuRuntime, gpuRuntime)) { controller ->
                check(File(root, "runtime/${gpuRuntime.id}").deleteRecursively())
                controller.installAccelerator()
                asked.await()

                stored.value = """{"compute":"CPU"}"""

                val gpu = controller.downloads(ModelDownloadRequest(accelerator = GPU)).first { !it.busy }
                assertEquals(KaraokeInstallState.NotInstalled, gpu)
                assertEquals(KaraokeCompute.CPU, controller.state.value.settings.compute)
                mayAnswer.countDown()
            }
        }
    }

    @Test
    fun `turning karaoke off during a download keeps it off once the model is there`() {
        val asked = CountDownLatch(1)
        val mayAnswer = CountDownLatch(1)
        val served = hashMapOf("npu.gguf" to ByteArray(7))
        serveRelease(served, beforeAnswer = {
            if (it == "npu.gguf") {
                asked.countDown()
                mayAnswer.await()
            }
        }) {
            npuTest(cpuFiles = false) { controller ->
                served[KARAOKE_MANIFEST_NAME] = File(root, "manifest.json").readBytes()
                assertTrue(controller.state.value.enabled)
                check(npuWeights(ByteArray(7)).delete())
                controller.cancelInstall()
                controller.state.first { !it.ready }

                controller.install(thenEnable = true)
                assertFalse(work.started.single().thenEnable)
                asked.await()
                controller.setEnabled(false)
                mayAnswer.countDown()

                controller.state.first { it.ready && !it.install.busy }
                runCurrent()
                assertFalse(controller.state.value.enabled)
            }
        }
    }

    @Test
    fun `choosing the cpu stops an npu download that is no longer needed`() {
        val asked = CountDownLatch(1)
        val mayAnswer = CountDownLatch(1)
        serveRelease(emptyMap(), beforeAnswer = {
            asked.countDown()
            mayAnswer.await()
        }) {
            npuTest { controller ->
                check(npuWeights(ByteArray(7)).delete())
                controller.installAccelerator()
                asked.await()
                assertTrue(controller.state.value.accelerated.install.busy)

                controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }

                assertFalse(controller.state.value.accelerated.install.busy)
                assertTrue(controller.state.value.ready)
                mayAnswer.countDown()
            }
        }
    }

    @Test
    fun `choosing the cpu also stops a gpu download that was started for the model`() {
        val asked = CountDownLatch(1)
        val mayAnswer = CountDownLatch(1)
        val served = HashMap<String, ByteArray>()
        serveRelease(served, beforeAnswer = {
            if (it == "npu.gguf") {
                asked.countDown()
                mayAnswer.await()
            }
        }) {
            npuTest(cpuFiles = false, runtimes = listOf(gpuRuntime)) { controller ->
                served[KARAOKE_MANIFEST_NAME] = File(root, "manifest.json").readBytes()
                check(npuWeights(ByteArray(7)).delete())
                controller.updateSettings { it.copy(compute = KaraokeCompute.GPU) }
                controller.install(thenEnable = true)
                asked.await()
                assertTrue(controller.state.value.install.busy)

                controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }

                val stopped = controller.state.first { !it.install.busy }
                assertEquals(KaraokeInstallState.NotInstalled, stopped.install)
                assertEquals(5L, stopped.pendingDownloadBytes)
                mayAnswer.countDown()
            }
        }
    }

    @Test
    fun `without the npu files or on another chip the cpu is used`() = controllerTest(installed = true) { controller ->
        controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
        controller.setEnabled(true)

        assertFalse(controller.state.value.computeChoices.isNotEmpty())
        assertFalse(controller.state.value.accelerated.active)
        assertNull(port.last.model?.accelerated)
        assertNull(port.last.blocker)
    }

    @Test
    fun `a model with only its npu files is ready and keeps using the npu until the cpu files arrive`() = npuTest(cpuFiles = false) { controller ->
        assertTrue(controller.state.value.accelerated.active)
        assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
        assertEquals(0L, controller.state.value.pendingDownloadBytes)
        assertEquals(7L, controller.state.value.models.single().sizeBytes)

        controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }
        runCurrent()

        assertTrue(controller.state.value.accelerated.active)
        assertNull(port.last.blocker)
        assertEquals(KaraokeInstallState.NotInstalled, controller.state.value.install)
        assertEquals(5L, controller.state.value.pendingDownloadBytes)

        controller.updateSettings { it.copy(compute = KaraokeCompute.AUTO) }
        assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
        assertEquals(0L, controller.state.value.pendingDownloadBytes)
    }

    @Test
    fun `without the cpu files an npu failure asks for them and trying the npu again still works`() = npuTest(cpuFiles = false) { controller ->
        port.listener.onAcceleratorUnavailable(modelInUse(), KaraokeAcceleratorIssue.FAILED)
        runCurrent()

        assertFalse(controller.state.value.ready)
        assertTrue(controller.state.value.enabled)
        assertEquals(KaraokeBlocker.NOT_INSTALLED, port.last.blocker)
        assertEquals(KaraokeAcceleratorIssue.FAILED, controller.state.value.accelerated.issue)
        assertEquals(KaraokeInstallState.NotInstalled, controller.state.value.install)
        assertEquals(5L, controller.state.value.pendingDownloadBytes)

        controller.retryAccelerator()
        runCurrent()

        assertTrue(controller.state.value.accelerated.active)
        assertNull(port.last.blocker)
        assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
    }

    @Test
    fun `after choosing the cpu without its files a failed npu can still be tried again`() = npuTest(cpuFiles = false) { controller ->
        controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }
        port.listener.onAcceleratorUnavailable(modelInUse(), KaraokeAcceleratorIssue.FAILED)
        runCurrent()
        assertFalse(controller.state.value.ready)
        // 面板靠它知道本机还有 NPU 版可以重试
        assertTrue(controller.state.value.models.single().installed)

        controller.retryAccelerator()
        runCurrent()

        assertTrue(controller.state.value.accelerated.active)
        assertNull(port.last.blocker)
    }

    @Test
    fun `a failed cpu download is no longer shown after going back to the npu`() {
        serveRelease(emptyMap()) {
            npuTest(cpuFiles = false) { controller ->
                controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }
                controller.install(thenEnable = false)
                controller.state.first { it.install is KaraokeInstallState.Failed }

                controller.updateSettings { it.copy(compute = KaraokeCompute.AUTO) }
                controller.state.first { it.install == KaraokeInstallState.Installed }

                assertTrue(controller.state.value.accelerated.active)
            }
        }
    }

    @Test
    fun `an old version that is still in use is shown as installed and can be deleted`() = npuTest(cpuFiles = false) { controller ->
        val next = File(root, "manifest.json").readText().replace("\"id\":\"m\"", "\"id\":\"m2\"")
            .replace("ab".repeat(32), "ef".repeat(32)).replace(sha256(ByteArray(7)), "cd".repeat(32)).replace("\"size\":7", "\"size\":9")
        controller.importFiles(listOf(KaraokeImportSource { next.byteInputStream() }), thenEnable = true)
        controller.state.first { it.models.any { model -> model.id == "m2" } && !it.install.busy }

        val latest = controller.state.value.models.single()
        assertTrue(latest.installed)
        assertEquals(7L, latest.sizeBytes)
        assertEquals(9L, controller.state.value.pendingDownloadBytes)
        assertTrue(controller.state.value.accelerated.active)

        controller.deleteModel("m2")
        controller.state.first { !it.models.single().installed }

        assertFalse(npuWeights(ByteArray(7)).exists())
        assertEquals(9L, controller.state.value.models.single().sizeBytes)
    }

    @Test
    fun `short memory on the npu does not ask for cpu files that need as much`() = npuTest(cpuFiles = false) { controller ->
        port.listener.onAcceleratorUnavailable(modelInUse(), KaraokeAcceleratorIssue.LOW_MEMORY)
        runCurrent()

        assertNull(controller.state.value.accelerated.issue)
        assertEquals(KaraokeBlocker.LOW_MEMORY, port.last.blocker)
        assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
    }

    @Test
    fun `deleting a model with only its npu files removes them and turns karaoke off`() = npuTest(cpuFiles = false) { controller ->
        controller.deleteModel("m")
        runCurrent()

        assertFalse(controller.state.value.enabled)
        assertFalse(controller.state.value.ready)
        assertFalse(npuWeights(ByteArray(7)).exists())
        // 重新下载时仍然只下载 NPU 版
        assertEquals(7L, controller.state.value.pendingDownloadBytes)
    }

    @Test
    fun `settings restored from a backup decide which version is still needed`() = npuTest(cpuFiles = false) { controller ->
        stored.value = KaraokeSettingsCodec.encode(KaraokeSettings(compute = KaraokeCompute.CPU))
        runCurrent()

        assertEquals(5L, controller.state.value.pendingDownloadBytes)
        assertNull(controller.state.value.models.single().downloadsFor)
        assertTrue(controller.state.value.accelerated.active)
    }

    @Test
    fun `a phone with an npu downloads only the npu version and the cpu one when the cpu is chosen`() {
        val served = HashMap<String, ByteArray>()
        val cpu = ByteArray(5) { 7 }
        val requested = serveRelease(served) {
            npuTest(cpuFiles = false) { controller ->
                controller.deleteModel("m")
                runCurrent()
                served[KARAOKE_MANIFEST_NAME] = File(root, "manifest.json").readText().replace("ab".repeat(32), sha256(cpu)).toByteArray()
                served["m.pte"] = cpu
                served["npu.gguf"] = ByteArray(7)
                assertEquals(NPU, controller.state.value.models.single().downloadsFor)

                controller.install(thenEnable = true)
                controller.state.first { it.enabled && !it.install.busy }

                assertTrue(controller.state.value.accelerated.active)
                assertFalse(cpuWeights(sha256(cpu)).exists())

                controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }
                controller.state.first { it.pendingDownloadBytes == 5L }
                controller.install(thenEnable = false)
                controller.state.first { !it.accelerated.active && !it.install.busy }
                assertTrue(cpuWeights(sha256(cpu)).exists())
                // 两个版本都装了，显示的是合计大小
                assertEquals(12L, controller.state.value.models.single().sizeBytes)
                assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
            }
        }
        assertEquals(listOf("npu.gguf", "m.pte"), requested.filter { it != KARAOKE_MANIFEST_NAME })
    }

    @Test
    fun `an npu version added later reports its failure and can go on from there`() {
        val served = HashMap<String, ByteArray>()
        serveRelease(served) {
            npuTest { controller ->
                npuWeights(ByteArray(7)).delete()
                served[KARAOKE_MANIFEST_NAME] = File(root, "manifest.json").readBytes()

                controller.installAccelerator()
                val request = work.started.single()
                assertEquals(NPU, request.accelerator)
                controller.downloads(request).first { it is KaraokeInstallState.Failed }

                served["npu.gguf"] = ByteArray(7)
                controller.download(request)
                assertTrue(controller.downloads(request).first().busy)
                controller.downloads(request).first { it == KaraokeInstallState.Installed }
                assertTrue(npuWeights(ByteArray(7)).exists())
            }
        }
    }

    @Test
    fun `an installed cpu version does not count as the npu version`() {
        accelerators = listOf(npuRuntime)
        writeFakeRuntime(npuRuntime)
        val npu = """{"file":"npu.gguf","size":7,"sha256":"${sha256(ByteArray(7))}","memoryMb":470}"""
        controllerTest(installed = true, npu = npu) { controller ->
            assertEquals(KaraokeInstallState.Installed, controller.downloads(ModelDownloadRequest()).first())
            assertEquals(KaraokeInstallState.NotInstalled, controller.downloads(ModelDownloadRequest(accelerator = NPU)).first())
        }
    }

    @Test
    fun `a download that goes on later still turns the feature on`() {
        val cpu = ByteArray(5) { 7 }
        val served = hashMapOf(KARAOKE_MANIFEST_NAME to manifestJson(sha256(cpu), size = 5).toByteArray())
        writeFakeRuntime()
        serveRelease(served) {
            controllerTest { controller ->
                controller.install(thenEnable = true)
                controller.state.first { it.install is KaraokeInstallState.Failed }

                served["m.pte"] = cpu
                controller.download(work.started.single())
                controller.state.first { !it.install.busy && it.ready }

                assertTrue(controller.state.value.enabled)
            }
        }
    }

    @Test
    fun `cancelling or choosing another model drops the waiting download`() = heavyModelTest { controller ->
        val before = work.dropped
        controller.updateSettings { it.copy(vocalLevel = 0.5f) }
        assertEquals(before, work.dropped)

        controller.updateSettings { it.copy(preferredModelId = "m") }
        assertEquals(before + 1, work.dropped)
        controller.cancelInstall()
        assertEquals(before + 2, work.dropped)
        controller.deleteModel("m")
        assertEquals(before + 3, work.dropped)
    }

    @Test
    fun `when the npu version cannot be downloaded the cpu one can be chosen instead`() {
        accelerators = listOf(npuRuntime)
        writeFakeRuntime()
        writeFakeRuntime(npuRuntime)
        val cpu = ByteArray(5) { 7 }
        val npu = """"npu":{"file":"npu.gguf","size":7,"sha256":"${sha256(ByteArray(7))}"}"""
        val manifest = manifestJson(sha256(cpu), size = 5).replace("\"}]", "\",$npu}]")
        serveRelease(mapOf(KARAOKE_MANIFEST_NAME to manifest.toByteArray(), "m.pte" to cpu)) {
            controllerTest { controller ->
                controller.install(thenEnable = true)
                controller.state.first { it.install is KaraokeInstallState.Failed }

                assertFalse(controller.state.value.ready)
                assertTrue(controller.state.value.accelerated.offered)
                assertNull(controller.state.value.accelerated.issue)
                controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }
                controller.state.first { it.install == KaraokeInstallState.NotInstalled && it.pendingDownloadBytes == 5L }

                controller.install(thenEnable = true)
                controller.state.first { it.enabled && !it.install.busy }

                assertFalse(controller.state.value.accelerated.active)
                assertTrue(cpuWeights(sha256(cpu)).exists())
            }
        }
    }

    @Test
    fun `cancelling after the new weights replaced the old ones keeps karaoke usable`() {
        val newer = ByteArray(9) { 3 }
        val asked = CountDownLatch(1)
        val mayAnswer = CountDownLatch(1)
        val served = HashMap<String, ByteArray>()
        serveRelease(served, beforeAnswer = { name ->
            if (name == "npu.gguf") {
                asked.countDown()
                mayAnswer.await()
            }
        }) {
            npuTest(cpuFiles = false) { controller ->
                served[KARAOKE_MANIFEST_NAME] = File(root, "manifest.json").readText().replace("\"id\":\"m\"", "\"id\":\"m2\"")
                    .replace("ab".repeat(32), "ef".repeat(32)).replace(sha256(ByteArray(7)), sha256(newer)).replace("\"size\":7", "\"size\":9")
                    .toByteArray()

                controller.install(thenEnable = false)
                asked.await()
                // 取消时安装已经走到换文件这一步：新权重放好了，旧的删掉了
                npuWeights(newer).writeBytes(newer)
                assertTrue(npuWeights(ByteArray(7)).delete())
                controller.cancelInstall()
                controller.state.first { !it.install.busy }
                mayAnswer.countDown()

                assertTrue(controller.state.value.ready)
                assertTrue(controller.state.value.accelerated.active)
                assertEquals(npuWeights(newer), port.last.model?.accelerated?.file)
                assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
            }
        }
    }

    @Test
    fun `other songs are separated with the standard model even while a chip is free`() = npuTest { controller ->
        assertNotNull("playback uses the chip", modelInUse().accelerated)
        val model = checkNotNull(controller.backgroundModel())
        assertEquals("m", model.id)
        assertNull(model.accelerated)
        assertEquals("both can be compared", listOf(false, true), controller.backgroundChoices().map { it.accelerated != null })
    }

    @Test
    fun `without the standard model other songs use what there is`() {
        npuTest(cpuFiles = false) { controller -> assertNotNull(controller.backgroundModel()?.accelerated) }
        folder.root.resolve("karaoke").deleteRecursively()
        accelerators = emptyList()
        heavyOnlyTest { controller -> assertEquals("p", controller.backgroundModel()?.id) }
    }

    @Test
    fun `the standard model is added for the preparation and the model for playback stays`() {
        val requested = serveRelease(mapOf("m.pte" to LIGHT)) {
            heavyOnlyTest { controller ->
                controller.addLightModel()
                runCurrent()
                assertEquals("m", controller.backgroundModel()?.id)
                assertEquals("p", modelInUse().id)
                assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
                val both = controller.state.first { state -> state.models.all { it.installed } }
                assertEquals("both can be deleted in the settings", listOf("m", "p"), both.models.map { it.id })
                controller.addLightModel()
            }
        }
        assertEquals("loaded once", listOf("m.pte"), requested)
    }

    @Test
    fun `nothing changes when the standard model cannot be added and it is not tried forever`() {
        var tries = 0
        serveRelease(emptyMap(), beforeAnswer = { tries++ }) {
            heavyOnlyTest { controller ->
                repeat(3) { controller.addLightModel() }
                val asked = tries
                controller.addLightModel()
                assertEquals(asked, tries)
                assertEquals("p", controller.backgroundModel()?.id)
                assertEquals("no error for something nobody asked for", KaraokeInstallState.Installed, controller.state.value.install)
            }
        }
        assertTrue(tries > 0)
    }

    @Test
    fun `no model is loaded for a user who has none`() {
        val requested = serveRelease(mapOf("m.pte" to LIGHT)) { controllerTest { controller -> controller.addLightModel() } }
        assertTrue(requested.isEmpty())
    }

    @Test
    fun `an install the user asks for does not wait for the one in the background`() {
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        serveRelease(mapOf("m.pte" to LIGHT), beforeAnswer = { if (it == "m.pte") { asked.countDown(); answer.await(5, TimeUnit.SECONDS) } }) {
            heavyOnlyTest { controller ->
                backgroundScope.launch { controller.addLightModel() }
                assertTrue(asked.await(5, TimeUnit.SECONDS))
                controller.updateSettings { it.copy(preferredModelId = "m") }
                controller.install(thenEnable = false)
                assertTrue("${controller.state.value.install}", controller.state.value.install is KaraokeInstallState.Downloading)
                answer.countDown()
                assertEquals("m", controller.state.first { it.install == KaraokeInstallState.Installed }.activeModelId)
            }
        }
    }

    /** 只装了重的那个，轻的可以下载 */
    private fun heavyOnlyTest(body: suspend TestScope.(KaraokeController) -> Unit) {
        controllerTest(installed = true, withHeavy = true, cpuFiles = false, light = LIGHT) { controller ->
            controller.updateSettings { it.copy(preferredModelId = "p") }
            controller.setEnabled(true)
            runCurrent()
            body(controller)
        }
    }

    private fun modelInUse() = checkNotNull(port.last.model)

    private fun cpuWeights(hash: String = "ab".repeat(32)) = File(root, "models/${hash.take(12)}-m.pte")

    private fun npuWeights(content: ByteArray) = File(root, "models/${sha256(content).take(12)}-npu.gguf")

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** 用本机服务器代替发布页，返回依次请求过的文件名 */
    private fun serveRelease(served: Map<String, ByteArray>, beforeAnswer: (String) -> Unit = {}, body: () -> Unit): List<String> {
        val requested = Collections.synchronizedList(ArrayList<String>())
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = checkNotNull(request.url.pathSegments.last())
                requested += name
                beforeAnswer(name)
                return served[name]?.let { MockResponse.Builder().body(Buffer().write(it)).build() } ?: MockResponse(code = 404)
            }
        }
        server.start()
        releaseUrl = server.url("/release/").toString()
        server.use { body() }
        return requested
    }

    /** 装好带 NPU 版的模型和 [runtimes] 并开启；cpuFiles 为 false 时只有 NPU 版的权重 */
    private fun npuTest(
        cpuFiles: Boolean = true,
        runtimes: List<KaraokeAcceleratorRuntime> = listOf(npuRuntime),
        body: suspend TestScope.(KaraokeController) -> Unit
    ) {
        accelerators = runtimes
        val hash = sha256(ByteArray(7))
        File(root, "models").mkdirs()
        npuWeights(ByteArray(7)).writeBytes(ByteArray(7))
        runtimes.forEach(::writeFakeRuntime)
        controllerTest(
            installed = true,
            npu = """{"file":"npu.gguf","size":7,"sha256":"$hash","memoryMb":470}""",
            cpuFiles = cpuFiles
        ) { controller ->
            controller.setEnabled(true)
            runCurrent()
            body(controller)
        }
    }

    private fun status(snapshot: KaraokeRuntimeSnapshot, progress: KaraokeStreamProgress?, wetSeen: Boolean = false) =
        karaokeStatusOf(snapshot, formatSupported = true, progress = progress, wetSeen = wetSeen).first

    /** 装好轻重两个模型，选中较重的并开启 */
    private fun heavyModelTest(body: suspend TestScope.(KaraokeController) -> Unit) =
        controllerTest(installed = true, withHeavy = true) { controller ->
            controller.updateSettings { it.copy(preferredModelId = "p") }
            controller.setEnabled(true)
            runCurrent()
            body(controller)
        }

    private fun controllerTest(
        installed: Boolean = false,
        withHeavy: Boolean = false,
        npu: String? = null,
        cpuFiles: Boolean = true,
        light: ByteArray? = null,
        profile: KaraokeDeviceProfile = profileOf("test"),
        body: suspend TestScope.(KaraokeController) -> Unit
    ) =
        runTest(UnconfinedTestDispatcher()) {
            if (installed) installFakeModel(withHeavy, npu)
            if (!cpuFiles) check(cpuWeights().delete())
            if (light != null) File(root, "manifest.json").run {
                writeText(readText().replace("\"size\":5,\"sha256\":\"${"ab".repeat(32)}\"", "\"size\":${light.size},\"sha256\":\"${sha256(light)}\""))
            }
            val store = KaraokeAssetStore(root, catalog)
            val downloader = KaraokeDownloader(OkHttpClient())
            val controller = KaraokeController(
                KaraokeEnvironment(
                    scope = controllerThread?.let(backgroundScope::plus) ?: backgroundScope,
                    ioDispatcher = if (ioRunsLater) StandardTestDispatcher(testScheduler) else UnconfinedTestDispatcher(testScheduler),
                    runtime = port,
                    runtimeStats = MutableStateFlow(KaraokeRuntimeStats()),
                    installer = releaseUrl?.let { KaraokeInstaller(store, downloader, ABI, accelerators, it) }
                        ?: KaraokeInstaller(store, downloader, ABI, accelerators),
                    background = BackgroundDownload(ModelDownload.VOCAL_SEPARATION, work) { false },
                    profile = profile,
                    guards = mapOf(NPU to KaraokeAcceleratorGuard(File(root, "npu-attempts")), GPU to KaraokeAcceleratorGuard(File(root, "gpu-attempts"))),
                    powerCondition = power,
                    storedSettings = storedSettings ?: stored,
                    saveSettings = { saved.value += it },
                    onEnabledChanged = { enabled ->
                        enabledChanges += enabled
                        if (enabled) whenEnabled() else power.value = KaraokePowerCondition()
                    },
                    onPcmDemandChanged = { pcmRefreshes++ }
                )
            )
            controller.start()
            runCurrent()
            body(controller)
        }

    // 总控只看文件是否齐全，内容的校验在安装和载入时进行
    private fun installFakeModel(withHeavy: Boolean, npu: String?) {
        File(root, "models").mkdirs()
        writeFakeRuntime()
        val hash = "ab".repeat(32)
        File(root, "models/${hash.take(12)}-m.pte").writeBytes(ByteArray(5))
        val heavyHash = "cd".repeat(32)
        if (withHeavy) File(root, "models/${heavyHash.take(12)}-p.pte").writeBytes(ByteArray(5))
        val heavy = """","gmacsPerSecond":4.6},{"id":"p","tier":"ultra","file":"p.pte","size":5,"sha256":"$heavyHash",""" +
            """"gmacsPerSecond":50.7,"memoryMb":900}]"""
        val manifest = manifestJson(hash, size = 5).let { if (npu == null) it else it.replace("\"}]", "\",\"npu\":$npu}]") }
        File(root, "manifest.json").writeText(if (withHeavy) manifest.replace("\"}]", heavy) else manifest)
    }

    private val catalog = KaraokeRuntimeCatalog("Features: fp asimd atomics")

    private fun writeFakeRuntime() {
        val runtime = File(root, "runtime/${KaraokeRuntimeCatalog.RUNTIME_ID}/$ABI").apply { mkdirs() }
        checkNotNull(catalog.librariesFor(ABI)).forEach { File(runtime, it.fileName).writeText("x") }
    }

    private fun writeFakeRuntime(accelerated: KaraokeAcceleratorRuntime) {
        val runtime = File(root, "runtime/${accelerated.id}/${accelerated.variant}").apply { mkdirs() }
        accelerated.libraries.forEach { File(runtime, it.fileName).writeText("x") }
    }

    private fun profileOf(chipset: String) = KaraokeDeviceProfile(List(8) { 2_800_000 }, 8, 8_000, chipset, ABI)

    private fun manifestJson(hash: String, size: Int): String =
        """{"schema":1,"runtime":{"id":"${KaraokeRuntimeCatalog.RUNTIME_ID}","packages":{}},""" +
            """"models":[{"id":"m","tier":"standard","file":"m.pte","size":$size,"sha256":"$hash"}]}"""

    /** 平时来一件做一件；holding 时先攒着，由测试决定先后 */
    private class HeldDispatcher : CoroutineDispatcher() {
        var holding = false
        val waiting = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (holding) waiting += block else block.run()
        }
    }

    private class FakePort : KaraokeRuntimePort {
        var last = KaraokeRuntimeSnapshot()
        var retries = 0
        var cleared = 0
        var onPublish: (KaraokeRuntimeSnapshot) -> Unit = {}
        lateinit var listener: KaraokeRuntimeEvents

        override fun publish(snapshot: KaraokeRuntimeSnapshot) {
            last = snapshot
            onPublish(snapshot)
        }

        override fun retryLoading() {
            retries++
        }

        override fun setEvents(events: KaraokeRuntimeEvents) {
            listener = events
        }

        override fun clearResults() {
            cleared++
        }
    }

    private companion object {
        const val ABI = "arm64-v8a"
        val LIGHT = ByteArray(9) { it.toByte() }
    }
}
