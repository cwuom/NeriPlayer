package moe.ouom.neriplayer.ui.screen.mod.editor.files

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import moe.ouom.neriplayer.mod.ModHost
import moe.ouom.neriplayer.mod.ModSessionVault
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.createModManager
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.sandbox.ModSandboxService
import moe.ouom.neriplayer.mod.store.ModDrafts
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorPageState
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorViewModel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_MOCKS
import org.mockito.Mockito.mock
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 新建和改名时要填路径的弹窗 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS")
class ModFileDialogsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var editor: ModEditorViewModel
    private lateinit var page: ModEditorPageState

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context as Application).declareComponentUnbindable(ComponentName(context, ModSandboxService::class.java))
        val host = ModHost("test", { "en" }, mock(ModHostServices::class.java, RETURNS_MOCKS), mock(ModSessionVault::class.java), OkHttpClient())
        val manager = createModManager(context, scope, host).apply { load() }
        editor = ModEditorViewModel(
            manager, ModAuthoring({ File("../np-submodule/NeriPlayer-Core/mod/assets/mod", it).readText() }, { "en" }), ModDrafts(folder.root), ModTrials(manager)
        )
        page = ModEditorPageState(editor)
        val files = mapOf("mod.js" to "/**\n * @neri 1\n * @id a.b\n * @name Pack\n */\nimport './lib/api.js'\n", "lib/api.js" to "export const a = 1\n")
        editor.create("Pack", ModPackage.of(files.mapValues { it.value.toByteArray() }))
        await { editor.session.value != null }
    }

    @After
    fun tearDown() = scope.cancel()

    private fun await(condition: () -> Boolean) {
        repeat(400) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            if (condition()) return
            Thread.sleep(5)
        }
        throw AssertionError("it never happened")
    }

    private fun show(dialog: ModFileDialog) {
        page.files.dialog = dialog
        rule.setContent { MaterialTheme { ModFileDialogs(page) } }
    }

    private fun write(path: String) = rule.onNode(hasSetTextAction()).performTextReplacement(path)

    @Test
    fun aNewFileNeedsAFreeName() {
        show(ModFileDialog.New())
        rule.onNode(hasSetTextAction() and hasText("lib/api-2.js")).assertExists()
        write("lib/api")
        rule.onNodeWithText("This file already exists").assertExists()
        rule.onNodeWithText("Create").assertIsNotEnabled()
        write("lib/words")
        rule.onNodeWithText("lib/words.js").assertExists()
        rule.onNodeWithText("Create").assertIsEnabled()
        rule.onNodeWithText("Data").performClick()
        rule.onNode(hasSetTextAction() and hasText("data/list.json")).assertExists()
        rule.onNodeWithText("Create").performClick()
        rule.waitForIdle()
        assertNull(page.files.dialog)
        assertEquals("data/list.json", editor.files.open)
        assertEquals("{\n  \n}\n", editor.files.content.text("data/list.json"))
    }

    @Test
    fun aRenamedFileIsStillFound() {
        show(ModFileDialog.Rename("lib/api.js"))
        write("lib/data.png")
        rule.onNodeWithText("Rename").assertIsNotEnabled()
        write("net/api.js")
        rule.onNodeWithText("Rename").performClick()
        await { "net/api.js" in editor.files.content.paths }
        assertTrue(editor.files.content.script.endsWith("import './net/api.js'\n"))
    }
}
