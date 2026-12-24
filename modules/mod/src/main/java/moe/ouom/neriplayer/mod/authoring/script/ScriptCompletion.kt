package moe.ouom.neriplayer.mod.authoring.script

import moe.ouom.neriplayer.mod.authoring.project.ScriptImporter
import moe.ouom.neriplayer.mod.authoring.project.ScriptLinks
import moe.ouom.neriplayer.mod.authoring.project.ScriptSurroundings
import moe.ouom.neriplayer.mod.pack.PackPaths

enum class SuggestionKind {
    Call, Value, Key, Word, Local, Keyword, Snippet,

    /** 另一个文件导出的名字，接受时顺便把 import 写好 */
    Import
}

/** 接受以后把 [from] 到 [to] 换成 [text]，光标放在 [caret]。[also] 是同一个文件里要一起改的另一处，总在前面，位置按改之前的算 */
class ScriptSuggestion internal constructor(
    val kind: SuggestionKind,
    val label: String,
    /** 名字后面的参数，或者能选的值 */
    val detail: String,
    val about: String,
    val needs: String?,
    val from: Int,
    val to: Int,
    val text: String,
    val caret: Int,
    val also: ScriptEdit? = null
)

/** 根据光标处的内容给出补全。[explicit] 表示用户主动要，这时什么都没输入也给 */
class ScriptCompletion(private val api: ScriptApi, private val chinese: Boolean) {
    fun suggest(text: String, reading: ScriptReading, caret: Int, explicit: Boolean = false): List<ScriptSuggestion> =
        suggest(text, reading, caret, explicit, null)

    /** [around] 是同一个模组里别的文件，只有一个文件时为空 */
    internal fun suggest(text: String, reading: ScriptReading, caret: Int, explicit: Boolean, around: ScriptSurroundings?): List<ScriptSuggestion> {
        val request = around?.let { import(text, caret, it) } ?: request(reading.place, text, reading, caret, around)
        if (request == null || (!explicit && request.isIdle)) return emptyList()
        return request.ranked()
    }

    private fun request(place: ScriptPlace, text: String, reading: ScriptReading, caret: Int, around: ScriptSurroundings?): Request? =
        when (place) {
            ScriptPlace.Nowhere -> null
            is ScriptPlace.Header -> header(text, reading, caret, around)
            is ScriptPlace.Quoted -> Request(text, place.from, caret, quoted(place, text[place.from - 1], reading, around), joined = if (place.list == ScriptApi.FILES) PATH_JOINERS else WORD_JOINERS)
            is ScriptPlace.Word -> Request(text, place.from, caret, words(place, reading) + offers(place, text, reading, caret, around))
            else -> Request(text, place.from, caret, candidates(place, reading))
        }

    private fun candidates(place: ScriptPlace, reading: ScriptReading): Sequence<Candidate> = when (place) {
        is ScriptPlace.Member -> members(place, reading)
        is ScriptPlace.Key -> keys(place)
        else -> emptySequence()
    }

    /** 别的文件导出、这里还没有引用的名字。什么都没输入时不给，几百个名字没法挑 */
    private fun offers(place: ScriptPlace, text: String, reading: ScriptReading, caret: Int, around: ScriptSurroundings?): Sequence<Candidate> {
        val prefix = text.substring(place.from, caret)
        if (around == null || prefix.isEmpty()) return emptySequence()
        val importer = ScriptImporter(text, reading.tokens, around.path)
        return around.offers().filter { (name, _) -> rank(name, prefix, SuggestionKind.Import) != null && !importer.has(name) }.map { (name, file) ->
            val note = "from ${PackPaths.relative(around.path, file)}"
            Candidate(ApiEntry(name, zh = note, en = note), SuggestionKind.Import, name) { importer.add(name, file) }
        }
    }

    // ---------- 各处能写什么 ----------

    private fun quoted(place: ScriptPlace.Quoted, quote: Char, reading: ScriptReading, around: ScriptSurroundings?): Sequence<Candidate> {
        val options = place.options.asSequence().map { Candidate(it, SuggestionKind.Word, it.name) }
        return options + when (place.list) {
            ScriptApi.SETTINGS -> (reading.settingKeys + around?.settingKeys.orEmpty()).map(::word)
            ScriptApi.FILES -> around?.paths.orEmpty().filter { fits(it, quote) }.map(::word)
            // 键的名字不一定看得出是哪一句，把写好的文字也显示出来
            ScriptApi.TEXTS -> around?.words().orEmpty().map { (key, text) -> Candidate(ApiEntry(key, zh = text, en = text), SuggestionKind.Word, key) }
            else -> emptyList()
        }
    }

