package moe.ouom.neriplayer.ui.viewmodel.mod

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.mod.account.ModAccounts
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.invocation.Invocation
import org.mockito.stubbing.Answer

@OptIn(ExperimentalCoroutinesApi::class)
class ModLoginViewModelTest {
    private val calls = CopyOnWriteArrayList<String>()
    private var leaving: Continuation<Any?>? = null

    @Suppress("UNCHECKED_CAST")
    private val vm by lazy {
        ModLoginViewModel(mock(ModAccounts::class.java, Answer { call ->
            when (call.method.name) {
                "logout" -> {
                    calls += "logout"
                    // 继续执行的入口是编译器加上的参数，普通的参数表里没有它
                    leaving = (call as Invocation).rawArguments.last() as Continuation<Any?>
                    COROUTINE_SUSPENDED
                }
                "login" -> Unit.also { calls += "login" }
                else -> RETURNS_DEFAULTS.answer(call)
            }
        }))
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** 平台还没答完退出就登录新账号，晚到的那次退出会把新账号一起清掉 */
    @Test
    fun signingInWaitsForTheSignOutBeforeIt() {
        val code = ModPackage.ofScript("/**\n * @neri 1\n * @id com.example.radio\n * @name Radio\n */\n")
        val mod = InstalledMod(ModManifestParser.parse(code.script), sha256 = "")
        vm.logout(mod.id) {}
        vm.login(mod, emptyMap())
        assertEquals(listOf("logout"), calls)
        assertTrue(vm.state.value.busy)
        leaving!!.resume(Unit)
        assertEquals(listOf("logout", "login"), calls)
        assertTrue(vm.state.value.done)
    }

    @Test
    fun pressingSignOutTwiceSignsOutOnce() {
        vm.logout("a.b") {}
        vm.logout("a.b") {}
        assertEquals(listOf("logout"), calls)
        leaving!!.resume(Unit)
        vm.logout("a.b") {}
        assertEquals("a later one counts again", listOf("logout", "logout"), calls)
    }
}
