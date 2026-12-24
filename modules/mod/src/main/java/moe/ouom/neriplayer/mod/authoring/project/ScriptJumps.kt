package moe.ouom.neriplayer.mod.authoring.project

import moe.ouom.neriplayer.mod.authoring.script.ScriptStyle
import moe.ouom.neriplayer.mod.authoring.script.ScriptTokens
import moe.ouom.neriplayer.mod.authoring.script.lineAt
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 光标处说的是另一个文件。[name] 不为空时，是那个文件里的这个名字 */
class ScriptTarget(val file: String, val name: String? = null)

/** 从引用的地方跳到写着它的地方 */
object ScriptJumps {
    private val leading = setOf(ScriptStyle.Text, ScriptStyle.Name)

    /** [links] 是 [path] 引用了什么，[paths] 是模组里的全部文件。光标每动一次都会问，只看它碰到的那一段 */
    fun at(text: CharSequence, tokens: ScriptTokens, links: ScriptLinks, caret: Int, path: String, paths: Set<String>): ScriptTarget? {
        val index = touched(tokens, caret) ?: return null
        val written = text.substring(tokens.start(index), minOf(tokens.end(index), text.length))
        return when {
            tokens.style(index) == ScriptStyle.Text -> file(written, path, paths)
            text.getOrNull(tokens.start(index) - 1) == '.' -> null
            else -> name(written, links, path, paths)
        }
    }

    private fun name(written: String, links: ScriptLinks, path: String, paths: Set<String>): ScriptTarget? {
        val link = links.imports.firstOrNull { written in it.bindings } ?: return null
        val file = PackPaths.resolve(path, link.path)?.takeIf { it in paths } ?: return null
        return ScriptTarget(file, link.bindings[written].takeIf { it != ScriptLinks.ALL })
    }

    /** 引用里写的路径，或者 `neri.assets` 用的路径 */
    private fun file(literal: String, path: String, paths: Set<String>): ScriptTarget? {
        if (literal.length !in 2..PackPaths.MAX_CHARS + 2) return null
        val written = literal.substring(1, literal.length - 1)
        return listOf(PackPaths.resolve(path, written), PackPaths.clean(written)).firstOrNull { it in paths }?.let { ScriptTarget(it) }
    }

    /** 光标在词尾也算碰到它 */
    private fun touched(tokens: ScriptTokens, caret: Int): Int? =
        listOf(caret, caret - 1).map(tokens::firstAfter).firstOrNull { touches(tokens, it, caret) }

    /** [ScriptTokens.firstAfter] 给的那一段不会在光标前面就结束，只用看它从哪里开始 */
    private fun touches(tokens: ScriptTokens, index: Int, caret: Int): Boolean =
        index < tokens.size && tokens.start(index) <= caret && tokens.style(index) in leading

    /** [name] 在 [text] 的第几行声明，从 1 开始。找不到时是第一行 */
    fun lineOf(text: String, name: String?): Int {
        if (name == null) return 1
        val written = if (name == ScriptLinks.DEFAULT) """^export\s+default\b""" else """^[ \t]*(?:export\s+)?(?:async\s+)?(?:const|let|var|function\*?|class)\s+${Regex.escape(name)}(?![\w$])"""
        val found = Regex(written, RegexOption.MULTILINE).find(text) ?: Regex("""^export\s*\{[^}]*?\b${Regex.escape(name)}\b""", RegexOption.MULTILINE).find(text)
        return found?.let { lineAt(text, it.range.last) } ?: 1
    }
}