    /** 名字里有同样的引号时，写进去代码就断了 */
    private fun fits(path: String, quote: Char): Boolean = PackPaths.quoteFor(path, quote) == quote

    private fun word(text: String) = Candidate(ApiEntry(text), SuggestionKind.Word, text)

    /** 正在写 `import { 名字 } from '路径'` 的哪一半。都不是时为空 */
    private fun import(text: String, caret: Int, around: ScriptSurroundings): Request? {
        val before = text.substring(maxOf(0, caret - IMPORT_REACH), caret)
        IMPORT_PATH.find(before)?.let { found ->
            val from = caret - found.groupValues[1].length
            val files = around.paths.asSequence().filter { PackPaths.extension(it) in PackPaths.IMPORTABLE }.map { PackPaths.relative(around.path, it) }
            return Request(text, from, caret, files.filter { fits(it, text[from - 1]) }.map(::word), eager = true, joined = PATH_JOINERS)
        }
        val names = IMPORT_NAMES.find(before) ?: return null
        val source = IMPORT_SOURCE.find(text, caret)?.takeIf { it.range.first == caret } ?: return null
        val used = names.groupValues[1].split(',').dropLast(1).map { it.trim().substringBefore(' ') }
        val exports = around.exports(source.groupValues[1]) - ScriptLinks.DEFAULT - used.toSet()
        return Request(text, caret - names.groupValues[2].length, caret, exports.asSequence().map(::word), eager = true)
    }

    private fun members(place: ScriptPlace.Member, reading: ScriptReading): Sequence<Candidate> {
        val known = api.membersOf(place.owner).ifEmpty { api.shape(place.shape)?.members.orEmpty() }
        if (known.isNotEmpty()) return known.asSequence().map(::call)
        val common = COMMON_MEMBERS.asSequence().map { name ->
            Candidate(ApiEntry(name.removeSuffix("()"), call = if (name.endsWith("()")) "()" else null), SuggestionKind.Value, name.replace("()", "(\$0)"))
        }
        // 同一个变量用过的字段最可能再用，别处的字段放在最后
        val (own, others) = reading.properties.entries.partition { place.owner in it.value }
        return own.asSequence().map { Candidate(ApiEntry(it.key), SuggestionKind.Local, it.key) } + common +
            others.asSequence().map { Candidate(ApiEntry(it.key), SuggestionKind.Local, it.key, unlikely = true) }
    }

    private fun keys(place: ScriptPlace.Key): Sequence<Candidate> = api.shape(place.shape)?.members.orEmpty().asSequence()
        .filterNot { it.name in place.used }
        .map { Candidate(it, SuggestionKind.Key, if (place.pattern) it.name else keyText(it)) }

    private fun words(place: ScriptPlace.Word, reading: ScriptReading): Sequence<Candidate> {
        val options = place.options.asSequence().map { Candidate(it, SuggestionKind.Word, "'${it.name}'") }
        // 想不起来在哪一层时，直接输最后一段也能找到，例如输入 fetch 找到 neri.http.fetch
        val calls = api.calls.asSequence().map { call(it, it.name) }
        val roots = api.roots.asSequence().filter { api.find(it) == null }.map { Candidate(ApiEntry(it), SuggestionKind.Value, it) }
        val own = reading.names.keys.asSequence().filterNot { it in api.roots }.map { Candidate(ApiEntry(it), SuggestionKind.Local, it) }
        val snippets = api.snippets.asSequence().map { Candidate(it, SuggestionKind.Snippet, it.insert.orEmpty()) }
        val keywords = ScriptScanner.KEYWORDS.asSequence().map { Candidate(ApiEntry(it), SuggestionKind.Keyword, it) }
        return options + roots + own + calls + snippets + keywords
    }

    private fun call(entry: ApiEntry): Candidate = call(entry, entry.name.substringAfterLast('.'))

    private fun call(entry: ApiEntry, label: String): Candidate {
        val arguments = when (entry.call) {
            null -> ""
            "()" -> "()"
            else -> entry.insert ?: "(\$0)"
        }
        return Candidate(entry, if (entry.call == null) SuggestionKind.Value else SuggestionKind.Call, label + arguments, label)
    }

