package moe.ouom.neriplayer.ui.viewmodel.mod

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.core.mod.ModScriptLoader
import moe.ouom.neriplayer.mod.ModInstallPreview
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer

@OptIn(ExperimentalCoroutinesApi::class)
class ModsViewModelTest {
    private val agreed = MutableSharedFlow<String>()
    private val code = ModPackage.ofScript("/**\n * @neri 1\n * @id com.example.radio\n * @name Radio\n * @permission network example.com\n * @permission player.read\n */\n")
    private val manifest = ModManifestParser.parse(code.script)
    private var preview = ModInstallPreview(manifest, code, installed = null)
    private val calls = CopyOnWriteArrayList<String>()
    private var saved = mapOf("a" to JsonPrimitive(false), "b" to JsonPrimitive(false))
    private var whileReading: () -> Unit = {}
    private val manager = mock(ModManager::class.java, Answer { call ->
        when (call.method.name) {
            "getMods" -> MutableStateFlow(emptyList<InstalledMod>())
            "getAgreedOptions" -> agreed
            "settings" -> saved.also { whileReading() }
            "inspect" -> preview
            "install" -> InstalledMod(preview.manifest, sha256 = "").also {
                calls += "install ticked=" + call.getArgument<Set<ModPermission>>(3).joinToString { permission -> permission.id }
            }
            "uninstall" -> Unit.also { calls += "uninstall ${call.getArgument<String>(0)}" }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })
    private val answered = CountDownLatch(1)
    private val loader = mock(ModScriptLoader::class.java, Answer { call ->
        if (call.method.name == "fromUrl") code.also { answered.await() } else RETURNS_DEFAULTS.answer(call)
    })
    private val vm by lazy { ModsViewModel(manager, loader) }

    private fun waitUntil(done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!done()) {
            assertTrue("took too long", System.nanoTime() < end)
            Thread.sleep(5)
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** 用户在询问里打开了 a，页面重新读设置，这时他又拨动了 b */
    @Test
    fun aChangeMadeWhileTheSettingsAreReadIsKept() = runBlocking {
        vm.loadSettings("a.b")
        assertEquals(saved, vm.settings.value)
        saved = mapOf("a" to JsonPrimitive(true), "b" to JsonPrimitive(false))
        whileReading = { vm.setSetting("a.b", "b", JsonPrimitive(true)) }
        agreed.emit("a.b")
        assertEquals(mapOf("a" to JsonPrimitive(true), "b" to JsonPrimitive(true)), vm.settings.value)
        whileReading = {}
        saved = mapOf("a" to JsonPrimitive(false), "b" to JsonPrimitive(false))
        agreed.emit("another.mod")
        assertEquals("only the mod on screen counts", JsonPrimitive(true), vm.settings.value["a"])
    }

    /** 返回以后才下载完，不能再跳出来盖住别的面板 */
    @Test
    fun aDownloadTheUserLeftShowsNothing() {
        vm.openUrl("https://example.com/radio.js")
        assertTrue(vm.busy.value)
        vm.cancelLoading()
        answered.countDown()
        waitUntil { !vm.busy.value }
        assertNull(vm.preview.value)
    }

    /** 正在下载的就是它自己的更新，卸载完不能又跳出来问要不要装 */
    @Test
    fun uninstallingStopsTheUpdateOfTheSameMod() {
        vm.checkUpdate(InstalledMod(manifest, sha256 = "old"))
        vm.uninstall(manifest.id)
        answered.countDown()
        waitUntil { calls.isNotEmpty() && !vm.busy.value }
        assertEquals(listOf("uninstall com.example.radio"), calls)
        assertNull(vm.preview.value)
    }

    /** 从更新提醒里打开链接下载时，读完才知道是谁 */
    @Test
    fun uninstallingAlsoStopsAnUpdateOpenedFromItsLink() {
        vm.openUrl("https://example.com/radio.js")
        vm.uninstall(manifest.id)
        answered.countDown()
        waitUntil { !vm.busy.value }
        assertNull(vm.preview.value)
        vm.openUrl("https://example.com/radio.js")
        waitUntil { vm.preview.value != null }
    }

    /** 卸载一个，不耽误正在下载的另一个 */
    @Test
    fun uninstallingLeavesTheDownloadOfAnotherModAlone() {
        vm.checkUpdate(InstalledMod(manifest, sha256 = "old"))
        vm.uninstall("another.mod")
        assertEquals("not kept waiting", listOf("uninstall another.mod"), calls)
        answered.countDown()
        waitUntil { !vm.busy.value }
        assertEquals(manifest.id, vm.preview.value?.manifest?.id)
    }

    /** 以前收回过联网，更新时又自己勾上，要在写进去的那一刻就算数 */
    @Test
    fun aPermissionTickedAgainDuringAnUpdateIsPassedOnAsTicked() {
        preview = ModInstallPreview(manifest, code, InstalledMod(manifest, sha256 = "old", grants = setOf(ModPermission.PlayerRead.id)))
        vm.install(preview, setOf(ModPermission.Network, ModPermission.PlayerRead))
        assertEquals(listOf("install ticked=${ModPermission.Network.id}"), calls)
        calls.clear()
        vm.install(preview, setOf(ModPermission.PlayerRead))
        assertEquals("nothing extra without a new tick", listOf("install ticked="), calls)
    }
}
