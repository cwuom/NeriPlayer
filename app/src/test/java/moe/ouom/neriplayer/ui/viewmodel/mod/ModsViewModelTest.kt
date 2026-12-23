package moe.ouom.neriplayer.ui.viewmodel.mod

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
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer

@OptIn(ExperimentalCoroutinesApi::class)
class ModsViewModelTest {
    private val agreed = MutableSharedFlow<String>()
    private var saved = mapOf("a" to JsonPrimitive(false), "b" to JsonPrimitive(false))
    private var whileReading: () -> Unit = {}
    private val manager = mock(ModManager::class.java, Answer { call ->
        when (call.method.name) {
            "getMods" -> MutableStateFlow(emptyList<InstalledMod>())
            "getAgreedOptions" -> agreed
            "settings" -> saved.also { whileReading() }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })
    private val vm by lazy { ModsViewModel(manager, mock(ModScriptLoader::class.java)) }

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
}