    private fun keyText(entry: ApiEntry): String {
        val insert = entry.insert
        val value = when {
            entry.call != null -> return "$insert,"
            insert != null -> insert
            entry.values.singleOrNull() == "true" -> "true"
            entry.values.isNotEmpty() || entry.words != null || entry.name in TEXT_KEYS -> "'\$0'"
            entry.shape?.endsWith(ScriptApi.LIST) == true -> "[\$0]"
            entry.shape != null -> "{\n  \$0\n}"
            else -> "\$0"
        }
        return "${entry.name}: $value,"
    }

    // ---------- 清单 ----------

    private fun header(text: String, reading: ScriptReading, caret: Int, around: ScriptSurroundings?): Request? {
        val line = text.substring(text.lastIndexOf('\n', caret - 1) + 1, caret)
        val match = HEADER_LINE.matchEntire(line) ?: return null
        val (tag, space, value) = match.destructured
        if (space.isEmpty()) return Request(text, caret - tag.length, caret, api.tags.asSequence().map {
            Candidate(it, SuggestionKind.Key, it.insert ?: "${it.name} ")
        }, eager = true, joined = WORD_JOINERS)
        val word = value.substringAfterLast(' ')
        val from = caret - word.length
        return when (tag) {
            "permission" -> Request(text, from, caret, permissions(value, reading.hosts.map(ScriptMention::name) + around?.hosts.orEmpty()), eager = true, joined = WORD_JOINERS)
            "setting" -> if (value.isNotEmpty()) null else Request(text, from, caret, api.settings.asSequence().map {
                Candidate(it, SuggestionKind.Snippet, it.insert.orEmpty())
            }, eager = true)
            else -> null
        }
    }

    /** 权限名后面接着写主机，给出代码里用到但还没写上的 */
    private fun permissions(value: String, hosts: List<String>): Sequence<Candidate> {
        if (!value.startsWith("network ")) return api.permissions().asSequence().map { Candidate(it, SuggestionKind.Word, it.insert ?: it.name) }
        val written = value.split(' ')
        return hosts.asSequence().distinct().filterNot { it in written.dropLast(1) }.map(::word)
    }

    private class Candidate(
        val entry: ApiEntry, val kind: SuggestionKind, val insert: String, val label: String = entry.name, val unlikely: Boolean = false,
        val also: () -> ScriptEdit? = { null }
    )

    private inner class Request(
        private val text: String, private val from: Int, caret: Int,
        private val candidates: Sequence<Candidate>, private val eager: Boolean = false, joined: String = ""
    ) {
        private val prefix = text.substring(from, caret)

        /** 光标停在一个名字中间时，后半截也一起换掉。还没输入时后面是别的内容，不动它 */
        private val end = if (prefix.isEmpty()) caret else caret + text.asSequence().drop(caret)
            .takeWhile { it.isLetterOrDigit() || it == '_' || it == '$' || it in joined }.count()

        /** 还没开始输入时，只有选项不多的地方才主动给出 */
        val isIdle: Boolean get() = prefix.isEmpty() && !eager && text.getOrNull(from - 1).let { it == null || it !in ".'\"" } && !offersFew

        private val offersFew: Boolean get() = candidates.firstOrNull()?.kind.let { it == SuggestionKind.Key || it == SuggestionKind.Word }

        fun ranked(): List<ScriptSuggestion> = candidates
            // 正在输入的这个词自己也算出现过一次
            .filterNot { it.kind == SuggestionKind.Local && it.label == text.substring(from, end) }
            .mapNotNull { candidate -> rank(candidate.label, prefix, candidate.kind)?.let { it + weight(candidate) to candidate } }
            // 用过却还没有引用的名字，两种都给：可能是参数，也可能是忘了写 import
            .distinctBy { it.second.label to (it.second.kind == SuggestionKind.Import) }
            .sortedBy { it.first }
            .take(LIMIT)
            .map { (_, candidate) -> candidate.build() }
            .toList()
            // 已经完整写出来的词不用再提示一遍
            .takeUnless { it.size == 1 && it[0].label == prefix && it[0].text == prefix && it[0].also == null }.orEmpty()

        private fun Candidate.build(): ScriptSuggestion {
            // 后面已经有括号了，只补名字
            val written = text.getOrNull(end)
            val plain = when {
                written == '(' && kind == SuggestionKind.Call -> label
                written == ':' && kind == SuggestionKind.Key -> label
                else -> insert
            }
            val made = if (label in CONSTRUCTORS && !NEW.containsMatchIn(text.substring(lineStart(from), from))) "new $plain" else plain
            val single = if (kind == SuggestionKind.Key && written == ',') made.removeSuffix(",") else made
            val indented = if ('\n' in single) single.replace("\n", "\n" + indentAt(from)) else single
            val mark = indented.indexOf(CARET)
            val clean = indented.replace(CARET, "")
            return ScriptSuggestion(
                kind, label, detail(), entry.about(chinese), entry.needs, from, end, clean, from + if (mark < 0) clean.length else mark, also()
            )
        }

        private fun Candidate.detail(): String =
            if (kind == SuggestionKind.Import) entry.about(chinese) else entry.call ?: entry.values.joinToString(" | ")

        private fun lineStart(offset: Int): Int = text.lastIndexOf('\n', offset - 1) + 1

        private fun indentAt(offset: Int): String = text.substring(lineStart(offset), offset).takeWhile { it == ' ' || it == '\t' }
    }

