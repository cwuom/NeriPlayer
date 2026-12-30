package moe.ouom.neriplayer.ui.screen.mod.editor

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
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.ModHost
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.ModSessionVault
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.authoring.script.ScriptChange
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind
import moe.ouom.neriplayer.mod.authoring.icon.IconShape
import moe.ouom.neriplayer.mod.authoring.icon.ModIconChoice
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.createModManager
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.sandbox.ModSandboxService
import moe.ouom.neriplayer.mod.store.ModDrafts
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
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 编辑页从打开到保存，除了界面以外的全部。脚本不会真的运行 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModEditorPageStateTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    private lateinit var manager: ModManager
    private lateinit var editor: ModEditorViewModel
    private lateinit var page: ModEditorPageState
    private val source = "/**\n * @neri 1\n * @id com.example.words\n * @name Words\n * @permission ui.toast\n */\nneri.ui.toast('hi')\n"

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

    /** 文件读写在别的线程上，主线程要不停地处理送回来的结果 */
    private fun await(what: String, condition: () -> Boolean) {
        repeat(400) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            if (condition()) return
            Thread.sleep(5)
        }
        throw AssertionError("never happened: $what")
    }

    private val view get() = checkNotNull(page.view)
    private val input get() = (view.getChildAt(0) as ViewGroup).getChildAt(0) as EditText

    private fun showCode() {
        await("a session") { editor.session.value != null }
        page = ModEditorPageState(editor)
        val created = ModCodeView(controller.get(), page)
        page.attach(created)
        controller.get().setContentView(created)
        created.load(editor.session.value!!.source)
        analyse()
    }

    private fun analyse() {
        await("the analysis") { editor.code.glance?.revision == view.revision }
        editor.code.glance?.let { view.show(it.result, it.revision) }
    }

    private fun press(code: Int, meta: Int = 0) = page.onKey(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))

    private fun install() {
        editor.create("Words", ModPackage.ofScript(source))
        showCode()
        page.save()
        await("the question") { editor.consent.value != null }
        editor.confirm(editor.consent.value!!, setOf(ModPermission.Toast))
        await("the installation") { manager.find("com.example.words") != null && !editor.saving.value }
    }

    @Test
    fun aNewModIsKeptAsADraftUntilItIsInstalled() {
        editor.create("Words", ModPackage.ofScript(source))
        showCode()
        assertEquals(CoreCommonR.string.mod_editor_not_installed, editorStatus(editor.session.value!!, dirty = false))
        view.insert("// ")
        assertTrue(editor.dirty.value)
        page.back()
        assertEquals("unsaved words are not thrown away silently", ModEditorDialog.Leave, page.dialog)
        editor.close(keepDraft = true)
        await("the draft") { editor.unfinished.value.isNotEmpty() }
        assertNull(editor.session.value)

        editor.resume(editor.unfinished.value.single())
        showCode()
        assertTrue(view.source.startsWith("// /**") || view.source.contains("// "))
        editor.close(keepDraft = false)
        await("nothing left") { editor.unfinished.value.isEmpty() }
    }

    @Test
    fun savingInstallsAndAsksOnlyWhenSomethingNewIsWanted() {
        install()
        assertEquals("com.example.words", editor.session.value!!.modId)
        assertNull(editorStatus(editor.session.value!!, dirty = false))
        assertEquals(CoreCommonR.string.mod_editor_unsaved, editorStatus(editor.session.value!!, dirty = true))
        assertFalse(editor.dirty.value)

        page.edit { text, _, _ -> ScriptChange(text.length, text.length, "const a = 1\n", text.length) }
        page.save()
        await("the second save") { !editor.dirty.value && !editor.saving.value }
        assertNull("the same permissions need no answer", editor.consent.value)
        assertTrue(runBlocking { manager.source("com.example.words") }.endsWith("const a = 1\n"))

        page.replaceAll("no manifest")
        page.save()
        await("the error") { editor.notice.value != null }
        assertEquals(1, editor.notice.value!!.line)
        assertTrue(editor.notice.value!!.isError)
        val load = editor.session.value!!.load
        editor.revert()
        await("the old source") { editor.session.value!!.load != load }
        assertTrue(editor.session.value!!.source.endsWith("const a = 1\n"))
    }

    /** 每一步都赶在上一份草稿写完之前 */
    @Test
    fun aDiscardedDraftStaysDiscarded() {
        install()
        repeat(20) { round ->
            runBlocking { page.replaceAll(source + "// $round\n") }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
            val load = editor.session.value!!.load
            editor.revert()
            await("the old source") { editor.session.value!!.load != load }
            view.load(editor.session.value!!.source)
        }
        page.replaceAll(source + "// kept\n")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
        page.replaceAll(source + "// last\n")
        editor.close(keepDraft = true)
        val drafts = ModDrafts(folder.root)
        await("the last words") { drafts.read("com.example.words")?.endsWith("// last\n") == true }
        editor.open(checkNotNull(manager.find("com.example.words")))
        await("a session") { editor.session.value != null }
        editor.close(keepDraft = false)
        // 有的系统删不掉正被打开的文件，所以只看它还在不在，不去读
        await("nothing left") { folder.root.list().orEmpty().none { it.startsWith("com.example.words") } }
    }

    @Test
    fun changesMadeElsewhereArrive() {
        install()
        val load = editor.session.value!!.load
        fun writeElsewhere(text: String) {
            val preview = manager.inspectEdit("com.example.words", text)
            runBlocking { manager.install(preview, setOf(ModPermission.Toast)) }
        }
        writeElsewhere(source + "// from a computer\n")
        await("the new source") { editor.session.value!!.load != load }
        assertTrue(editor.session.value!!.source.endsWith("// from a computer\n"))
        assertFalse(editor.notice.value!!.isError)

        page.replaceAll(source + "// mine\n")
        writeElsewhere(source + "// theirs\n")
        await("a warning") { editor.notice.value?.isError == true }
        assertTrue("my own words stay", view.source.endsWith("// mine\n"))
    }

    @Test
    fun theKeyboardDoesWhatEditorsDo() {
        editor.create("Words", ModPackage.ofScript(source))
        showCode()
        input.requestFocus()
        input.setSelection(source.indexOf("neri.ui"))
        val control = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        assertTrue(press(KeyEvent.KEYCODE_SLASH, control))
        assertTrue("// neri.ui.toast('hi')" in view.source)
        press(KeyEvent.KEYCODE_SLASH, control)
        press(KeyEvent.KEYCODE_D, control)
        assertEquals(2, view.source.split("neri.ui.toast").size - 1)
        press(KeyEvent.KEYCODE_K, control or KeyEvent.META_SHIFT_ON)
        assertEquals(source, view.source)
        press(KeyEvent.KEYCODE_TAB)
        press(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON)
        press(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.META_ALT_ON)
        press(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.META_ALT_ON)
        assertEquals(source, view.source)
        press(KeyEvent.KEYCODE_EQUALS, control)
        assertEquals(14f, page.textSize, 0f)
        press(KeyEvent.KEYCODE_MINUS, control)
        page.onZoomed(10f, 0f)
        assertEquals("not larger than useful", 24f, editor.textSize, 0f)
        press(KeyEvent.KEYCODE_F, control)
        assertTrue(page.find.open)
        press(KeyEvent.KEYCODE_G, control)
        assertEquals(":", page.find.query.text)
        press(KeyEvent.KEYCODE_H, control)
        assertTrue(page.find.replacing)
        assertTrue(press(KeyEvent.KEYCODE_ESCAPE))
        assertFalse(page.find.open)
        assertFalse("letters are left to the text field", press(KeyEvent.KEYCODE_A))
        assertFalse(press(KeyEvent.KEYCODE_ESCAPE))
    }

    @Test
    fun suggestionsAndHintsFollowTheCaret() {
        editor.create("Words", ModPackage.ofScript(source))
        showCode()
        input.requestFocus()
        page.popup = true
        input.setSelection(view.source.length)
        view.insert("neri.st")
        await("suggestions") { editor.code.suggestions.isNotEmpty() }
        val first = editor.code.suggestions.first()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(0, page.chosen)
        press(KeyEvent.KEYCODE_ENTER)
        assertTrue(view.source.endsWith(first.text))

        // 光标停在一个词的中间，整个词都要换掉；Shift+Tab 仍然只管缩进
        page.replaceAll("neri.ui.toast('hi')")
        input.setSelection("neri.ui.to".length)
        page.suggest()
        await("suggestions inside a word") { editor.code.suggestedAt == view.revision to input.selectionStart }
        page.popup = true
        press(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON)
        assertEquals("neri.ui.toast('hi')", view.source)
        val inside = editor.code.suggestions.first { it.label == "toast" }
        page.accept(inside)
        assertTrue(view.source, view.source.startsWith("neri.ui.toast(") && "toastast" !in view.source)
        page.accept(inside)
        page.replaceAll(source)
        analyse()

        input.setSelection(view.source.indexOf("'hi'") + 1)
        analyse()
        assertEquals("neri.ui.toast", page.hint?.entry?.name)
        input.setSelection(0)
        assertNull(page.hint)
        page.suggest()
        press(KeyEvent.KEYCODE_ESCAPE)
        page.back()
        assertNotNull(page.dialog)
    }

    @Test
    fun problemsAreFixedAndIconsArePutInPlace() {
        editor.create("Words", ModPackage.ofScript(source.replace(" * @permission ui.toast\n", "")))
        showCode()
        await("the problem") { editor.code.problems.isNotEmpty() }
        val problem = editor.code.problems.first { it.kind == ScriptProblemKind.MissingPermission }
        assertEquals(problem, mostRelevant(editor.code.problems, problem.line))
        assertEquals(setOf(problem.line - 1), problemMarks(listOf(problem)).keys)
        page.fix(problem)
        assertTrue("@permission ui.toast" in view.source)

        val square = "M2 2h20v20h-20Z"
        val icon = ModIconChoice(listOf(IconShape(square)))
        assertTrue(page.placeIcon(ModIconTarget.Own, square, icon))
        assertTrue("@icon $square" in view.source)
        assertTrue(page.placeIcon(ModIconTarget.All[1], square, icon))
        assertTrue("neri.ui.icon('nav.home'" in view.source)
        page.replaceAll("const a = 1")
        assertFalse(page.placeIcon(ModIconTarget.Own, square, icon))
        assertFalse(page.canPlaceIcon)
    }

    @Test
    fun thePanelsToggle() {
        editor.create("Words", ModPackage.ofScript(source))
        showCode()
        page.toggle(ModPanel.Run)
        page.toggle(ModPanel.Guide)
        assertEquals(ModPanel.Guide, page.panel)
        page.toggle(ModPanel.Guide)
        assertNull(page.panel)
        page.showLine(3)
        await("line 3") { page.place.first == 3 }
        input.setSelection(5)
        page.detach(view)
        assertEquals(5, editor.files.place("mod.js")!!.caret)
        assertEquals(source, editor.files.content.script)
        page.back()
        assertNull("nothing was changed", editor.session.value)
    }
}
