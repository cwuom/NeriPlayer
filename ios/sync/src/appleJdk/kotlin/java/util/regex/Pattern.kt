@file:Suppress("PackageDirectoryMismatch")

package java.util.regex

class Pattern private constructor(private val regex: Regex) {
    fun matcher(text: CharSequence): Matcher = Matcher(regex, text)

    companion object {
        fun compile(expression: String): Pattern = Pattern(Regex(expression))
    }
}

/** 只支持从头到尾依次查找 */
class Matcher internal constructor(regex: Regex, text: CharSequence) {
    private val matches = regex.findAll(text).iterator()
    private var current: MatchResult? = null

    fun find(): Boolean {
        current = if (matches.hasNext()) matches.next() else null
        return current != null
    }

    fun group(): String = found().value

    fun start(): Int = found().range.first

    private fun found(): MatchResult = current ?: throw IllegalStateException("No match found")
}
