package moe.ouom.neriplayer.mod.authoring.script

/**
 * 顺着分词结果走一遍，记下每一层括号属于谁，由此知道光标处该写什么
 *
 * 只认模组常见的写法，认不出来就当作普通代码，不影响其他部分
 */
class ScriptReader(private val text: String, private val api: ScriptApi) {
    private val calls = ArrayList<ScriptCall>()
    private val hosts = ArrayList<ScriptMention>()
    private val needs = ArrayList<ScriptMention>()
    private val unknown = ArrayList<ScriptMention>()
    private val names = HashMap<String, Int>()
    private val properties = LinkedHashMap<String, HashSet<String>>()
    private val variables = HashMap<String, String>()
    private val headerEnd = headerEnd(text)
    private val frames = ArrayList<ScriptFrame>()
    private val top: ScriptFrame? get() = frames.lastOrNull()

    /** 当前位置之前的一串名字，例如 `neri.http.fetch`。前面不是名字时为空 */
    private var path = ""
    private var pathStart = 0
    private var previous = Previous.Operator

    /** `const response = await …` 里等着确定写法的变量 */
    private var assigning: String? = null

    /** 正在读的最外层函数或变量，不在里面时为空 */
    private var owner: String? = null
    private var place: ScriptPlace? = null

    /** [caret] 小于 0 时不判断光标处的内容 */
    fun read(tokens: ScriptTokens, caret: Int = -1): ScriptReading {
        for (index in 0 until tokens.size) {
            val start = tokens.start(index)
            val end = tokens.end(index)
            val style = tokens.style(index)
            if (caret >= 0 && place == null) place = placeAt(caret, start, end, style)
            step(style, start, end)
        }
        if (caret >= 0 && place == null) place = writing(caret)
        return ScriptReading(tokens, calls, hosts, needs, unknown, names, properties, place ?: ScriptPlace.Nowhere, headerEnd, settingKeys())
    }

    private fun settingKeys(): List<String> = SETTING_KEY.findAll(text.substring(0, headerEnd)).map { it.groupValues[1] }.toList()

    // ---------- 光标 ----------

    private fun placeAt(caret: Int, start: Int, end: Int, style: ScriptStyle): ScriptPlace? = when {
        caret <= start -> writing(caret)
        caret > end -> null
        else -> when (style) {
            ScriptStyle.Comment, ScriptStyle.Tag -> inComment(caret, start, end)
            ScriptStyle.Text -> inText(caret, start, end)
            ScriptStyle.Number -> ScriptPlace.Nowhere
            ScriptStyle.Name, ScriptStyle.Keyword -> writing(start)
            ScriptStyle.Symbol -> null
        }
    }

    private fun inComment(caret: Int, start: Int, end: Int): ScriptPlace? = when {
        caret < headerEnd || (headerEnd == 0 && text.trimStart().startsWith("/*")) -> ScriptPlace.Header(caret)
        caret == end && !text.startsWith("//", start) && text.startsWith("*/", end - 2) -> null
        else -> ScriptPlace.Nowhere
    }

    private fun inText(caret: Int, start: Int, end: Int): ScriptPlace? {
        val quote = text[start]
        if (caret == end && end - start > 1 && text[end - 1] == quote) return null
        if (quote != '\'' && quote != '"') return ScriptPlace.Nowhere
        val expected = expected()
        return ScriptPlace.Quoted(start + 1, expected.options, expected.list)
    }

    private fun writing(from: Int): ScriptPlace {
        val frame = top
        return when {
            previous == Previous.Dot -> ScriptPlace.Member(from, path.removePrefix(GLOBAL), shapeOf(path))
            previous == Previous.Declaration -> ScriptPlace.Nowhere
            frame == null || !frame.wantsKey -> ScriptPlace.Word(from, expected().options)
            frame.shape.isNullOrEmpty() -> ScriptPlace.Nowhere
            else -> ScriptPlace.Key(from, checkNotNull(frame.shape), frame.keys, frame.pattern)
        }
    }

