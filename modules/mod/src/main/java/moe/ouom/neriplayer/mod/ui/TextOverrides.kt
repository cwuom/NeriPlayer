package moe.ouom.neriplayer.mod.ui

/**
 * 核对模组提供的替换文字
 *
 * 占位符必须和原文一致，否则格式化时会崩溃，或者把数字填到错误的位置
 */
object TextOverrides {
    /** 模组管理、授权和登录界面的文字不允许替换，用户看到的风险说明必须是应用自己的 */
    const val PROTECTED_PREFIX = "mod_"
    const val MAX_CHARS = 500
    private val placeholder = Regex("%(?:(\\d+)\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?([a-zA-Z%])")

    fun isProtected(name: String): Boolean = name.startsWith(PROTECTED_PREFIX)

    fun isUsable(original: String, replacement: String): Boolean =
        replacement.length <= MAX_CHARS && placeholders(original) == placeholders(replacement)

    /** 没有编号的占位符按出现顺序编号，这样 `%s` 与 `%1$s` 算同一个 */
    private fun placeholders(text: String): Set<String> {
        var next = 0
        return placeholder.findAll(text).mapNotNull { match ->
            val type = match.groupValues[2]
            if (type == "%") return@mapNotNull null
            val index = match.groupValues[1].ifEmpty { (++next).toString() }
            "$index$type"
        }.toSet()
    }
}
