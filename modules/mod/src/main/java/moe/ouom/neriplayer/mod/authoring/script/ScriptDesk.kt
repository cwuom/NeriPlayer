package moe.ouom.neriplayer.mod.authoring.script

import moe.ouom.neriplayer.mod.authoring.project.ScriptFile
import moe.ouom.neriplayer.mod.authoring.project.ScriptLinks
import moe.ouom.neriplayer.mod.authoring.project.ScriptProject
import moe.ouom.neriplayer.mod.authoring.project.ScriptShelf
import moe.ouom.neriplayer.mod.authoring.project.ScriptSurroundings
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 通读一遍得到的结果。[suggestions] 只在知道光标位置时才有 */
class ScriptGlance(val text: String, val reading: ScriptReading, val suggestions: List<ScriptSuggestion>, val columns: Int) {
    /** 从别的文件拿了什么。第一次用到时才整理，大文件要在后台先取一次 */
    val links: ScriptLinks by lazy { ScriptLinks.of(text, reading.tokens) }
}

/** 停下来以后再查的内容。[outline] 只说正在写的那个文件，[todos] 是整个模组的 */
class ScriptReview(val problems: List<ScriptProblem>, val outline: List<OutlineItem>, val todos: List<ScriptTodo>)

/**
 * 编辑器背后的全部分析
 *
 * 分成两步：打字时只做 [glance]，着色和补全要跟得上手；停下来以后再做 [review]。都不访问界面，应在后台线程调用
 */
class ScriptDesk(val api: ScriptApi, private val chinese: Boolean, private val language: String) {
    private val completion = ScriptCompletion(api, chinese)
    private val inspector = ScriptInspector(api, language)
    private val shelf = ScriptShelf { text -> ScriptReader(text, api).read(ScriptScanner(text).scan()) }

    /** 正在写的是 [project] 里的 [path] 时，补全还会给出别的文件里的内容 */
    fun glance(text: String, caret: Int = -1, explicit: Boolean = false, project: ScriptProject? = null, path: String = PackPaths.ENTRY): ScriptGlance {
        if (!PackPaths.isScript(path)) return plain(text, path)
        val reading = ScriptReader(text, api).read(ScriptScanner(text).scan(), caret)
        if (project != null) shelf.keep(ScriptFile(path, text, reading))
        val suggestions = if (caret < 0) emptyList() else {
            val around = project?.let { ScriptSurroundings(path, it, language, shelf.open(it)) }
            completion.suggest(text, reading, caret, explicit, around)
        }
        return ScriptGlance(text, reading, suggestions, longestLine(text))
    }

    /** 数据和着色器只上色，别的文字原样显示。都不给补全，里面写的不是脚本 */
    private fun plain(text: String, path: String): ScriptGlance {
        val tokens = if (PackPaths.extension(path) in COLORED) ScriptScanner(text).scan() else ScriptTokens.None
        val reading = ScriptReading(tokens, emptyList(), emptyList(), emptyList(), emptyList(), emptyMap(), emptyMap(), ScriptPlace.Nowhere, 0, emptyList())
        return ScriptGlance(text, reading, emptyList(), longestLine(text))
    }

    fun review(glance: ScriptGlance): ScriptReview =
        ScriptReview(inspector.inspect(glance.text, glance.reading), ScriptOutline.of(glance.text), ScriptOutline.todos(ScriptProject.of(glance.text)))

    /** 整个模组一起查，文件之间对不上的地方也会说。没改过的文件不会重新读 */
    fun review(project: ScriptProject): List<ScriptProblem> = inspector.inspect(project, shelf.open(project))

    private companion object {
        val COLORED = setOf("json", "agsl", "glsl")
    }
}

/** 最长一行占多少个半角字符的宽度，汉字按两个算 */
fun longestLine(text: String): Int {
    var longest = 0
    var current = 0
    for (char in text) when {
        char == '\n' -> {
            longest = maxOf(longest, current)
            current = 0
        }
        char.code < FIRST_WIDE_CHAR -> current += 1
        else -> current += 2
    }
    return maxOf(longest, current)
}

private const val FIRST_WIDE_CHAR = 0x1100