    private companion object {
        const val LIMIT = 40
        const val CARET = "\$0"

        /** 权限、事件和主机名里除了字母还会有的字符 */
        const val WORD_JOINERS = ".-:"
        const val PATH_JOINERS = "./-_ "

        /** 只往回看这么多，一句 import 不会更长 */
        const val IMPORT_REACH = 2_000
        val IMPORT_PATH = Regex("""(?:\bfrom|\bimport)\s*\(?\s*['"]([^'"\n]*)$""")
        val IMPORT_NAMES = Regex("""\b(?:import|export)\b[^{};'"]*\{([^{}]*?([\w$]*))$""")
        val IMPORT_SOURCE = Regex("""[^{}'"]*\}\s*from\s*['"]([^'"\n]+)['"]""")

        /** 不写 new 就会报错的几个 */
        val CONSTRUCTORS = setOf("URL", "URLSearchParams", "TextEncoder", "TextDecoder", "Uint8Array", "Map", "Set")
        val NEW = Regex("""\bnew\s+$""")
        val HEADER_LINE = Regex("""^\s*(?:/\*+|\*)?\s*@([\w.:-]*)(\s*)(.*)$""")

        /** 这些键后面几乎总是一段文本 */
        val TEXT_KEYS = setOf("name", "title", "id", "key", "placeholder", "hint", "url", "mimeType", "description")
        val COMMON_MEMBERS = listOf(
            "length", "map()", "filter()", "find()", "forEach()", "includes()", "join()", "slice()", "split()", "replace()", "trim()",
            "push()", "some()", "every()", "sort()", "reduce()", "indexOf()", "startsWith()", "endsWith()", "toLowerCase()",
            "toUpperCase()", "toString()", "concat()", "flatMap()", "at()", "padStart()", "match()", "test()", "get()", "set()", "has()",
            "delete()", "keys()", "values()", "entries()", "then()", "catch()", "message", "size"
        )

        /** 同样匹配时，选项在前，自己的代码其次，关键字最后 */
        fun weight(candidate: Candidate): Int = when (candidate.kind) {
            SuggestionKind.Key, SuggestionKind.Word -> 0
            SuggestionKind.Local -> if (candidate.unlikely) 3 else 1
            SuggestionKind.Import -> 2
            SuggestionKind.Call, SuggestionKind.Value -> if (candidate.label.startsWith("lx.")) 3 else 2
            SuggestionKind.Snippet -> 3
            SuggestionKind.Keyword -> 4
        }
    }
}

/** 数字越小越靠前，对不上时为空。依次是：开头一致、忽略大小写一致、带点的名字最后一段一致、首字母一致、中间包含 */
internal fun rank(label: String, prefix: String, kind: SuggestionKind): Int? {
    if (prefix.isEmpty()) return 0
    val last = label.substringAfterLast('.')
    // `neri.` 开头的有几十个，刚输入 ne 时不能让它们占满
    val dotted = last.length < label.length && kind != SuggestionKind.Word && kind != SuggestionKind.Key
    return when {
        !dotted && label.startsWith(prefix) -> 0
        !dotted && label.startsWith(prefix, ignoreCase = true) -> 10
        last.startsWith(prefix, ignoreCase = true) -> 20
        prefix.length < 2 -> null
        initials(last).startsWith(prefix, ignoreCase = true) -> 30
        prefix.length > 2 && label.contains(prefix, ignoreCase = true) -> 40
        else -> null
    }
}

private fun initials(name: String): String = name.filterIndexed { index, char -> index == 0 || char.isUpperCase() }
