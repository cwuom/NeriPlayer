package moe.ouom.neriplayer.platform.autoeq

import java.net.URLDecoder

class AutoEqEntry internal constructor(val name: String, val source: String, val path: String) {
    internal val searchKey = name.searchKey()
}

private fun String.searchKey() = lowercase().filterNot { it.isWhitespace() || it in "-()" }

fun List<AutoEqEntry>.search(query: String): List<AutoEqEntry> {
    val key = query.searchKey()
    if (key.isEmpty()) return this
    val matches = filter { key in it.searchKey }
    return matches.sortedBy { it.searchKey != key }
}

private val entryPattern = Regex("""- \[(.+)]\(\./([^?#\\]+)\) by (.+)""")

internal fun parseAutoEqIndex(text: String): List<AutoEqEntry> =
    text.lineSequence().mapNotNull { line ->
        val (name, folder, source) = entryPattern.matchEntire(line)?.destructured ?: return@mapNotNull null
        val segments = folder.split('/')
        if (segments.size != 3) return@mapNotNull null
        // GitHub 路径中的 + 是型号的一部分，不能按表单空格解码。
        val decoded = try {
            segments.map { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }
        } catch (_: IllegalArgumentException) {
            return@mapNotNull null
        }
        if (decoded.last() != name || decoded.any { it.isBlank() || it == "." || it == ".." || '/' in it || '\\' in it }) {
            return@mapNotNull null
        }
        AutoEqEntry(name, source, "$folder/${segments.last()}%20ParametricEQ.txt")
    }.toList()
