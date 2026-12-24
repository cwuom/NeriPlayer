package moe.ouom.neriplayer.ui.screen.mod.editor.files

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdit
import moe.ouom.neriplayer.mod.authoring.project.ScriptImports
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.WorkingFile
import moe.ouom.neriplayer.ui.screen.mod.editor.ModEditorPageState
import moe.ouom.neriplayer.ui.viewmodel.feedbackText
import moe.ouom.neriplayer.ui.viewmodel.mod.ModFileEntry
import moe.ouom.neriplayer.ui.viewmodel.mod.isEditable

/** 和文件有关的弹窗，一次只有一个 */
internal sealed interface ModFileDialog {
    /** [text] 不为空时是从剪贴板新建 */
    class New(val text: String? = null) : ModFileDialog
    class Rename(val path: String) : ModFileDialog
    class Preview(val path: String) : ModFileDialog

    /** 选来的文件里有同名的，[files] 是全部 */
    class Conflict(val files: Map<String, WorkingFile>, val taken: List<String>) : ModFileDialog

    /** AI 的回答里的几个文件 */
    class Answer(val files: Map<String, String>) : ModFileDialog
    data object Convert : ModFileDialog
    data object Export : ModFileDialog
}

/** 列表里的一行：文件夹，或者里面的一个文件 */
internal sealed interface ModFileRow {
    val key: String

    class Folder(val path: String, val count: Int, val isOpen: Boolean) : ModFileRow {
        override val key get() = "$path/"
    }

    class File(val entry: ModFileEntry) : ModFileRow {
        override val key get() = entry.path
    }
}

/** 编辑页里和文件有关的动作。内容在 [ModEditorPageState.viewModel] 里，这里只管打开了什么、接着做什么 */
@Stable
internal class ModFilesState(private val page: ModEditorPageState) {
    private val desk get() = page.viewModel.files

    /** 放不下一列时，列表从下面拉上来 */
    var sheet by mutableStateOf(false)
        private set

    /** 放得下时一直停在代码左边，不想看可以收起来 */
    var docked by mutableStateOf(true)

    /** 现在的窗口放得下左边那一列 */
    var fits by mutableStateOf(false)
    var query by mutableStateOf("")
    var collapsed by mutableStateOf<Set<String>>(emptySet())
        private set
    var dialog by mutableStateOf<ModFileDialog?>(null)

    /** 点标题或者按 Ctrl+P。放得下一列时收起或者展开那一列 */
    fun show() {
        if (!desk.isPackage) return
        desk.refresh()
        query = ""
        if (fits) {
            docked = !docked
            return
        }
        page.view?.hideKeyboard()
        sheet = true
    }

    fun hide() {
        sheet = false
    }

    fun toggle(folder: String) {
        collapsed = if (folder in collapsed) collapsed - folder else collapsed + folder
    }

    /** 能改的放进编辑框，图片和压缩过的脚本只给看。没有这个文件时返回 false */
    fun open(path: String): Boolean {
        val content = desk.content
        if (path !in content.paths) return false
        if (ModCode.isBinary(path) || !isEditable(content.text(path).orEmpty())) {
            dialog = ModFileDialog.Preview(path)
            return false
        }
        sheet = false
        page.openFile(path)
        return true
    }

    /** 单个脚本的菜单里只多出这一项。洛雪脚本不能变成包 */
    val canAdd: Boolean get() = !desk.isPackage && MARK in desk.content.script.take(HEADER_CHARS)

    /** 单个脚本要先变成包 */
    fun add() {
        dialog = if (desk.isPackage) ModFileDialog.New() else ModFileDialog.Convert
    }

    fun convert() {
        dialog = null
        page.viewModel.becomePackage { dialog = ModFileDialog.New() }
    }

    fun paste(text: String?) {
        if (text.isNullOrBlank()) page.tell(feedbackText(CoreCommonR.string.mod_file_paste_empty)) else dialog = ModFileDialog.New(text)
    }

    /** 关掉标签不会丢掉没保存的内容 */
    fun closeTab(path: String) {
        val next = desk.leave(path)
        if (path == desk.open) page.openFile(next)
    }

    fun create(path: String, text: String? = null) {
        dialog = null
        val name = page.viewModel.session.value?.name.orEmpty()
        page.viewModel.put(mapOf(path to WorkingFile(text ?: ModFileTemplates.textOf(path, desk.content, name))))
        open(path)
    }

    /** 写着它的地方一起改。还留着编辑框的文件，那几处可以撤销 */
    fun rename(from: String, to: String) {
        dialog = null
        if (from == to || from == PackPaths.ENTRY) return
        page.viewModel.move(from, to) { edits ->
            edits.forEach { (path, found) -> page.change(path, found) }
            page.stack?.move(from, to)
            if (edits.isNotEmpty()) page.tell(feedbackText(CoreCommonR.string.mod_file_renamed, edits.values.sumOf(List<ScriptEdit>::size)))
        }
    }

    fun duplicate(path: String) {
        val file = desk.content[path] ?: return
        val copy = ModFilePaths.free(path, desk.content.paths)
        page.viewModel.put(mapOf(copy to file))
        open(copy)
    }

