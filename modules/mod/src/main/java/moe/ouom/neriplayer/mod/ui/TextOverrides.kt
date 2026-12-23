package moe.ouom.neriplayer.mod.ui

/**
 * 核对模组提供的替换文字
 *
 * 占位符必须和原文一致，连同标志和精度；原文要格式化时也不能有落单的百分号。否则格式化时会崩溃，
 * 或者把数字填到错误的位置
 */
object TextOverrides {
    /** 模组管理、授权、登录和 AI 连接界面的文字不允许替换，用户看到的风险说明必须是应用自己的 */
    val PROTECTED_PREFIXES = listOf("mod_", "mcp_")
    const val MAX_CHARS = 500
    private val placeholder = Regex("%(?:(\\d+)\\$)?([-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z%])")

    fun isProtected(name: String): Boolean = PROTECTED_PREFIXES.any(name::startsWith)

    fun isUsable(original: String, replacement: String): Boolean {
        val expected = placeholders(original)
        return replacement.length <= MAX_CHARS && placeholders(replacement) == expected &&
            (expected.isEmpty() || '%' !in replacement.replace(placeholder, ""))
    }

    /** 没有编号的占位符按出现顺序编号，这样 `%s` 与 `%1$s` 算同一个 */
    private fun placeholders(text: String): Set<String> {
        var next = 0
        return placeholder.findAll(text).mapNotNull { match ->
            val format = match.groupValues[2]
            if (format == "%") return@mapNotNull null
            val index = match.groupValues[1].ifEmpty { (++next).toString() }
            "$index$format"
        }.toSet()
    }
}
