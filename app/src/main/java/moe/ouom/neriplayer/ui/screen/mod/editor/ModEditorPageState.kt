package moe.ouom.neriplayer.ui.screen.mod.editor

import android.view.KeyEvent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.authoring.script.ScriptChange
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdit
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdits
import moe.ouom.neriplayer.mod.authoring.script.ScriptHint
import moe.ouom.neriplayer.mod.authoring.script.ScriptHints
import moe.ouom.neriplayer.mod.authoring.project.ScriptJumps
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.script.ScriptSuggestion
import moe.ouom.neriplayer.mod.authoring.project.ScriptTarget
import moe.ouom.neriplayer.mod.authoring.project.extractFiles
import moe.ouom.neriplayer.mod.authoring.extractScript
import moe.ouom.neriplayer.mod.authoring.icon.ModIconChoice
import moe.ouom.neriplayer.mod.authoring.icon.ScriptIcons
import moe.ouom.neriplayer.mod.engine.ScriptPosition
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.WorkingFile
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.screen.mod.editor.files.ModExport
import moe.ouom.neriplayer.ui.screen.mod.editor.files.ModFileDialog
import moe.ouom.neriplayer.ui.screen.mod.editor.files.ModFilesState
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorViewModel

internal enum class ModPanel(val title: Int) {
    Guide(CoreCommonR.string.mod_panel_guide),
    Problems(CoreCommonR.string.mod_panel_problems),
    Run(CoreCommonR.string.mod_panel_run),
    Logs(CoreCommonR.string.mod_logs),
    Reference(CoreCommonR.string.mod_panel_reference),
    Icons(CoreCommonR.string.mod_panel_icons),
    Outline(CoreCommonR.string.mod_panel_outline)
}

internal enum class ModEditorDialog { Leave, Assistant, Revert }

/** 显示一会儿就消失的提示 */
internal class ModEditorMessage(val text: UiText, val action: Int?, val onAction: () -> Unit)

/** 编辑页自己的状态：打开了哪个面板、查找、补全选中了第几条。代码内容在 [ModCodeView] 里，分析结果在 [ModEditorViewModel] 里 */
@Stable
internal class ModEditorPageState(val viewModel: ModEditorViewModel) : ModCodeEvents {
    var view by mutableStateOf<ModCodeView?>(null)

    /** 几个文件的编辑框都在里面，[view] 是正在看的那个 */
    var stack: ModCodeStack? = null
    val files = ModFilesState(this)

    /** 全屏的编辑页盖住了应用平时显示提示的地方，所以自己有一个 */
    val snackbar = SnackbarHostState()
    private val messageQueue = Channel<ModEditorMessage>(Channel.BUFFERED)
    val messages = messageQueue.receiveAsFlow()
    var panel by mutableStateOf<ModPanel?>(null)
    var dialog by mutableStateOf<ModEditorDialog?>(null)

    /** 正在试看的页面 */
    var preview by mutableStateOf<ModPageLink?>(null)
    var focused by mutableStateOf(false)
        private set

    /** 补全列表显示在光标旁边，否则显示在键盘上方的一条 */
    var popup by mutableStateOf(false)
    var chosen by mutableIntStateOf(0)
    var textSize by mutableFloatStateOf(viewModel.textSize)
        private set

    /** 光标外面是哪个接口的括号，不在括号里时为空 */
    var hint by mutableStateOf<ScriptHint?>(null)
        private set

    /** 光标在第几行第几列 */
    var place by mutableStateOf(1 to 1)
        private set

    /** 光标处说的是另一个文件里的内容，可以跳过去 */
    var target by mutableStateOf<ScriptTarget?>(null)
        private set

    /** 跳走之前在哪里，最近的在最后 */
    var trail by mutableStateOf<List<ScriptPosition>>(emptyList())
        private set
    val find = ModFindState()
    var iconTarget by mutableStateOf(ModIconTarget.Own)

    /** 上一次没写进去是因为没有清单 */
    var canPlaceIcon by mutableStateOf(true)
        private set

    /** 做完以后说一声。[action] 是可以接着做的事，例如撤销 */
    fun tell(text: UiText, action: Int? = null, onAction: () -> Unit = {}) {
        messageQueue.trySend(ModEditorMessage(text, action, onAction))
    }

    // ---------- 编辑框的消息 ----------

    override fun onEdited(revision: Int, text: String, caret: Int) {
        chosen = 0
        viewModel.edited(revision, text, caret)
        updatePlace()
    }