    /** `state.song` 这样一层层往下找 */
    private fun shapeOf(owner: String): String? {
        val steps = owner.split('.')
        var shape = variables[steps[0]] ?: api.shapeOfVariable(steps[0])
        for (step in steps.drop(1)) shape = api.shape(shape)?.members?.firstOrNull { it.name == step }?.shape
        return shape
    }

    // ---------- 逐个读 ----------

    private fun step(style: ScriptStyle, start: Int, end: Int) = when (style) {
        ScriptStyle.Comment, ScriptStyle.Tag -> Unit
        ScriptStyle.Name -> name(text.substring(start, end), start)
        ScriptStyle.Text -> literal(start, end)
        ScriptStyle.Symbol -> symbol(text[start], start)
        ScriptStyle.Keyword -> keyword(text.substring(start, end))
        ScriptStyle.Number -> settle(Previous.Value)
    }

    private fun name(word: String, start: Int) {
        if (previous == Previous.Dot) {
            val before = path
            path = if (path.isEmpty() || path.length > MAX_PATH) "" else "$path.$word"
            // 接口自己的名字另外检查，不当作用户定义的字段
            if (path.startsWith(NERI)) check(word, start) else properties.getOrPut(word) { HashSet(1) } += before
        } else {
            names.merge(word, 1, Int::plus)
            path = word
            pathStart = start
            if (top?.wantsKey == true) key(word, start)
            if (previous == Previous.Declaration) assigning = word
            if (frames.isEmpty()) owner = word.takeIf { previous == Previous.Declaration }
        }
        previous = Previous.Name
    }

    private fun check(word: String, start: Int) {
        val entry = api.find(path)
        entry?.needs?.let { needs += ScriptMention(it, pathStart, owner) }
        // 点后面还没写完就换行的，下一行的开头不是它的成员
        if ('\n' in text.substring(text.lastIndexOf('.', start), start)) return
        if (entry == null && api.membersOf(path.substringBeforeLast('.')).isNotEmpty()) unknown += ScriptMention(word, start)
    }

    private fun key(word: String, start: Int) {
        val frame = top ?: return
        frame.name(word)
        member(frame)?.needs?.let { needs += ScriptMention(it, start) }
    }

    private fun keyword(word: String) {
        path = ""
        when (word) {
            "return" -> top?.returning = true
            "await", "async" -> return
            else -> top?.returning = false
        }
        previous = when (word) {
            "const", "let", "var", "function", "class" -> Previous.Declaration
            "else", "try", "finally", "do" -> Previous.Statement
            else -> Previous.Operator
        }
    }

    private fun literal(start: Int, end: Int) {
        val closed = end - start > 1 && text[end - 1] == text[start]
        val content = text.substring(start + 1, if (closed) end - 1 else end)
        if (text[start] == '}') frames.removeLastOrNull() else quoted(content, start)
        if (content.startsWith("http") && field() !in SHOWN) ADDRESS.find(content)?.let { hosts += ScriptMention(it.groupValues[1].lowercase(), start + 1) }
        settle(Previous.Value)
        if (content.endsWith("\${") && text[start] in "`}") {
            frames += ScriptFrame('$')
            previous = Previous.Operator
        }
    }

    /** 正在填的字段。写成一列的，看这一列填的是哪个 */
    private fun field(): String? = (if (top?.isList == true) frames.getOrNull(frames.size - 2) else top)?.key

    private fun quoted(content: String, start: Int) {
        val frame = top ?: return
        if (frame.wantsKey) key(content, start)
        val call = frame.call ?: return
        if (frame.argument != 0 || call.first != null) return
        call.first = content
        val list = frame.entry?.args?.firstOrNull() ?: return
        // neri.has() 只是在问有没有，不算用到
        val word = if (list == FEATURES) null else api.words(list).firstOrNull { it.name == content }
        (if (list == ScriptApi.PERMISSIONS) word?.name else word?.needs)?.let { needs += ScriptMention(it, call.offset) }
    }

