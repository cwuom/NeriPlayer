package moe.ouom.neriplayer.mod.authoring.icon

import moe.ouom.neriplayer.mod.authoring.script.ScriptChange
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdits
import moe.ouom.neriplayer.mod.authoring.script.ScriptScanner
import moe.ouom.neriplayer.mod.authoring.script.ScriptStyle
import moe.ouom.neriplayer.mod.authoring.script.headerEnd
import moe.ouom.neriplayer.mod.manifest.ModPermission

/** 把挑好的图标写进源码。以前写过的原地换掉，没写过就加上，需要的权限一起写进清单 */
object ScriptIcons {
    /** 只在一行里找。标记后面可以什么都没写，也可以紧跟着注释的结尾 */
    private val icon = Regex("""^([ \t]*\*?[ \t]*@icon)(?!\S)([ \t]*)(.*?)(?=[ \t]*(?:\*/|$))""", RegexOption.MULTILINE)
    private val tag = Regex("""^\s*\*?\s*@.*$""", RegexOption.MULTILINE)
    private val permission = Regex("""@permission\s+${Regex.escape(ModPermission.Icon.id)}(?=\s)""")

    /** 模组自己的图标，[value] 是 `@icon` 后面的内容。没有清单时为空 */
    fun own(text: String, value: String): ScriptChange? {
        val header = text.substring(0, headerEnd(text))
        val written = icon.find(header) ?: return line(text, header, "@icon $value")
        val (tag, space, old) = written.destructured
        val start = written.range.first + tag.length + space.length
        val end = start + old.length
        val before = if (space.isEmpty()) " " else ""
        val after = if (text.startsWith("*/", end)) " " else ""
        return ScriptChange(start, end, before + value + after, start + before.length)
    }

    /** 导航栏等位置的图标。同一个位置写了几次时换最后一次，应用也以它为准 */
    fun slot(text: String, slot: String, choice: ModIconChoice): ScriptChange {
        val script = choice.script(slot)
        val written = call(text, slot)
        val code = if (written == null) {
            val kept = text.trimEnd().length
            ScriptChange(kept, text.length, "\n\n$script\n", kept + 2)
        } else {
            val indent = text.substring(text.lastIndexOf('\n', written.first) + 1, written.first).takeWhile(Char::isWhitespace)
            ScriptChange(written.first, written.last + 1, script.replace("\n", "\n$indent"), written.first)
        }
        val header = text.substring(0, headerEnd(text))
        val needed = if (permission.containsMatchIn(header)) null else line(text, header, "@permission ${ModPermission.Icon.id}")
        return if (needed == null) code else joined(text, needed, code)
    }

    private fun call(text: String, slot: String): IntRange? {
        val tokens = ScriptScanner(text).scan()
        return Regex("""neri\.ui\.icon\s*\(\s*(['"])${Regex.escape(slot)}\1""").findAll(text).mapNotNull { match ->
            val token = tokens.firstAfter(match.range.first)
            // 注释里的例子不算
            if (token >= tokens.size || tokens.style(token) != ScriptStyle.Name) return@mapNotNull null
            val brackets = ScriptEdits.matchingBrackets(text, tokens, text.indexOf('(', match.range.first) + 1)
            brackets?.let { match.range.first..it[1] }
        }.lastOrNull()
    }

    /** 加在清单最后一个标记下面 */
    private fun line(text: String, header: String, content: String): ScriptChange? {
        val last = tag.findAll(header).lastOrNull()?.takeUnless { "*/" in it.value } ?: return null
        val end = last.range.last + 1
        return ScriptChange(end, end, "\n * $content", end + 4)
    }

    /** 两处一起改，撤销时也一起回去 */
    private fun joined(text: String, first: ScriptChange, second: ScriptChange): ScriptChange = ScriptChange(
        first.from, second.to, first.text + text.substring(first.to, second.from) + second.text, second.selectionStart + first.text.length
    )
}
