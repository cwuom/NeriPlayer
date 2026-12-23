package moe.ouom.neriplayer.ui.screen.mod.editor

import android.view.KeyEvent
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.authoring.ScriptChange
import moe.ouom.neriplayer.mod.authoring.ScriptEdits
import moe.ouom.neriplayer.mod.authoring.ScriptHint
import moe.ouom.neriplayer.mod.authoring.ScriptHints
import moe.ouom.neriplayer.mod.authoring.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.ScriptSuggestion
import moe.ouom.neriplayer.mod.authoring.icon.ModIconChoice
import moe.ouom.neriplayer.mod.authoring.icon.ScriptIcons
import moe.ouom.neriplayer.ui.viewmodel.mod.ModEditorViewModel
import moe.ouom.neriplayer.ui.viewmodel.mod.ModKeptCode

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

/** 编辑页自己的状态：打开了哪个面板、查找、补全选中了第几条。代码内容在 [ModCodeView] 里，分析结果在 [ModEditorViewModel] 里 */
@Stable
internal class ModEditorPageState(val viewModel: ModEditorViewModel) : ModCodeEvents {
    var view by mutableStateOf<ModCodeView?>(null)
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
    val find = ModFindState()
    var iconTarget by mutableStateOf(ModIconTarget.Own)

    /** 上一次没写进去是因为没有清单 */
    var canPlaceIcon by mutableStateOf(true)
        private set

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
        view?.readAnalysed { text, tokens, caret -> hint = ScriptHints.at(text, tokens, caret, api) }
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

    /** 界面要重建了，内容和位置交给 ViewModel 保管 */
    fun detach(released: ModCodeView) {
        val position = released.position
        viewModel.kept = ModKeptCode(released.source, position.caret, position.scroll)
        if (view === released) view = null
    }

    fun save() {
        view?.let { viewModel.save(it.source) }
    }

    fun suggest() {
        val editor = view ?: return
        chosen = 0
        viewModel.code.read(editor.revision, editor.source, editor.position.caret, explicit = true)
    }

    fun accept(suggestion: ScriptSuggestion) {
        val editor = view ?: return
        // 打字比分析快，列表可能还是上一刻的
        if (viewModel.code.suggestedAt != editor.revision to editor.position.caret) return
        editor.apply(ScriptChange(suggestion.from, suggestion.to, suggestion.text, suggestion.caret))
    }

    fun fix(problem: ScriptProblem) {
        val editor = view ?: return
        val edit = problem.fix ?: return
        if (viewModel.code.problemsRevision != editor.revision) return
        val caret = editor.position.caret
        val moved = if (caret >= edit.to) caret + edit.text.length - (edit.to - edit.from) else minOf(caret, edit.from)
        editor.apply(ScriptChange(edit.from, edit.to, edit.text, moved))
    }

    /** [own] 是清单里 `@icon` 的写法，[choice] 是代码里的写法。写进去以后停在那一行 */
    fun placeIcon(target: ModIconTarget, own: String, choice: ModIconChoice): Boolean {
        val editor = view ?: return false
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
        const val MIN_TEXT_SP = 9f
        const val MAX_TEXT_SP = 24f
    }
}
