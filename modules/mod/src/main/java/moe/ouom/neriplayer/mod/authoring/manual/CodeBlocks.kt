package moe.ouom.neriplayer.mod.authoring.manual

import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.PackPaths

/**
 * 几个文件写在一段文字里：每个文件一个代码块，开头的三个反引号后面是语言和路径，例如 `js lib/api.js`
 *
 * 给 AI 看的例子这样写，也请它这样回答，编辑器靠路径认出哪一段是哪个文件
 */
object CodeBlocks {
    private val fence = Regex("`{3,}")

    /** 图片、声音这些只写一行说明。入口排在最前面 */
    fun of(code: ModCode): String = code.sizes.entries.sortedBy { it.key != PackPaths.ENTRY }.joinToString("\n\n") { (path, size) ->
        if (ModCode.isBinary(path)) "`$path` ($size bytes)" else block(path, code.text(path).orEmpty())
    }

    /** 内容里自己带着代码块的，外面多写几个反引号 */
    fun block(path: String, text: String): String {
        val marks = "`".repeat(maxOf(MIN_MARKS, fence.findAll(text).maxOfOrNull { it.value.length + 1 } ?: 0))
        return "$marks${PackPaths.extension(path)} $path\n${text.trim()}\n$marks"
    }

    private const val MIN_MARKS = 3
}