    private fun settle(next: Previous) {
        path = ""
        previous = next
    }

    private fun symbol(char: Char, offset: Int) = when (char) {
        '(' -> open(parenthesis())
        '{' -> open(brace())
        '[' -> open(bracket())
        ')' -> close(Previous.Closed)
        '}', ']' -> close(Previous.Value)
        '.' -> {
            if (previous != Previous.Name) path = ""
            previous = Previous.Dot
        }
        '>' -> arrow(offset)
        ',' -> {
            top?.next()
            settle(Previous.Operator)
        }
        ':' -> {
            top?.wantsKey = false
            settle(Previous.Operator)
        }
        ';' -> {
            top?.returning = false
            settle(Previous.Statement)
        }
        // `a?.b` 里的问号不打断前面的名字
        '?' -> if (text.getOrNull(offset + 1) != '.') settle(Previous.Operator) else Unit
        else -> settle(Previous.Operator)
    }

    private fun arrow(offset: Int) {
        val isArrow = text.getOrNull(offset - 1) == '='
        if (isArrow) top?.arrowed = true
        settle(if (isArrow) Previous.Arrow else Previous.Operator)
    }

    // ---------- 括号 ----------

    private fun open(frame: ScriptFrame) {
        frames += frame
        settle(Previous.Operator)
    }

    private fun close(next: Previous) {
        frames.removeLastOrNull()
        settle(next)
    }

    private fun parenthesis(): ScriptFrame {
        val frame = ScriptFrame('(')
        val owner = top
        if (owner != null && owner.wantsKey && previous == Previous.Name) {
            // `search(query, page) { … }`：对象里的方法，不是调用
            owner.wantsKey = false
        } else if (previous == Previous.Name) {
            call(frame)
        } else {
            val outer = expected()
            frame.expected = if (outer.input != null) Expected(outer.input, pattern = true) else outer
        }
        return frame
    }

    private fun call(frame: ScriptFrame) {
        val name = path.removePrefix(GLOBAL)
        val call = ScriptCall(name, pathStart)
        calls += call
        val entry = api.find(name)
        frame.call = call
        frame.entry = entry
        if (entry == null && name.substringAfterLast('.') in MAPPING) {
            frame.expected = Expected(returns = api.elementOf(expected().shape))
        }
        val variable = assigning ?: return
        assigning = null
        entry?.returns?.let { variables[variable] = it }
    }

    private fun brace(): ScriptFrame {
        val frame = ScriptFrame('{')
        when (previous) {
            Previous.Arrow -> {
                frame.returns = expected().shape.orEmpty()
                top?.arrowed = false
            }
            // 对象里的方法。其余的是 if、for、function
            Previous.Closed -> if (top?.key != null) frame.returns = expected().returns.orEmpty()
            Previous.Operator -> frame.fill(expected())
            else -> Unit
        }
        return frame
    }

    private fun bracket(): ScriptFrame {
        val frame = ScriptFrame('[')
        if (previous == Previous.Operator || previous == Previous.Arrow) {
            val outer = expected()
            frame.expected = Expected(api.elementOf(outer.shape), options = outer.options, list = outer.list)
        }
        return frame
    }

    private fun member(frame: ScriptFrame): ApiEntry? = frame.key?.let { key -> api.shape(frame.shape)?.members?.firstOrNull { it.name == key } }

    /** 当前位置要填什么 */
    private fun expected(): Expected {
        val frame = top ?: return NONE
        if (frame.returning) return Expected(frames.asReversed().firstNotNullOfOrNull(ScriptFrame::returns))
        val wanted = frame.expected ?: frame.entry?.let { argument(it, frame) } ?: value(frame)
        return if (frame.arrowed) Expected(wanted.returns) else wanted
    }

