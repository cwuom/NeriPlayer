package moe.ouom.neriplayer.ui.screen.mod.editor.files

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.mod.ModHost
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.ModSessionVault
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.createModManager
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.WorkingFile
import moe.ouom.neriplayer.mod.sandbox.ModSandboxService
import moe.ouom.neriplayer.mod.store.ModDrafts
import moe.ouom.neriplayer.ui.screen.mod.ModPackageBrowser
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorPage
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorPageState
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorViewModel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_MOCKS
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** 文件列表、标签和弹窗，从手机到平板 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModFilePanelTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var manager: ModManager
    private lateinit var editor: ModEditorViewModel
    private lateinit var page: ModEditorPageState
    private val entry = "/**\n * @neri 1\n * @id com.example.pack\n * @name Pack\n */\nimport './lib/api.js'\n"
    private val pack = ModPackage.of(
        mapOf("mod.js" to entry, "lib/api.js" to "export const a = 1\n", "i18n/en.json" to "{}").mapValues { it.value.toByteArray() } + ("assets/a.png" to picture())
    )

    private fun picture() = ByteArrayOutputStream().also { Bitmap.createBitmap(30, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    @Before
    fun setUp() {
        shadowOf(context).declareComponentUnbindable(ComponentName(context, ModSandboxService::class.java))
        val host = ModHost("test", { "en" }, mock(ModHostServices::class.java, RETURNS_MOCKS), mock(ModSessionVault::class.java), OkHttpClient())
        manager = createModManager(context, scope, host).apply { load() }
        val authoring = ModAuthoring({ File("../modules/mod/src/main/assets/mod", it).readText() }, { "en" })
        editor = ModEditorViewModel(manager, authoring, ModDrafts(folder.root), ModTrials(manager))
        page = ModEditorPageState(editor)
    }

    @After
    fun tearDown() = scope.cancel()

    private fun show(code: ModPackage = pack) {
        rule.setContent {
            val session by editor.session.collectAsStateWithLifecycle()
            NeriTheme(false, false, false, "4F6BED") {
                session?.let { ModEditorPage(it, page) }
                ModFileSheet(page)
                ModFileDialogs(page)
            }
        }
        // 装好的模组不显示引导，那一块要用到整个应用
        editor.open(runBlocking { manager.install(manager.inspect(code), emptySet()) })
        await { editor.session.value != null }
    }

    /** 后台做完的事要等主线程的队列跑一轮才看得到 */
    private fun await(condition: () -> Boolean) {
        repeat(400) {
            ShadowLooper.idleMainLooper()
            rule.waitForIdle()
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("it never happened")
    }

    private fun sees(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun tap(text: String) {
        rule.onAllNodes(hasText(text) and hasClickAction()).onLast().performClick()
        rule.waitForIdle()
    }

    @Test
    fun aPhoneShowsTheFilesInASheet() {
        show()
        rule.onNodeWithText("Files").assertDoesNotExist()
        tap("mod.js")
        rule.onNodeWithText("Files").assertIsDisplayed()
        rule.onNode(hasText("Files: 4", substring = true)).assertIsDisplayed()
        tap("i18n")
        assertEquals(setOf("i18n"), page.files.collapsed)
        rule.onNodeWithText("en.json").assertDoesNotExist()
        tap("api.js")
        assertEquals("lib/api.js", editor.files.open)
        assertFalse(page.files.sheet)
        rule.onNodeWithText("lib/api.js").assertIsDisplayed()
        assertEquals("export const a = 1\n", page.view?.source)
    }

    @Test
    fun aDeletedFileCanBeTakenBackFromTheSheet() {
        show()
        tap("mod.js")
        rule.onNodeWithContentDescription("More actions for api.js").performClick()
        rule.waitForIdle()
        tap("Delete")
        assertFalse("lib/api.js" in editor.files.content.paths)
        await { sees("Deleted lib/api.js") }
        tap("Undo")
        await { "lib/api.js" in editor.files.content.paths }
    }

    @Test
    fun aNewFileNeedsAFreeName() {
        show()
        rule.runOnIdle { page.files.add() }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).performTextReplacement("lib/api")
        rule.onNodeWithText("This file already exists").assertIsDisplayed()
        rule.onNodeWithText("Create").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextReplacement("lib/words")
        rule.onNodeWithText("lib/words.js").assertIsDisplayed()
        rule.onNodeWithText("Create").assertIsEnabled()
        rule.onNode(hasText("Data") and isSelectable()).performClick()
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and hasText("data/list.json")).assertExists()
        tap("Create")
        assertEquals("data/list.json", editor.files.open)
        assertEquals("{\n  \n}\n", page.view?.source)
    }

    @Test
    fun picturesAreShownInsteadOfEdited() {
        show()
        rule.runOnIdle { page.files.open("assets/a.png") }
        await { rule.onAllNodes(hasText("30 × 20", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("mod.js", editor.files.open)
    }

    @Test
    fun anAnswerIsShownBeforeItIsUsed() {
        show()
        rule.runOnIdle { page.receiveAnswer("```js mod.js\n${entry}hello()\n```\n```js lib/b.js\nexport {}\n```") }
        await { sees("lib/b.js") }
        rule.onNodeWithText("New").assertIsDisplayed()
        rule.onAllNodes(hasText("mod.js") and hasClickAction()).onLast().performClick()
        await { sees("hello()") }
        rule.onNodeWithContentDescription("lib/b.js").performClick()
        tap("Apply")
        assertTrue(editor.files.content.script.endsWith("hello()\n"))
        assertFalse("it was left out", "lib/b.js" in editor.files.content.paths)
    }

    @Test
    @Config(qualifiers = "en-rUS-w1280dp-h800dp")
    fun aTabletKeepsTheFilesBesideTheCode() {
        show()
        rule.onNodeWithText("Files").assertIsDisplayed()
        assertTrue(page.files.fits)
        tap("api.js")
        assertEquals("lib/api.js", editor.files.open)
        assertFalse(page.files.sheet)
        val tabs = rule.onAllNodes(SemanticsMatcher("a tab") { it.config.getOrNull(SemanticsProperties.Role) == Role.Tab })
        assertEquals(2, tabs.fetchSemanticsNodes().size)
        tabs.onLast().assertIsSelected()
        tabs.onFirst().performClick()
        rule.waitForIdle()
        assertEquals("mod.js", editor.files.open)
        rule.onNodeWithContentDescription("Close api.js").performClick()
        rule.waitForIdle()
        assertEquals(listOf("mod.js"), editor.files.recent)
        rule.runOnIdle { page.files.show() }
        rule.waitForIdle()
        rule.onNodeWithText("Files").assertDoesNotExist()
    }

    @Test
    fun aSingleScriptLooksAsBefore() {
        show(ModPackage.ofScript(entry.substringBefore("import")))
        rule.onNodeWithText("Pack").assertIsDisplayed()
        rule.onNodeWithText("mod.js").assertDoesNotExist()
        rule.onNodeWithContentDescription("More").performClick()
        rule.waitForIdle()
        tap("Add a file")
        rule.onAllNodes(hasText("Turn into a package")).onFirst().assertIsDisplayed()
        assertEquals(ModFileDialog.Convert, page.files.dialog)
    }

    @Test
    fun theInstalledFilesCanBeLookedThrough() {
        rule.setContent { NeriTheme(false, false, false, "4F6BED") { ModPackageBrowser(pack, "4 files") {} } }
        rule.waitForIdle()
        rule.onNodeWithText("4 files").assertIsDisplayed()
        tap("api.js")
        await { sees("export const a = 1") }
        assertNull(editor.session.value)
        assertNotNull(decodePicture(pack.read("assets/a.png")!!))
        assertNull(decodePicture(WorkingFile("no picture").bytes))
    }
}
