package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.mod.authoring.script.OutlineItem
import moe.ouom.neriplayer.mod.authoring.script.ScriptDesk
import moe.ouom.neriplayer.mod.authoring.script.ScriptGlance
import moe.ouom.neriplayer.mod.authoring.project.ScriptLinks
import moe.ouom.neriplayer.mod.authoring.script.ScriptOutline
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind
import moe.ouom.neriplayer.mod.authoring.project.ScriptProject
import moe.ouom.neriplayer.mod.authoring.script.ScriptReview
import moe.ouom.neriplayer.mod.authoring.script.ScriptSuggestion
import moe.ouom.neriplayer.mod.authoring.script.ScriptTodo
import moe.ouom.neriplayer.mod.authoring.script.syntaxProblem
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.WorkingCopy

/** [revision] 是分析的那一版代码，编辑框据此判断有没有过期 */
internal class ModCodeGlance(val revision: Int, val result: ScriptGlance)

/** 正在写的是 [code] 里的 [path]，光标在 [caret]。[caret] 小于 0 时不给补全 */
internal class ModCodeSpot(val revision: Int, val code: WorkingCopy, val path: String, val caret: Int) {
    val text: String get() = code.text(path).orEmpty()

    /** 单个脚本时旁边没有别的文件 */
    val project: ScriptProject? get() = if (code.isPackage) ScriptProject.of(code) else null
}

/**
 * 跟着代码变化的分析结果
 *
 * 分三步，越慢的越晚做：打字时着色和补全，停顿一下再查问题，再停一会儿才请引擎核对语法。
 * 新的输入会取消还没做完的旧任务，全部在后台线程进行
 */
@Stable
internal class ModCodeDesk(
    private val scope: CoroutineScope,
    private val createDesk: () -> ScriptDesk,
    private val checkSyntax: suspend (ModCode) -> String?
) {
    private var tools: ScriptDesk? = null
    private var working: Job? = null

    var glance by mutableStateOf<ModCodeGlance?>(null)
        private set
    var suggestions by mutableStateOf<List<ScriptSuggestion>>(emptyList())
        private set
    var problems by mutableStateOf<List<ScriptProblem>>(emptyList())
        private set
    var outline by mutableStateOf<List<OutlineItem>>(emptyList())
        private set

    /** 整个模组里还写着 TODO 的地方，引导里一条一条列出来 */
    var todos by mutableStateOf<List<ScriptTodo>>(emptyList())
        private set

    /** [suggestions] 是对着哪一版代码、光标在哪里给出来的 */
    var suggestedAt = -1 to -1
        private set

    /** [problems] 是对着哪一版代码查出来的，比 [glance] 晚一步。修改方法里的位置只在这一版里对得上 */
    var problemsRevision = -1
        private set

    /** [problems] 查的是哪一份内容。别的文件里的问题也要拿它核对有没有过期 */
    private var reviewed: WorkingCopy? = null

    /** 哪个文件引用了什么，比 [glance] 晚一步 */
    var links by mutableStateOf<Pair<String, ScriptLinks>?>(null)
        private set

    /** 接口说明页也读同一份资料，还没准备好时为空 */
    var reference by mutableStateOf<ScriptDesk?>(null)
        private set

    /** [explicit] 是用户主动要的，什么都没输入也给 */
    fun read(spot: ModCodeSpot, explicit: Boolean = false) {
        working?.cancel()
        // 换了内容才需要重新查，主动要补全时代码没有变
        if (spot.caret < 0) suggestions = emptyList()
        working = scope.launch {
            if (!explicit) delay(TYPING_MILLIS)
            val found = withContext(Dispatchers.Default) { desk().glance(spot.text, spot.caret, explicit, spot.project, spot.path) }
            glance = ModCodeGlance(spot.revision, found)
            suggestions = found.suggestions
            suggestedAt = spot.revision to spot.caret
            delay(PAUSE_MILLIS)
            val review = withContext(Dispatchers.Default) { review(spot, found) }
            problems = review.problems
            problemsRevision = spot.revision
            reviewed = spot.code
            outline = review.outline
            todos = review.todos
            links = spot.path to found.links
            // 中文标点一定会让语法检查也报错，改好之前没必要说两遍
            if (problems.any { it.kind == ScriptProblemKind.WidePunctuation }) return@launch
            delay(REST_MILLIS)
            val failure = checkSyntax(spot.code) ?: return@launch
            problems = listOf(syntaxProblem(failure)) + review.problems
        }
    }

    private suspend fun review(spot: ModCodeSpot, found: ScriptGlance): ScriptReview {
        // 大文件整理一遍要一会儿，先在这里取一次，界面上再用就是现成的
        found.links
        val project = spot.project ?: return desk().review(found)
        val outline = if (PackPaths.isScript(spot.path)) ScriptOutline.of(found.text) else emptyList()
        return ScriptReview(desk().review(project), outline, ScriptOutline.todos(project))
    }

    /** [problems] 里说的 [file] 和现在的内容还是同一份 */
    fun isFresh(file: String, now: WorkingCopy): Boolean = reviewed?.get(file)?.let { it === now[file] } == true

    fun dismissSuggestions() {
        if (suggestions.isNotEmpty()) suggestions = emptyList()
    }

    fun clear() {
        working?.cancel()
        glance = null
        suggestions = emptyList()
        problems = emptyList()
        outline = emptyList()
        todos = emptyList()
        links = null
        reviewed = null
    }

    private suspend fun desk(): ScriptDesk = tools ?: createDesk().also {
        tools = it
        withContext(Dispatchers.Main) { reference = it }
    }

    private companion object {
        const val TYPING_MILLIS = 25L
        const val PAUSE_MILLIS = 300L
        const val REST_MILLIS = 500L
    }
}
