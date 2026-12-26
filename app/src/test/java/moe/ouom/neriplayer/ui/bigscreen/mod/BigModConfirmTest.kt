package moe.ouom.neriplayer.ui.bigscreen.mod

import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.core.mod.ModScriptLoader
import moe.ouom.neriplayer.mod.ModInstallPreview
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.AppPlaybackActions
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelHost
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.BigNavigator
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.viewmodel.mod.ModsViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class BigModConfirmTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val script = "/**\n * @neri 1\n * @id com.example.radio\n * @name Night Radio\n * @permission network example.com\n * @permission player.read\n */\n"
    private val installs = ArrayList<Set<*>>()
    private val manager = mock(ModManager::class.java, Answer { call ->
        when (call.method.name) {
            "getMods" -> MutableStateFlow(emptyList<InstalledMod>())
            "getAgreedOptions" -> MutableSharedFlow<String>()
            "inspect" -> ModPackage.ofScript(script).let { ModInstallPreview(ModManifestParser.parse(it.script), it, installed = null) }
            "install" -> {
                installs += call.getArgument<Set<*>>(1)
                InstalledMod(call.getArgument<ModInstallPreview>(0).manifest, sha256 = "")
            }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })
    private val vm = ModsViewModel(manager, mock(ModScriptLoader::class.java))
    private val panels = BigPanelState()
    private val navigator = BigNavigator(mutableStateOf(BigSection.entries.first()))

    @Before
    fun useARemote() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    private fun sendFromThePhone(waiting: Boolean = true) {
        rule.setContent {
            val scope = rememberCoroutineScope()
            val screen = BigEnvironment(rule.activity, scope, navigator, panels, mock(AppPlaybackActions::class.java)) {}
            CompositionLocalProvider(LocalBigScreen provides screen) {
                BigPanelHost(panels) {
                    BigModConfirmHost(vm)
                    BigButton("Mods", {}, modifier = Modifier.testTag("mods"))
                }
            }
        }
        rule.runOnIdle {
            if (waiting) panels.show("Install") { BigButton("Load", {}) }
            vm.openBytes(script.toByteArray())
        }
        waitFor { !vm.busy.value }
        rule.waitForIdle()
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
        rule.waitForIdle()
    }

    /** 读模组在后台线程，读完要回主线程，这里替它把主线程的活跑掉 */
    private fun waitFor(condition: () -> Boolean) = rule.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun press(key: Key) {
        rule.onRoot().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    /** 等着读链接时多按的那一下，不能算同意 */
    @Test
    fun aPressLeftOverFromBeforeDoesNotInstall() {
        sendFromThePhone()
        press(Key.DirectionCenter)
        assertTrue(installs.isEmpty())
        assertEquals("com.example.radio", vm.preview.value?.manifest?.id)
        rule.mainClock.advanceTimeBy(1_200)
        press(Key.DirectionCenter)
        waitFor { installs.isNotEmpty() }
        assertEquals(listOf(setOf(ModPermission.Network, ModPermission.PlayerRead)), installs)
        assertNull(panels.content)
    }

    /** 按钮还没亮就按住，亮了才松手，也是没看清就按的 */
    @Test
    fun aPressHeldSinceBeforeTheButtonWasReadyDoesNotInstall() {
        sendFromThePhone()
        rule.onRoot().performKeyInput { keyDown(Key.DirectionCenter) }
        rule.mainClock.advanceTimeBy(1_500)
        rule.onRoot().performKeyInput { keyUp(Key.DirectionCenter) }
        rule.waitForIdle()
        assertTrue(installs.isEmpty())
        rule.mainClock.advanceTimeBy(1_200)
        press(Key.DirectionCenter)
        waitFor { installs.size == 1 }
    }

    /** 在上一页按住，按到确认页亮了才松手：遥控器会不停地发重复的按下，不能算新的一下 */
    @Test
    fun aPressHeldSinceThePageBeforeDoesNotInstall() {
        sendFromThePhone()
        rule.mainClock.advanceTimeBy(1_200)
        send(KeyEvent.ACTION_DOWN, repeat = 5)
        send(KeyEvent.ACTION_UP)
        assertTrue(installs.isEmpty())
        press(Key.DirectionCenter)
        waitFor { installs.size == 1 }
    }

    private fun send(action: Int, repeat: Int = 0) {
        rule.runOnIdle { rule.activity.window.decorView.dispatchKeyEvent(KeyEvent(0L, 0L, action, KeyEvent.KEYCODE_DPAD_CENTER, repeat)) }
        rule.waitForIdle()
    }

    /** 读完以前就退出来了，说明不想装，不能再跳出来 */
    @Test
    fun nothingPopsUpAfterThePanelWasClosed() {
        sendFromThePhone(waiting = false)
        assertNull(panels.content)
        assertNull(vm.preview.value)
        rule.onNodeWithText("Night Radio").assertDoesNotExist()
    }

    @Test
    fun leavingThePageInstallsNothing() {
        sendFromThePhone()
        rule.onNodeWithText("Night Radio").assertExists()
        rule.mainClock.advanceTimeBy(1_200)
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertNull(vm.preview.value)
        assertTrue(installs.isEmpty())
        rule.onNodeWithTag("mods").assertIsFocused()
    }
}
