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
import moe.ouom.neriplayer.mod.authoring.OutlineItem
import moe.ouom.neriplayer.mod.authoring.ScriptDesk
import moe.ouom.neriplayer.mod.authoring.ScriptGlance
import moe.ouom.neriplayer.mod.authoring.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.ScriptProblemKind
import moe.ouom.neriplayer.mod.authoring.ScriptSuggestion
import moe.ouom.neriplayer.mod.authoring.scriptLine

/** [revision] 是分析的那一版代码，编辑框据此判断有没有过期 */
internal class ModCodeGlance(val revision: Int, val result: ScriptGlance)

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
    private val checkSyntax: suspend (String) -> String?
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

    /** [suggestions] 是对着哪一版代码、光标在哪里给出来的 */
    var suggestedAt = -1 to -1
        private set

    /** [problems] 是对着哪一版代码查出来的，比 [glance] 晚一步。修改方法里的位置只在这一版里对得上 */
    var problemsRevision = -1
        private set

    /** 接口说明页也读同一份资料，还没准备好时为空 */
    var reference by mutableStateOf<ScriptDesk?>(null)
        private set

    /** [caret] 小于 0 时不给补全。[explicit] 是用户主动要的，什么都没输入也给 */
    fun read(revision: Int, text: String, caret: Int, explicit: Boolean = false) {
        working?.cancel()
        // 换了内容才需要重新查，主动要补全时代码没有变
        if (caret < 0) suggestions = emptyList()
        working = scope.launch {
            if (!explicit) delay(TYPING_MILLIS)
            val found = withContext(Dispatchers.Default) { desk().glance(text, caret, explicit) }
            glance = ModCodeGlance(revision, found)
            suggestions = found.suggestions
            suggestedAt = revision to caret
            delay(PAUSE_MILLIS)
            val review = withContext(Dispatchers.Default) { desk().review(found) }
            problems = review.problems
            problemsRevision = revision
            outline = review.outline
            // 中文标点一定会让语法检查也报错，改好之前没必要说两遍
            if (problems.any { it.kind == ScriptProblemKind.WidePunctuation }) return@launch
            delay(REST_MILLIS)
            val failure = checkSyntax(text) ?: return@launch
            problems = listOf(syntaxProblem(failure)) + review.problems
        }
    }

    fun dismissSuggestions() {
        if (suggestions.isNotEmpty()) suggestions = emptyList()
    }

    fun clear() {
        working?.cancel()
        glance = null
        suggestions = emptyList()
        problems = emptyList()
        outline = emptyList()
    }

    private suspend fun desk(): ScriptDesk = tools ?: createDesk().also {
        tools = it
        withContext(Dispatchers.Main) { reference = it }
    }

    private fun syntaxProblem(failure: String): ScriptProblem =
        ScriptProblem(ScriptProblemKind.Syntax, failure.lineSequence().first().removePrefix("SyntaxError: "), scriptLine(failure) ?: 1)

    private companion object {
        const val TYPING_MILLIS = 25L
        const val PAUSE_MILLIS = 300L
        const val REST_MILLIS = 500L
    }
}