    /** 不用先问：删掉以后可以马上撤销 */
    fun delete(path: String) {
        if (path == PackPaths.ENTRY) return
        val file = desk.content[path] ?: return
        val wasOpen = desk.open == path
        dialog = null
        page.viewModel.remove(path)
        page.showSession()
        page.stack?.forget(path)
        page.tell(feedbackText(CoreCommonR.string.mod_file_deleted, path), CoreCommonR.string.mod_editor_undo) {
            page.viewModel.put(mapOf(path to file))
            if (wasOpen) open(path)
        }
    }

    // ---------- 从别处来的 ----------

    fun receive(picked: ModPickedFiles) {
        val taken = picked.files.keys.filter { it in desk.content.paths }.sorted()
        if (taken.isEmpty()) accept(picked.files) else dialog = ModFileDialog.Conflict(picked.files, taken)
        if (picked.skipped.isNotEmpty()) page.tell(feedbackText(CoreCommonR.string.mod_file_skipped, picked.skipped.joinToString(", ")))
    }

    /** [replace] 为 false 时同名的换个名字，两份都留着 */
    fun accept(files: Map<String, WorkingFile>, replace: Boolean = true) {
        dialog = null
        if (files.isEmpty()) return
        val paths = desk.content.paths.toMutableSet()
        val named = files.entries.associate { (path, file) ->
            val name = if (replace) path else ModFilePaths.free(path, paths)
            paths += name
            name to file
        }
        write(named)
        named.keys.singleOrNull()?.let(::open)
    }

    /** 还留着编辑框的，在编辑框里整个换掉，之后可以撤销 */
    fun write(files: Map<String, WorkingFile>) {
        val (shown, rest) = files.entries.partition { (path, _) -> path == desk.open || page.stack?.viewOf(path) != null }
        if (rest.isNotEmpty()) page.viewModel.put(rest.associate { it.toPair() })
        for ((path, file) in shown) page.change(path, listOf(ScriptEdit(0, desk.content.text(path).orEmpty().length, file.text, path)))
    }

    /** AI 给的几个文件一起写进去，可以一次全部撤销 */
    fun accept(answer: Map<String, String>) {
        dialog = null
        val before = desk.content
        val files = answer.mapValues { WorkingFile(it.value) }
        val apply = {
            write(files)
            page.tell(feedbackText(CoreCommonR.string.mod_answer_done, files.size), CoreCommonR.string.mod_editor_undo) {
                page.viewModel.restore(before)
                page.showSession()
            }
        }
        if (desk.isPackage) apply() else page.viewModel.becomePackage(files, apply)
    }

    // ---------- 写进代码 ----------

    /** 在正在看的脚本里引用 [path]，写在别的 import 后面 */
    fun insertImport(path: String) {
        val editor = page.view ?: return
        val edit = ScriptImports.add(editor.source, desk.open, path, desk.content.text(path).orEmpty())
        if (edit == null) return page.tell(feedbackText(CoreCommonR.string.mod_file_imported))
        sheet = false
        page.change(desk.open, listOf(edit))
    }

    /** 光标已经在引号里时只写路径 */
    fun insertPath(path: String) {
        val editor = page.view ?: return
        sheet = false
        editor.insert(quotedPath(editor.source, editor.position.caret, path))
    }

    /** 正在看的是脚本，才能往里面写引用 */
    fun canImport(path: String): Boolean =
        PackPaths.isScript(desk.open) && path != desk.open && path != PackPaths.ENTRY && PackPaths.extension(path) in PackPaths.IMPORTABLE

    fun canInsert(path: String): Boolean = PackPaths.isScript(desk.open) && !PackPaths.isScript(path)
}

/** Neri 模组的清单里都有，洛雪脚本没有 */
private const val MARK = "@neri"
private const val HEADER_CHARS = 8_000

/** `'assets/a.png'`，已经在一对引号里就不带引号 */
internal fun quotedPath(source: String, caret: Int, path: String): String {
    val before = source.getOrNull(caret - 1)
    return if (before != null && before in "'\"`") path else PackPaths.quoteFor(path).let { "$it$path$it" }
}

/** 按文件夹分组。正在找的时候全部展开，只留名字对得上的 */
internal fun fileRows(entries: List<ModFileEntry>, query: String, collapsed: Set<String>): List<ModFileRow> {
    val wanted = query.trim()
    val found = if (wanted.isEmpty()) entries else entries.filter { it.path.contains(wanted, ignoreCase = true) }
    return found.groupBy(ModFileEntry::folder).flatMap { (folder, files) ->
        val isOpen = wanted.isNotEmpty() || folder !in collapsed
        val rows = if (isOpen) files.map(ModFileRow::File) else emptyList()
        if (folder.isEmpty()) rows else listOf(ModFileRow.Folder(folder, files.size, isOpen)) + rows
    }
}

/** 每个文件有几个问题，最严重的是哪一种 */
internal fun problemCounts(problems: List<ScriptProblem>): Map<String, Pair<Int, ScriptProblemKind.Severity>> =
    problems.groupBy(ScriptProblem::file).mapValues { (_, found) -> found.size to found.minOf { it.kind.severity } }