    override fun onCaretMoved() {
        viewModel.code.dismissSuggestions()
        updatePlace()
    }

    override fun onScrolled() {
        if (popup) viewModel.code.dismissSuggestions()
    }

    override fun onFocusChanged(focused: Boolean) {
        this.focused = focused
        if (!focused) viewModel.code.dismissSuggestions()
    }

    override fun onAnalysed() {
        val api = viewModel.code.reference?.api ?: return
        val files = viewModel.files
        val links = viewModel.code.links?.takeIf { it.first == files.open && files.isPackage }?.second
        view?.readAnalysed { text, tokens, caret ->
            hint = ScriptHints.at(text, tokens, caret, api)
            target = links?.let { ScriptJumps.at(text, tokens, it, caret, files.open, files.content.paths) }
        }
    }

    override fun onZoomed(by: Float, at: Float) = showTextSize(textSize * by, at)

    override fun onKey(event: KeyEvent): Boolean = ModCodeKeys.handle(event, this)

    private fun updatePlace() {
        view?.let { place = it.caretPlace() }
        onAnalysed()
    }

    // ---------- 动作 ----------

    fun attach(created: ModCodeView) {
        view = created
        created.setCodeSize(textSize)
    }

    /** 界面要重建了，位置交给 ViewModel 保管。内容一直都在它那里 */
    fun detach(released: ModCodeView) {
        keepPlace(viewModel.files.open, released.position)
        if (view === released) view = null
    }

    fun keepPlace(path: String, position: ModCodePosition) = viewModel.files.keep(path, position.toPlace())

    /** 切回一个还留着的编辑框。它的内容没有变，旁边的文件可能变了 */
    fun onReturned(editor: ModCodeView, typing: Boolean) {
        viewModel.look(editor.revision, caret = -1)
        if (typing) editor.focusCode(showKeyboard = false)
        updatePlace()
    }

    fun save() {
        if (view != null) viewModel.save()
    }

    // ---------- 几个文件 ----------

    /** 换到另一个文件，光标在上次离开的地方 */
    fun openFile(path: String) {
        viewModel.show(path)
        hint = null
        target = null
        showSession()
        if (find.open) closeFind()
    }

    /** 编辑框马上换成 ViewModel 里的那个文件，不等界面下一次刷新 */
    fun showSession() {
        viewModel.session.value?.let { stack?.show(it) }
    }

    /** 报错、日志和问题里写着的位置。看不了的文件留在原处 */
    fun showAt(at: ScriptPosition, isProblem: Boolean = false) {
        if (at.file == viewModel.files.open) return showLine(at.line, isProblem)
        val from = ScriptPosition(viewModel.files.open, place.first)
        if (!files.open(at.file)) return
        trail = (trail + from).takeLast(MAX_TRAIL)
        showLine(at.line, isProblem)
    }

    fun followTarget() {
        val found = target ?: return
        showAt(ScriptPosition(found.file, ScriptJumps.lineOf(viewModel.files.content.text(found.file).orEmpty(), found.name)))
    }

    /** 回到跳走之前的地方 */
    fun goBack() {
        val at = trail.lastOrNull() ?: return
        val rest = trail.dropLast(1)
        showAt(at)
        trail = rest
    }

    /** 改 [path] 里的几处。编辑框还留着的可以撤销，没打开过的直接改内容 */
    fun change(path: String, edits: List<ScriptEdit>) {
        val editor = if (viewModel.files.open == path) view else stack?.viewOf(path)
        if (editor != null) return editor.applyAll(edits)
        val text = viewModel.files.content.text(path) ?: return
        val next = edits.sortedByDescending(ScriptEdit::from).fold(text) { done, edit -> done.replaceRange(edit.from, edit.to, edit.text) }
        viewModel.put(mapOf(path to WorkingFile(next)))
    }

    fun suggest() {
        val editor = view ?: return
        chosen = 0
        viewModel.look(editor.revision, editor.position.caret, explicit = true)
    }

    fun accept(suggestion: ScriptSuggestion) {
        val editor = view ?: return
        // 打字比分析快，列表可能还是上一刻的
        if (viewModel.code.suggestedAt != editor.revision to editor.position.caret) return
        val change = ScriptChange(suggestion.from, suggestion.to, suggestion.text, suggestion.caret)
        suggestion.also?.let { editor.applyAll(listOf(it), change) } ?: editor.apply(change)
    }

    /** 改的可能是另一个文件：少要的权限要加在入口的清单里 */
    fun fix(problem: ScriptProblem) = fixAll(listOf(problem))