    private fun value(frame: ScriptFrame): Expected {
        val member = member(frame) ?: return NONE
        return Expected(member.shape, member.input, member.returns, options = member.values.map { ApiEntry(it) } + api.words(member.words))
    }

    private fun argument(entry: ApiEntry, frame: ScriptFrame): Expected = argument(entry.args.getOrNull(frame.argument), frame.call?.first, entry.shape)

    /** 既能写一个词，也能写成对象时，[orShape] 是对象的写法 */
    private fun argument(kind: String?, first: String?, orShape: String?): Expected = when {
        kind.isNullOrEmpty() -> NONE
        kind.startsWith("#") -> Expected(orShape, options = api.words(kind), list = kind)
        kind == "@lx" -> Expected(input = "LxRequest")
        kind[0] == '@' && api.shape(kind.drop(1)) != null -> Expected(input = kind.drop(1))
        kind.startsWith("@") -> {
            val target = api.words(if (kind == "@handler") "#hooks" else "#events").firstOrNull { it.name == first }
            Expected(input = target?.input, returns = target?.returns)
        }
        else -> Expected(kind)
    }

    private enum class Previous { Operator, Statement, Name, Dot, Value, Closed, Arrow, Declaration }

    private companion object {
        const val NERI = "neri."
        const val GLOBAL = "globalThis."
        const val FEATURES = "#features"
        const val MAX_PATH = 200
        val NONE = Expected()

        /** 逐项转换的写法，回调返回的就是数组里的每一项 */
        val MAPPING = setOf("map", "flatMap")
        /** 只显示给用户看的文字和允许来访的网站，里面的网址不会被访问 */
        val SHOWN = setOf("placeholder", "hint", "title", "description", "origins")
        val SETTING_KEY = Regex("""@setting\s.*?"key"\s*:\s*"(\w+)"""")
        val ADDRESS = Regex("""^https?://([A-Za-z0-9.-]+(?::\d+)?)""")
    }
}

/** [shape] 是要写的对象，[input] 和 [returns] 是要写的回调收到和返回的对象，[options] 是能选的词 */
internal class Expected(
    val shape: String? = null,
    val input: String? = null,
    val returns: String? = null,
    val options: List<ApiEntry> = emptyList(),
    val list: String? = null,
    val pattern: Boolean = false
)

/** 一层没有闭合的括号 */
internal class ScriptFrame(private val open: Char) {
    val isList: Boolean get() = open == '['
    var call: ScriptCall? = null
    var entry: ApiEntry? = null
    var argument = 0

    /** 对象的写法。[wantsKey] 为真时下一个词是它的键 */
    var shape: String? = null
    var wantsKey = false
    var pattern = false
    var key: String? = null
    val keys = LinkedHashSet<String>()

    /** 直接指定这一层要填什么，不再由 [entry] 推算 */
    var expected: Expected? = null

    /** 函数体里 return 的内容。空文本表示知道是函数，但不知道返回什么 */
    var returns: String? = null
    var returning = false

    /** 已经写到 `=>` 后面 */
    var arrowed = false
    private var isObject = false

    fun fill(value: Expected) {
        shape = value.shape
        pattern = value.pattern
        wantsKey = true
        isObject = true
    }

    fun name(word: String) {
        key = word
        keys += word
    }

    fun next() {
        argument++
        arrowed = false
        if (open != '{' || !isObject) return
        key = null
        wantsKey = true
    }
}

/** 文件开头那段注释的结尾，开头不是注释时为 0 */
internal fun headerEnd(text: String): Int {
    val start = text.indexOfFirst { !it.isWhitespace() && it != '\uFEFF' }
    if (start < 0 || !text.startsWith("/*", start)) return 0
    val end = text.indexOf("*/", start + 2)
    return if (end < 0) 0 else end + 2
}
