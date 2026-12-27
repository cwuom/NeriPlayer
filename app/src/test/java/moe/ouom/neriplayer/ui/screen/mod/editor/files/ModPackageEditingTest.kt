package moe.ouom.neriplayer.ui.screen.mod.editor.files

import android.app.Application
import android.content.ComponentName
import android.os.Looper
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.ModHost
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.ModSessionVault
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind
import moe.ouom.neriplayer.mod.authoring.script.SuggestionKind
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.createModManager
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.WorkingFile
import moe.ouom.neriplayer.mod.sandbox.ModSandboxService
import moe.ouom.neriplayer.mod.store.ModDrafts
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.mod.editor.ModCodeStack
import moe.ouom.neriplayer.ui.screen.mod.editor.ModCodeView
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorMessage
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorPageState
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.ModFileEntry
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_MOCKS
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 在编辑页里改由几个文件组成的模组。脚本不会真的运行 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModPackageEditingTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    private lateinit var manager: ModManager
    private lateinit var editor: ModEditorViewModel
    private lateinit var page: ModEditorPageState
    private val messages = ArrayList<ModEditorMessage>()
    private val header = "/**\n * @neri 1\n * @id com.example.pack\n * @name Pack\n */\n"
    private val entry = header + "import { load } from './lib/api.js'\nload()\n"
    private val library = "export const load = () => 1\nexport const save = () => 2\n"

    private fun pack(vararg more: Pair<String, String>) =
        ModPackage.of((mapOf("mod.js" to entry, "lib/api.js" to library, "assets/a.png" to "x") + more).mapValues { it.value.toByteArray() })

    @Before
    fun setUp() {
        shadowOf(context).declareComponentUnbindable(ComponentName(context, ModSandboxService::class.java))
        val host = ModHost("test", { "en" }, mock(ModHostServices::class.java, RETURNS_MOCKS), mock(ModSessionVault::class.java), OkHttpClient())
        manager = createModManager(context, scope, host).apply { load() }
        val authoring = ModAuthoring({ File("../np-submodule/NeriPlayer-Core/mod/assets/mod", it).readText() }, { "en" })
        editor = ModEditorViewModel(manager, authoring, ModDrafts(folder.root), ModTrials(manager))
    }

    @After
    fun tearDown() {
        controller.close()
        scope.cancel()
    }

    private fun await(what: String, condition: () -> Boolean) {
        repeat(400) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            if (condition()) return
            Thread.sleep(5)
        }
        throw AssertionError("never happened: $what")
    }

    private val view: ModCodeView get() = checkNotNull(page.view)
    private val input get() = (view.getChildAt(0) as ViewGroup).getChildAt(0) as EditText
    private val files get() = editor.files
    private fun text(path: String) = files.content.text(path).orEmpty()

    /** 和界面里一样：几个编辑框叠在一起，由页面切换 */
    private fun show() {
        await("a session") { editor.session.value != null }
        page = ModEditorPageState(editor)
        scope.launch { page.messages.collect { messages += it } }
        val stack = ModCodeStack(controller.get(), page)
        page.stack = stack
        controller.get().setContentView(stack)
        page.showSession()
        analyse()
    }

    private fun analyse() {
        await("the analysis") { editor.code.glance?.revision == view.revision }
        editor.code.glance?.let { view.show(it.result, it.revision) }
    }

    /** 查完问题以后，跳转要用的引用也有了 */
    private fun review() {
        await("the review") { editor.code.problemsRevision == view.revision && editor.code.links?.first == files.open }
        editor.code.glance?.let { view.show(it.result, it.revision) }
        page.onAnalysed()
    }

    private fun create(vararg more: Pair<String, String>) {
        editor.create("Pack", pack(*more))
        show()
    }

    private fun resource(message: ModEditorMessage) = (message.text as UiText.Resource).id

    @Test
    fun everyFileKeepsItsOwnWordsPlaceAndUndo() {
        create()
        val first = view
        page.openFile("lib/api.js")
        assertEquals(library, view.source)
        assertFalse("looking is not changing", editor.dirty.value)
        val second = view
        input.setSelection(library.length)
        view.insert("// more\n")
        assertTrue(editor.dirty.value)
        assertEquals(setOf("lib/api.js"), files.changed)
        page.openFile("mod.js")
        assertSame(first, view)
        assertEquals("mod.js", editor.session.value!!.path)
        input.setSelection(3)
        page.openFile("lib/api.js")
        assertSame("the text field was kept", second, view)
        view.undo()
        assertEquals(library, view.source)
        assertEquals(emptySet<String>(), files.changed)
        page.openFile("mod.js")
        assertEquals(3, input.selectionStart)
        assertEquals("still as it was", entry, view.source)
        assertEquals(listOf("mod.js", "lib/api.js"), files.recent)
        page.files.closeTab("mod.js")
        assertEquals("lib/api.js", files.open)
        assertSame(second, view)
    }

    /** 改了系统的字号或显示大小，界面会整个重建，ViewModel 还是原来那个 */
    @Test
    fun wordsTypedBeforeTheScreenWasRebuiltAreStillThere() {
        create()
        view.insert("// first\n")
        page.openFile("lib/api.js")
        view.insert("// second\n")
        val written = files.content
        checkNotNull(page.stack).release()
        show()
        assertEquals("// second\n$library", view.source)
        page.openFile("mod.js")
        assertEquals("// first\n$entry", view.source)
        assertTrue("nothing was written back", written.isSame(files.content))
        assertEquals(setOf("mod.js", "lib/api.js"), files.changed)
    }

    @Test
    fun manyOpenFilesDoNotPileUp() {
        create(*Array(12) { "lib/f$it.js" to "export const f$it = $it\n" })
        val first = view
        input.setSelection(7)
        repeat(12) { page.openFile("lib/f$it.js") }
        assertEquals("export const f11 = 11\n", view.source)
        page.openFile("mod.js")
        assertTrue("it was dropped and made again", view !== first)
        await("its place") { input.selectionStart == 7 }
        assertFalse(editor.dirty.value)
    }

    @Test
    fun renamingFollowsTheImports() {
        create("lib/other.js" to "import { save } from './api.js'\n")
        page.files.dialog = ModFileDialog.Rename("lib/api.js")
        page.files.rename("lib/api.js", "core/api.js")
        await("the new name") { "core/api.js" in files.content.paths }
        assertNull(page.files.dialog)
        assertTrue("'./core/api.js'" in view.source)
        assertEquals("import { save } from '../core/api.js'\n", text("lib/other.js"))
        assertEquals(CoreCommonR.string.mod_file_renamed, resource(messages.last()))
        view.undo()
        assertEquals("the open file can be undone", entry, view.source)

        page.openFile("core/api.js")
        page.files.rename("core/api.js", "api.js")
        await("the open file moves") { files.open == "api.js" }
        assertEquals("api.js", editor.session.value!!.path)
        assertEquals(library, view.source)
        view.insert("// here\n")
        assertTrue(text("api.js").startsWith("// here"))
        page.files.rename("mod.js", "x.js")
        assertTrue("the entry stays", "mod.js" in files.content.paths)
    }

    @Test
    fun aDeletedFileComesBack() {
        create()
        page.openFile("lib/api.js")
        page.files.delete("lib/api.js")
        assertEquals("mod.js", files.open)
        assertEquals(entry, view.source)
        assertFalse("lib/api.js" in files.content.paths)
        assertEquals(CoreCommonR.string.mod_file_deleted, resource(messages.last()))
        messages.last().onAction()
        assertEquals("lib/api.js", files.open)
        assertEquals(library, view.source)
        page.files.delete("mod.js")
        assertTrue("mod.js" in files.content.paths)
        page.files.duplicate("lib/api.js")
        assertEquals("lib/api-2.js", files.open)
        assertEquals(library, view.source)
    }

    @Test
    fun aScriptBecomesAPackageWithItsFirstFile() {
        editor.create("Pack", ModPackage.ofScript(header))
        show()
        assertTrue(page.files.canAdd)
        page.files.show()
        assertFalse("a single script has no list", page.files.sheet)
        page.files.add()
        assertEquals(ModFileDialog.Convert, page.files.dialog)
        page.files.convert()
        await("the next step") { page.files.dialog is ModFileDialog.New }
        assertTrue(files.isPackage)
        assertFalse(page.files.canAdd)
        page.files.create("lib/words.js")
        assertEquals("lib/words.js", files.open)
        assertTrue("export function words" in view.source)
        page.save()
        await("the question") { editor.consent.value != null }
        editor.confirm(editor.consent.value!!, emptySet())
        await("the installation") { manager.find("com.example.pack") != null && !editor.saving.value }
        assertFalse(editor.dirty.value)
        assertEquals(setOf("mod.js", "lib/words.js"), runBlocking { manager.code("com.example.pack") }.sizes.keys)
        assertEquals("the same file stays open", "lib/words.js", files.open)
        view.insert("// ")
        assertEquals(setOf("lib/words.js"), files.changed)
    }

    @Test
    fun aDraftHoldsEveryKindOfChange() {
        val preview = manager.inspect(pack("lib/old.js" to "export {}"))
        val mod = runBlocking { manager.install(preview, emptySet()) }
        editor.open(mod)
        show()
        page.openFile("lib/api.js")
        view.insert("// draft\n")
        page.files.delete("lib/old.js")
        page.files.accept(mapOf("assets/b.png" to WorkingFile(byteArrayOf(1, 2))))
        assertTrue("a picture is shown, not edited", page.files.dialog is ModFileDialog.Preview)
        editor.close(keepDraft = true)
        await("the draft") { ModDrafts(folder.root).open(mod.id)?.files?.size == 2 }
        editor.open(mod)
        show()
        assertEquals(setOf("mod.js", "lib/api.js", "assets/a.png", "assets/b.png"), files.content.paths)
        assertTrue(text("lib/api.js").startsWith("// draft"))
        assertEquals(CoreCommonR.string.mod_editor_draft_restored, (editor.notice.value!!.text as UiText.Resource).id)
        editor.revert()
        await("the installed files") { "lib/old.js" in files.content.paths }
        assertFalse(editor.dirty.value)
    }

    @Test
    fun aProblemInOneFileIsFixedInAnother() {
        create("lib/toast.js" to "export const hi = () => neri.ui.toast('hi')\n")
        page.openFile("lib/toast.js")
        await("the problem") { editor.code.problems.any { it.kind == ScriptProblemKind.MissingPermission } }
        val problem = editor.code.problems.first { it.kind == ScriptProblemKind.MissingPermission }
        assertEquals("lib/toast.js", problem.file)
        page.fix(problem)
        assertTrue("@permission ui.toast" in text("mod.js"))
        assertEquals("export const hi = () => neri.ui.toast('hi')\n", view.source)
        page.openFile("mod.js")
        view.undo()
        assertEquals("changed in its own text field", entry, text("mod.js"))
        page.showAt(ScriptPosition("lib/toast.js", 1), isProblem = true)
        assertEquals("lib/toast.js", files.open)
        page.goBack()
        assertEquals("mod.js", files.open)
        assertTrue(page.trail.isEmpty())
        page.showAt(ScriptPosition("assets/a.png", 1))
        assertTrue(page.files.dialog is ModFileDialog.Preview)
        page.showAt(ScriptPosition("gone.js", 1))
        assertEquals("mod.js", files.open)
    }

    @Test
    fun aSuggestionBringsItsImport() {
        create()
        input.requestFocus()
        input.setSelection(entry.length)
        view.insert("sav")
        await("the suggestion") { editor.code.suggestions.any { it.kind == SuggestionKind.Import } }
        page.accept(editor.code.suggestions.first { it.kind == SuggestionKind.Import })
        assertTrue(view.source, "import { load, save } from './lib/api.js'" in view.source && view.source.endsWith("\nsave"))
        assertEquals("the caret stays behind the name", view.source.length, input.selectionStart)
        view.undo()
        assertFalse("both are taken back at once", "save" in view.source)
    }

    @Test
    fun aNameLeadsToWhereItIsDefined() {
        create()
        input.setSelection(entry.lastIndexOf("load") + 1)
        review()
        assertEquals("lib/api.js", page.target?.file)
        val key = { code: Int, meta: Int -> page.onKey(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta)) }
        assertTrue(key(KeyEvent.KEYCODE_F12, 0))
        assertEquals("lib/api.js", files.open)
        assertTrue(key(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.META_ALT_ON))
        assertEquals("mod.js", files.open)
        assertTrue(key(KeyEvent.KEYCODE_P, KeyEvent.META_CTRL_ON))
        assertTrue(page.files.sheet)
        page.files.hide()
        page.files.fits = true
        page.files.show()
        assertFalse("the column is folded instead", page.files.sheet || page.files.docked)
    }

    @Test
    fun anAnswerWithSeveralFilesIsAppliedAtOnce() {
        create()
        assertFalse(page.receiveAnswer("nothing here"))
        assertTrue(page.receiveAnswer("```js mod.js\n${entry}// new\n```\n\n```js lib/more.js\nexport const more = 1\n```"))
        val answer = page.files.dialog as ModFileDialog.Answer
        page.files.accept(answer.files)
        assertTrue(view.source.endsWith("// new\n"))
        assertEquals("export const more = 1\n", text("lib/more.js"))
        assertEquals(CoreCommonR.string.mod_answer_done, resource(messages.last()))
        messages.last().onAction()
        assertEquals(entry, view.source)
        assertFalse("lib/more.js" in files.content.paths)
        page.openFile("lib/api.js")
        assertTrue(page.receiveAnswer("```js\n/* only this */\nexport const load = 1\n```"))
        assertEquals("a piece without a path is the open file", setOf("lib/api.js"), (page.files.dialog as ModFileDialog.Answer).files.keys)
    }

    @Test
    fun theCodeCanRefersToAFileWithOneTap() {
        create("lib/one.js" to "export const one = 1\n", "data/list.json" to "[]")
        assertTrue(page.files.canImport("lib/one.js") && !page.files.canImport("assets/a.png") && page.files.canInsert("assets/a.png"))
        page.files.insertImport("lib/one.js")
        assertTrue("import { one } from './lib/one.js'" in view.source)
        page.files.insertImport("lib/one.js")
        assertEquals(CoreCommonR.string.mod_file_imported, resource(messages.last()))
        input.setSelection(view.source.length)
        page.files.insertPath("assets/a.png")
        assertTrue(view.source.endsWith("'assets/a.png'"))
        assertEquals(listOf("lib/one.js"), fileRows(files.entries, "one", emptySet()).filterIsInstance<ModFileRow.File>().map { it.entry.path })
        val actions = fileActions("mod.js", page) {}.map { it.first }
        assertFalse(CoreCommonR.string.mod_file_delete in actions)
        assertTrue(CoreCommonR.string.mod_file_delete in fileActions("lib/one.js", page) {}.map { it.first })
    }

    @Test
    fun pickedFilesAskOnceBeforeReplacing() {
        create()
        page.files.receive(ModPickedFiles(mapOf("assets/a.png" to WorkingFile(byteArrayOf(9)), "lib/new.js" to WorkingFile("export {}")), listOf("x.exe")))
        val conflict = page.files.dialog as ModFileDialog.Conflict
        assertEquals(listOf("assets/a.png"), conflict.taken)
        assertEquals(CoreCommonR.string.mod_file_skipped, resource(messages.last()))
        page.files.accept(conflict.files, replace = false)
        assertEquals(1L, files.entries.first { it.path == "assets/a-2.png" }.size)
        assertEquals("x", text("assets/a.png"))
        page.files.receive(ModPickedFiles(mapOf("assets/a.png" to WorkingFile(byteArrayOf(9, 9))), emptyList()))
        page.files.accept((page.files.dialog as ModFileDialog.Conflict).files)
        assertEquals(2L, files.entries.first { it.path == "assets/a.png" }.size)
        page.files.paste(" ")
        assertEquals(CoreCommonR.string.mod_file_paste_empty, resource(messages.last()))
        page.files.paste("{}")
        assertEquals("{}", (page.files.dialog as ModFileDialog.New).text)
        assertEquals(files.content.sizes.size, files.entries.map(ModFileEntry::path).size)
        assertNotNull(page.export())
    }
}
