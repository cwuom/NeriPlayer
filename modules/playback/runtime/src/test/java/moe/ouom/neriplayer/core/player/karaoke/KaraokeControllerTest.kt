package moe.ouom.neriplayer.core.player.karaoke

import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDownloader
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeImportSource
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstaller
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNpuCatalog
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNpuGuard
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRuntimeCatalog
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerCondition
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokeStreamProgress
import moe.ouom.neriplayer.core.player.karaoke.engine.MixGains
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeCompute
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeEngineStatus
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeFallback
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallFailure
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeMixPreset
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeNpuIssue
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
    private val saved = MutableStateFlow<List<String>>(emptyList())
    private val enabledChanges = ArrayList<Boolean>()
    private var pcmRefreshes = 0
    private lateinit var root: File

    /** 不为空时表示这台设备能用 NPU */
    private var npuArchitecture: String? = null

    /** 读写文件的任务排到后面执行，用来检查先后顺序 */
    private var ioRunsLater = false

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
        assertEquals(KaraokeEngineStatus.ACTIVE, status(level, dry))
        assertEquals(
            KaraokeEngineStatus.BLOCKED to KaraokeBlocker.UNSUPPORTED_FORMAT,
            karaokeStatusOf(snapshot, formatSupported = false, progress = null, wetSeen = false)
        )
    }

    @Test
    fun `the npu version is used by default and the choice can be changed while playing`() = npuTest { controller ->
        assertTrue(controller.state.value.npu.active)
        assertEquals("npu.gguf", port.last.model?.npu?.file?.name?.substringAfter('-'))
        assertEquals(470, port.last.model?.workingMemoryMb)
        assertEquals(1, port.last.threads)

        controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }

        assertNull(port.last.model?.npu)
        assertFalse(controller.state.value.npu.active)
        controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
        assertTrue(controller.state.value.npu.active)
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
        assertNotNull(port.last.model?.npu)
    }

    @Test
    fun `karaoke moves to the cpu when the npu fails and tries again only when asked`() = npuTest { controller ->
        port.listener.onNpuUnavailable(modelInUse(), KaraokeNpuIssue.FAILED)
        runCurrent()

        assertEquals("m", port.last.model?.id)
        assertNull(port.last.model?.npu)
        assertNull(port.last.blocker)
        assertEquals(KaraokeNpuIssue.FAILED, controller.state.value.npu.issue)
        controller.updateSettings { it.copy(vocalLevel = 0.4f) }
        assertNull(port.last.model?.npu)

        controller.retryNpu()

        assertNull(controller.state.value.npu.issue)
        assertTrue(controller.state.value.npu.active)
    }

    @Test
    fun `an npu that closed the app before is not used after a restart`() {
        repeat(2) { KaraokeNpuGuard(File(root, "npu-attempts")).begin() }

        npuTest { controller ->
            assertEquals(KaraokeNpuIssue.FAILED, controller.state.value.npu.issue)
            assertNull(port.last.model?.npu)
            assertTrue(controller.state.value.enabled)
        }
    }

    @Test
    fun `earlier npu crashes are forgotten before the npu is tried again`() {
        val attempts = File(root, "npu-attempts")
        val guard = KaraokeNpuGuard(attempts)
        repeat(2) { guard.begin() }
        ioRunsLater = true

        npuTest { controller ->
            // 推理线程一看到要用 NPU，就会记下新的一次尝试
            port.onPublish = { if (it.model?.npu != null) guard.begin() }

            controller.retryNpu()
            controller.retryNpu()
            runCurrent()

            assertTrue(controller.state.value.npu.active)
            assertEquals("1", attempts.readText())
        }
    }

    @Test
    fun `importing or installing other files keeps an npu that closed the app blocked`() {
        val attempts = File(root, "npu-attempts")
        repeat(2) { KaraokeNpuGuard(attempts).begin() }

        npuTest { controller ->
            val manifest = File(root, "manifest.json").readText()
            controller.importFiles(listOf(KaraokeImportSource { manifest.byteInputStream() }), thenEnable = true)
            controller.state.first { !it.install.busy }
            runCurrent()

            assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
            assertEquals(KaraokeNpuIssue.FAILED, controller.state.value.npu.issue)
            assertNull(port.last.model?.npu)
            assertEquals("2", attempts.readText())
        }
    }

    @Test
    fun `only choosing the processor again retries an npu that closed the app`() {
        val attempts = File(root, "npu-attempts")
        repeat(2) { KaraokeNpuGuard(attempts).begin() }

        npuTest { controller ->
            controller.updateSettings { it.copy(performanceMode = KaraokePerformanceMode.EFFICIENT) }
            runCurrent()
            assertEquals(KaraokeNpuIssue.FAILED, controller.state.value.npu.issue)
            assertEquals("2", attempts.readText())

            controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
            runCurrent()
            assertNull(controller.state.value.npu.issue)
            assertTrue(controller.state.value.npu.active)
            assertFalse(attempts.exists())
        }
    }

    @Test
    fun `an npu failure of a model that is no longer used keeps the current one on the npu`() = npuTest { controller ->
        port.listener.onNpuUnavailable(modelInUse().copy(id = "p"), KaraokeNpuIssue.FAILED)
        runCurrent()

        assertNull(controller.state.value.npu.issue)
        assertTrue(controller.state.value.npu.active)
    }

    @Test
    fun `a late failure of replaced weights or of the other processor does not count against the files in use`() =
        npuTest(cpuFiles = false) { controller ->
            val current = modelInUse()
            val retries = port.retries

            port.listener.onNpuUnavailable(current.copy(npu = current.npu?.copy(file = File(root, "models/old.gguf"))), KaraokeNpuIssue.FAILED)
            port.listener.onLoadFailed(current.weights)
            runCurrent()

            assertNull(controller.state.value.npu.issue)
            assertTrue(controller.state.value.npu.active)
            assertNull(port.last.blocker)
            // 推理线程也要忘掉，否则以后换回那份文件时不会再试
            assertEquals(retries + 2, port.retries)
        }

    @Test
    fun `without the npu files or on another chip the cpu is used`() = controllerTest(installed = true) { controller ->
        controller.updateSettings { it.copy(compute = KaraokeCompute.NPU) }
        controller.setEnabled(true)

        assertFalse(controller.state.value.npu.supported)
        assertFalse(controller.state.value.npu.active)
        assertNull(port.last.model?.npu)
        assertNull(port.last.blocker)
    }

    @Test
    fun `a model with only its npu files is ready and keeps using the npu until the cpu files arrive`() = npuTest(cpuFiles = false) { controller ->
        assertTrue(controller.state.value.npu.active)
        assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
        assertEquals(0L, controller.state.value.pendingDownloadBytes)
        assertEquals(7L, controller.state.value.models.single().sizeBytes)

        controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }
        runCurrent()

        assertTrue(controller.state.value.npu.active)
        assertNull(port.last.blocker)
        assertEquals(KaraokeInstallState.NotInstalled, controller.state.value.install)
        assertEquals(5L, controller.state.value.pendingDownloadBytes)

        controller.updateSettings { it.copy(compute = KaraokeCompute.AUTO) }
        assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
        assertEquals(0L, controller.state.value.pendingDownloadBytes)
    }

    @Test
    fun `without the cpu files an npu failure asks for them and trying the npu again still works`() = npuTest(cpuFiles = false) { controller ->
        port.listener.onNpuUnavailable(modelInUse(), KaraokeNpuIssue.FAILED)
        runCurrent()

        assertFalse(controller.state.value.ready)
        assertTrue(controller.state.value.enabled)
        assertEquals(KaraokeBlocker.NOT_INSTALLED, port.last.blocker)
        assertEquals(KaraokeNpuIssue.FAILED, controller.state.value.npu.issue)
        assertEquals(KaraokeInstallState.NotInstalled, controller.state.value.install)
        assertEquals(5L, controller.state.value.pendingDownloadBytes)

        controller.retryNpu()
        runCurrent()

        assertTrue(controller.state.value.npu.active)
        assertNull(port.last.blocker)
        assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
    }

    @Test
    fun `after choosing the cpu without its files a failed npu can still be tried again`() = npuTest(cpuFiles = false) { controller ->
        controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }
        port.listener.onNpuUnavailable(modelInUse(), KaraokeNpuIssue.FAILED)
        runCurrent()
        assertFalse(controller.state.value.ready)
        // 面板靠它知道本机还有 NPU 版可以重试
        assertTrue(controller.state.value.models.single().installed)

        controller.retryNpu()
        runCurrent()

        assertTrue(controller.state.value.npu.active)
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

                assertTrue(controller.state.value.npu.active)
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
        assertTrue(controller.state.value.npu.active)

        controller.deleteModel("m2")
        controller.state.first { !it.models.single().installed }

        assertFalse(npuWeights(ByteArray(7)).exists())
        assertEquals(9L, controller.state.value.models.single().sizeBytes)
    }

    @Test
    fun `short memory on the npu does not ask for cpu files that need as much`() = npuTest(cpuFiles = false) { controller ->
        port.listener.onNpuUnavailable(modelInUse(), KaraokeNpuIssue.LOW_MEMORY)
        runCurrent()

        assertNull(controller.state.value.npu.issue)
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
        assertFalse(controller.state.value.models.single().downloadsNpu)
        assertTrue(controller.state.value.npu.active)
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
                assertTrue(controller.state.value.models.single().downloadsNpu)

                controller.install(thenEnable = true)
                controller.state.first { it.enabled && !it.install.busy }

                assertTrue(controller.state.value.npu.active)
                assertFalse(cpuWeights(sha256(cpu)).exists())

                controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }
                controller.state.first { it.pendingDownloadBytes == 5L }
                controller.install(thenEnable = false)
                controller.state.first { !it.npu.active && !it.install.busy }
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

                controller.installNpu()
                val request = work.started.single()
                assertTrue(request.npuOnly)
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
        npuArchitecture = "v81"
        writeFakeNpuRuntime()
        val npu = """{"file":"npu.gguf","size":7,"sha256":"${sha256(ByteArray(7))}","memoryMb":470}"""
        controllerTest(installed = true, npu = npu) { controller ->
            assertEquals(KaraokeInstallState.Installed, controller.downloads(ModelDownloadRequest()).first())
            assertEquals(KaraokeInstallState.NotInstalled, controller.downloads(ModelDownloadRequest(npuOnly = true)).first())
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
        npuArchitecture = "v81"
        writeFakeRuntime()
        writeFakeNpuRuntime()
        val cpu = ByteArray(5) { 7 }
        val npu = """"npu":{"file":"npu.gguf","size":7,"sha256":"${sha256(ByteArray(7))}"}"""
        val manifest = manifestJson(sha256(cpu), size = 5).replace("\"}]", "\",$npu}]")
        serveRelease(mapOf(KARAOKE_MANIFEST_NAME to manifest.toByteArray(), "m.pte" to cpu)) {
            controllerTest { controller ->
                controller.install(thenEnable = true)
                controller.state.first { it.install is KaraokeInstallState.Failed }

                assertFalse(controller.state.value.ready)
                assertTrue(controller.state.value.npu.offered)
                assertNull(controller.state.value.npu.issue)
                controller.updateSettings { it.copy(compute = KaraokeCompute.CPU) }
                controller.state.first { it.install == KaraokeInstallState.NotInstalled && it.pendingDownloadBytes == 5L }

                controller.install(thenEnable = true)
                controller.state.first { it.enabled && !it.install.busy }

                assertFalse(controller.state.value.npu.active)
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
                assertTrue(controller.state.value.npu.active)
                assertEquals(npuWeights(newer), port.last.model?.npu?.file)
                assertEquals(KaraokeInstallState.Installed, controller.state.value.install)
            }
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

    /** 装好带 NPU 版的模型并开启；cpuFiles 为 false 时只有 NPU 版 */
    private fun npuTest(cpuFiles: Boolean = true, body: suspend TestScope.(KaraokeController) -> Unit) {
        npuArchitecture = "v81"
        val hash = sha256(ByteArray(7))
        File(root, "models").mkdirs()
        npuWeights(ByteArray(7)).writeBytes(ByteArray(7))
        writeFakeNpuRuntime()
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
        profile: KaraokeDeviceProfile = KaraokeDeviceProfile(List(8) { 2_800_000 }, 8, 8_000, "test", ABI),
        body: suspend TestScope.(KaraokeController) -> Unit
    ) =
        runTest(UnconfinedTestDispatcher()) {
            if (installed) installFakeModel(withHeavy, npu)
            if (!cpuFiles) check(cpuWeights().delete())
            val store = KaraokeAssetStore(root, catalog)
            val downloader = KaraokeDownloader(OkHttpClient())
            val controller = KaraokeController(
                KaraokeEnvironment(
                    scope = backgroundScope,
                    ioDispatcher = if (ioRunsLater) StandardTestDispatcher(testScheduler) else UnconfinedTestDispatcher(testScheduler),
                    runtime = port,
                    runtimeStats = MutableStateFlow(KaraokeRuntimeStats()),
                    installer = releaseUrl?.let { KaraokeInstaller(store, downloader, ABI, npuArchitecture, it) }
                        ?: KaraokeInstaller(store, downloader, ABI, npuArchitecture),
                    background = BackgroundDownload(ModelDownload.VOCAL_SEPARATION, work) { false },
                    profile = profile,
                    npuGuard = KaraokeNpuGuard(File(root, "npu-attempts")),
                    powerCondition = power,
                    storedSettings = stored,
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

    private fun writeFakeNpuRuntime() {
        val runtime = File(root, "runtime/${KaraokeNpuCatalog.RUNTIME_ID}/v81").apply { mkdirs() }
        checkNotNull(KaraokeNpuCatalog.librariesFor("v81")).forEach { File(runtime, it.fileName).writeText("x") }
    }

    private fun manifestJson(hash: String, size: Int): String =
        """{"schema":1,"runtime":{"id":"${KaraokeRuntimeCatalog.RUNTIME_ID}","packages":{}},""" +
            """"models":[{"id":"m","tier":"standard","file":"m.pte","size":$size,"sha256":"$hash"}]}"""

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
    }
}