    fun fixAll(problems: List<ScriptProblem>) = fixesOf(problems).forEach { (path, edits) ->
        // 查完以后又改过，位置就对不上了，等新的结果
        if (viewModel.code.isFresh(path, viewModel.files.content)) change(path, edits)
    }

    /** [own] 是清单里 `@icon` 的写法，[choice] 是代码里的写法。写进去以后停在那一行 */
    fun placeIcon(target: ModIconTarget, own: String, choice: ModIconChoice): Boolean {
        // 清单只在入口里
        if (target.slot == null && viewModel.files.open != PackPaths.ENTRY) openFile(PackPaths.ENTRY)
        val editor = view?.takeUnless(ModCodeView::isLoading) ?: return false
        val source = editor.source
        val change = if (target.slot == null) ScriptIcons.own(source, own) else ScriptIcons.slot(source, target.slot, choice)
        canPlaceIcon = change != null
        if (change == null) return false
        editor.apply(change)
        updatePlace()
        editor.showLine(place.first)
        return true
    }

    fun showLine(line: Int, isProblem: Boolean = false) {
        view?.showLine(line, isProblem)
    }

    fun edit(action: (CharSequence, Int, Int) -> ScriptChange?) {
        view?.edit(action)
    }

    fun toggleComment() = edit(ScriptEdits::toggleComment)

    fun duplicateLines() = edit(ScriptEdits::duplicate)

    fun moveLines(up: Boolean) = edit { text, start, end -> ScriptEdits.move(text, start, end, up) }

    fun resizeText(by: Float) = showTextSize(textSize + by, at = 0f)

    /** 半个单位一档，差一点点不值得重新排版 */
    private fun showTextSize(size: Float, at: Float) {
        val next = ((size * 2).roundToInt() / 2f).coerceIn(MIN_TEXT_SP, MAX_TEXT_SP)
        if (next == textSize) return
        textSize = next
        viewModel.textSize = next
        view?.setCodeSize(next, at)
    }

    fun toggle(next: ModPanel) {
        panel = if (panel == next) null else next
        if (panel != null) view?.hideKeyboard()
    }

    /** 替换整份代码，撤销一次就能回到原来的 */
    fun replaceAll(source: String) {
        view?.let { it.apply(ScriptChange(0, it.source.length, source, 0)) }
    }

    /** 粘贴来的 AI 回答。单个脚本直接换掉，几个文件时先看改了什么。里面没有代码时返回 false */
    fun receiveAnswer(answer: String): Boolean {
        val written = extractFiles(answer)
        val found = written.ifEmpty { extractScript(answer)?.let { mapOf(scriptTarget(it) to it) } ?: return false }
        if (viewModel.files.isPackage || found.keys != setOf(PackPaths.ENTRY)) files.dialog = ModFileDialog.Answer(found)
        else replaceAll(found.getValue(PackPaths.ENTRY))
        return true
    }

    /** 没写路径的那一段：带着清单的是入口，不然就是正在看的脚本 */
    private fun scriptTarget(script: String): String =
        viewModel.files.open.takeIf { "@neri" !in script && PackPaths.isScript(it) } ?: PackPaths.ENTRY

    fun export() = ModExport(viewModel.session.value?.name.orEmpty()) { viewModel.files.content.toPackage() }

    /** 返回键依次收起最上面的一层，都没有了才离开 */
    fun back() {
        when {
            viewModel.code.suggestions.isNotEmpty() -> viewModel.code.dismissSuggestions()
            find.open -> closeFind()
            viewModel.dirty.value -> dialog = ModEditorDialog.Leave
            else -> viewModel.close(keepDraft = true)
        }
    }

    fun closeFind() {
        find.close()
        view?.run {
            showMatches(IntArray(0), 0, -1)
            focusCode(showKeyboard = false)
        }
    }

    private companion object {
        const val MAX_TRAIL = 12
        const val MIN_TEXT_SP = 9f
        const val MAX_TEXT_SP = 24f
    }
}

/** 几个修复可以一起做的部分，按文件分开。碰到一起的只留前面那个，剩下的等重新检查以后再说 */
internal fun fixesOf(problems: List<ScriptProblem>): Map<String, List<ScriptEdit>> = problems.mapNotNull(ScriptProblem::fix).groupBy(ScriptEdit::file).mapValues { (_, edits) ->
    val kept = ArrayList<ScriptEdit>()
    for (edit in edits.sortedBy(ScriptEdit::from)) if (kept.isEmpty() || edit.from >= kept.last().to) kept += edit
    kept
}
