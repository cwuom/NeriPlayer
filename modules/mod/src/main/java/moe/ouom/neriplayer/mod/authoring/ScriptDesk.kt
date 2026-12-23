package moe.ouom.neriplayer.mod.authoring

/** 通读一遍得到的结果。[suggestions] 只在知道光标位置时才有 */
class ScriptGlance(val text: String, val reading: ScriptReading, val suggestions: List<ScriptSuggestion>, val columns: Int)

/** 停下来以后再查的内容 */
class ScriptReview(val problems: List<ScriptProblem>, val outline: List<OutlineItem>)

/**
 * 编辑器背后的全部分析
 *
 * 分成两步：打字时只做 [glance]，着色和补全要跟得上手；停下来以后再做 [review]。都不访问界面，应在后台线程调用
 */
class ScriptDesk(val api: ScriptApi, private val chinese: Boolean, language: String) {
    private val completion = ScriptCompletion(api, chinese)
    private val inspector = ScriptInspector(api, language)

    fun glance(text: String, caret: Int = -1, explicit: Boolean = false): ScriptGlance {
        val reading = ScriptReader(text, api).read(ScriptScanner(text).scan(), caret)
        val suggestions = if (caret < 0) emptyList() else completion.suggest(text, reading, caret, explicit)
        return ScriptGlance(text, reading, suggestions, longestLine(text))
    }

    fun review(glance: ScriptGlance): ScriptReview =
        ScriptReview(inspector.inspect(glance.text, glance.reading), ScriptOutline.of(glance.text))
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
