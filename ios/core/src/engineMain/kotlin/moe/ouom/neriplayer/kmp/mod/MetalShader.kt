package moe.ouom.neriplayer.kmp.mod

import moe.ouom.neriplayer.ui.playback.visual.mod.ModLiveStrips

/**
 * 换成 Metal 写法的模组着色器。
 *
 * [inputs] 是它声明的 uniform，按顺序每个占缓冲区里的一个 float4。它要读的图按 [ShaderImage] 的顺序放在对应的贴图位置上
 */
class MetalShader internal constructor(val source: String, val inputs: List<ShaderInput>, private val images: Set<ShaderImage>) {
    val usesImage: Boolean get() = ShaderImage.COVER in images
    val usesSpectrum: Boolean get() = ShaderImage.SPECTRUM in images
    val usesWaveform: Boolean get() = ShaderImage.WAVEFORM in images

    internal companion object {
        /** 写法不合规时抛 IllegalArgumentException，说明里带行号，会写进模组的日志 */
        fun translate(agsl: String): MetalShader = ShaderTranslator(agsl).translate()
    }
}

data class ShaderInput(val name: String, val size: Int)

/** 着色器能读的图。[points] 是一条一个点高的图有几个点，封面的大小要画的时候才知道 */
internal enum class ShaderImage(val word: String, val points: Int?) {
    COVER("image", null), SPECTRUM(ModLiveStrips.SPECTRUM, ModLiveStrips.BANDS), WAVEFORM(ModLiveStrips.WAVEFORM, ModLiveStrips.POINTS);

    companion object {
        fun named(word: String): ShaderImage? = entries.firstOrNull { it.word == word }
    }
}

/**
 * 把安卓的 AGSL 逐词改写成 Metal。
 *
 * 脚本不可信，而 Metal 比 AGSL 能做的多得多：指针、强制转换、不会结束的循环。所以这里只认 AGSL 有的写法，
 * 脚本起的每个名字都加上前缀，碰不到 Metal 自己的关键字和函数；循环改写成次数写死的，显卡不会卡住
 */
private class ShaderTranslator(agsl: String) {
    private class Token(val text: String, val line: Int) {
        val isWord get() = text[0].isLetter() || text[0] == '_'
        val isNumber get() = text[0].isDigit() || text[0] == '.' && text.length > 1
    }

    private val tokens = scan(agsl)
    private val out = StringBuilder()
    private var writtenLine = 1
    private val inputs = ArrayList<ShaderInput>()
    private val members = StringBuilder()
    private val images = LinkedHashSet<ShaderImage>()
    private val functions = HashMap<String, Int>()
    private val structs = HashSet<String>()

    /** 结构体里和 `.st` 这类取分量的写法同名的成员 */
    private val fields = HashSet<String>()

    /** 循环次数要在编译前算出来，所以常量的值也要记下。两处同名却不同值的记成 null，不拿来用 */
    private val constants = HashMap<String, Double?>()

    /** 循环体的最后一个词 → 要补几个右括号 */
    private val closing = HashMap<Int, Int>()
    private var loops = 0

    private fun text(index: Int) = tokens.getOrNull(index)?.text.orEmpty()

    private fun fail(index: Int, reason: String): Nothing =
        throw IllegalArgumentException("line ${tokens.getOrNull(index)?.line ?: tokens.lastOrNull()?.line ?: 1}: $reason")

    private fun check(condition: Boolean, index: Int, reason: () -> String) {
        if (!condition) fail(index, reason())
    }

    fun translate(): MetalShader {
        require(tokens.isNotEmpty()) { "the shader is empty" }
        survey()
        var index = 0
        while (index < tokens.size) index = topLevel(index)
        val main = functions["main"] ?: throw IllegalArgumentException("the shader has no main function")
        check(text(main + 2).let { types[it] } == "float2" && text(main + 4) == ")", main) { "main takes one float2" }
        checkWork(main)
        return MetalShader(assemble(), inputs, images)
    }

    // region 先看一遍：有哪些函数、结构体和常量

    private fun survey() {
        var depth = 0
        tokens.forEachIndexed { index, token ->
            when (token.text) {
                "{" -> depth++
                "}" -> check(--depth >= 0, index) { "unexpected }" }
                "struct" -> {
                    structs += text(index + 1)
                    (index + 3 until match(index + 2)).map(::text).filterTo(fields, ::isSwizzle)
                }
                "const" -> constant(index)
                "(" -> if (depth == 0 && isType(text(index - 2)) && tokens[index - 1].isWord && text(match(index) + 1) == "{") {
                    check(functions.put(text(index - 1), index - 1) == null, index) { "${text(index - 1)} is defined twice" }
                }
            }
        }
        check(depth == 0, tokens.lastIndex) { "a } is missing" }
    }

    private fun constant(index: Int) {
        val at = index + if (text(index + 1) in precisions) 2 else 1
        if (types[text(at)] !in setOf("int", "float") || text(at + 2) != "=") return
        val end = (at + 3 until tokens.size).firstOrNull { text(it) == ";" } ?: return
        val found = value(at + 3, end)
        constants[text(at + 1)] = if (text(at + 1) in constants && constants[text(at + 1)] != found) null else found
    }

    private fun isType(word: String) = word in types || word in structs || word == "void"

    /** 与 [open] 处的括号配对的那一个 */
    private fun match(open: Int): Int {
        val from = text(open)
        val to = when (from) { "(" -> ")"; "{" -> "}"; else -> "]" }
        var depth = 0
        for (index in open until tokens.size) {
            if (text(index) == from) depth++
            if (text(index) == to && --depth == 0) return index
        }
        fail(open, "a $to is missing")
    }

    // endregion

    // region 改写

    private fun topLevel(start: Int): Int = when (text(start)) {
        ";" -> start + 1
        "layout" -> match(start + 1) + 1
        "precision" -> until(start, ";") + 1
        "uniform" -> uniform(start + 1)
        "struct" -> {
            val end = match(start + 2)
            copy(start, end, inStruct = true)
            check(text(end + 1) == ";", end) { "a ; is missing" }
            put(end, "} ;")
            end + 2
        }
        else -> {
            val brace = until(start, "{", ";")
            val end = if (text(brace) == "{") match(brace) else brace
            if (text(start) == "const" && text(brace) == ";" && types[text(start + 1)] == "int" && constants[text(start + 2)] != null) {
                // 数组的长度只能用真正的整数常量
                put(start, "enum : int { m_${text(start + 2)} = ${constants[text(start + 2)]?.toInt()} } ;")
            } else if (text(brace) == "{" || text(start + 2) != "(") {
                // 只写了开头的函数声明不用管，成员函数不讲先后
                copy(start, end + 1, inStruct = false)
            }
            end + 1
        }
    }

    private fun until(start: Int, vararg marks: String): Int =
        (start until tokens.size).firstOrNull { text(it) in marks } ?: fail(start, "a ${marks.last()} is missing")

    private fun uniform(start: Int): Int {
        var index = if (text(start) in precisions) start + 1 else start
        val written = text(index)
        val end = until(index, ";")
        if (written == "shader") {
            val image = ShaderImage.named(text(index + 1))
            check(image != null && index + 2 == end, index) { "a shader can only read " + ShaderImage.entries.joinToString { it.word } }
            images += image!!
            return end + 1
        }
        val type = types[written] ?: fail(index, "unknown uniform type $written")
        index++
        while (index < end) {
            val name = text(index)
            check(tokens[index].isWord, index) { "a uniform needs a name" }
            if (text(index + 1) == "[") {
                val length = value(index + 2, match(index + 1))?.toInt() ?: fail(index, "the array length must be a number")
                check(length in 1..MAX_ARRAY, index) { "the array is too long" }
                members.append("    $type m_$name[$length] = {};\n")
                index = match(index + 1)
            } else {
                val size = sizes[type]
                if (size == null) members.append("    $type m_$name = $type(0);\n") else {
                    members.append("    $type m_$name;\n")
                    inputs += ShaderInput(name, size)
                }
            }
            index++
            if (index < end) check(text(index++) == ",", index) { "a , is missing" }
        }
        return end + 1
    }

    /** 逐词写出 [start] 到 [end]（不含）。[inStruct] 时在写结构体的成员 */
    private fun copy(start: Int, end: Int, inStruct: Boolean) {
        var index = start
        var byReference = false
        while (index < end) {
            val token = tokens[index]
            val word = token.text
            inspect(index)
            when {
                word == "for" -> index = loop(index) - 1
                !token.isWord -> put(index, word)
                text(index - 1) == "." -> put(index, member(index))
                word == "in" || word in precisions -> Unit
                word == "out" || word == "inout" -> {
                    byReference = true
                    put(index, "thread")
                }
                word in forbidden -> fail(index, "$word is not supported")
                word in keywords -> put(index, word)
                word in types || word in structs -> {
                    put(index, types[word] ?: "m_$word")
                    if (byReference) put(index, "&")
                    byReference = false
                }
                images.any { it.word == word } && text(index + 1) == "." && text(index + 2) == "eval" && text(index + 3) == "(" -> {
                    put(index, "n_eval_$word (")
                    index += 3
                }
                word in builtins && text(index + 1) == "(" && word !in functions -> put(index, "n_$word")
                inStruct && isSwizzle(word) -> put(index, word)
                else -> put(index, "m_$word")
            }
            repeat(closing.remove(index) ?: 0) { put(index, "}") }
            index++
        }
    }

    private fun member(index: Int): String {
        val word = text(index)
        return when {
            !isSwizzle(word) -> "m_$word"
            word in fields -> word
            word.all { it in "stpq" } -> word.map { "xyzw"["stpq".indexOf(it)] }.joinToString("")
            else -> word
        }
    }

    private fun isSwizzle(word: String) = word.length <= 4 && swizzles.any { set -> word.all { it in set } }

    /** 只有 AGSL 没有、Metal 却有的写法要拦下来：取地址、指针、强制转换、匿名函数和属性 */
    private fun inspect(index: Int) {
        val before = text(index - 1)
        val previous = tokens.getOrNull(index - 1)
        val afterValue = previous != null && (previous.isNumber || previous.isWord && !isType(before) && before !in keywords || before == ")" || before == "]")
        when (text(index)) {
            "*", "/" -> check(afterValue, index) { "unexpected ${text(index)}" }
            "&&", "||" -> check(!isType(before), index) { "unexpected ${text(index)}" }
            "[" -> check(afterValue, index) { "unexpected [" }
            "{" -> check(before in setOf(")", "else", ";", "{", "}", "") || text(index - 2) == "struct", index) { "unexpected {" }
            ":" -> check(before != ":", index) { "unexpected :" }
            ")" -> check(!(isType(before) && text(index - 2) == "("), index) { "a type cannot be used like this" }
        }
    }

    private fun put(index: Int, text: String) {
        val line = tokens.getOrNull(index)?.line ?: writtenLine
        // 换行留在原来的位置，编译报错时的行号才对得上
        while (writtenLine < line) {
            out.append('\n')
            writtenLine++
        }
        out.append(text).append(' ')
    }

    // endregion

    // region 循环

    private class Range(val from: Double, val step: Double, val count: Int)

    /** 返回循环体第一个词的位置 */
    private fun loop(start: Int): Int {
        check(text(start + 1) == "(", start) { "a ( is missing" }
        val close = match(start + 1)
        val range = range(start, close)
        val type = types.getValue(text(start + 2))
        val name = text(start + 3)
        val counter = "g_${loops++}"
        val written = if (type == "int") "${range.from.toInt()} + $counter * ${range.step.toInt()}" else "${number(range.from)} + float($counter) * ${number(range.step)}"
        put(start, "for (int $counter = 0; $counter < ${range.count}; ++$counter) { const $type m_$name = $written;")
        val end = statementEnd(close + 1)
        closing[end] = (closing[end] ?: 0) + 1
        return close + 1
    }

    /** 只有写成 `for (int i = 0; i < 4; i++)` 这样、次数事先算得出来的循环才能用，和 AGSL 的规矩一样 */
    private fun range(start: Int, close: Int): Range {
        val shape = "a loop must look like for (int i = 0; i < 4; i++) with fixed numbers"
        val name = text(start + 3)
        val first = until(start, ";")
        val second = until(first + 1, ";")
        check(types[text(start + 2)] in setOf("int", "float") && text(start + 4) == "=" && second < close && text(first + 1) == name, start) { shape }
        val from = value(start + 5, first) ?: fail(start, shape)
        val limit = value(first + 3, second) ?: fail(start, shape)
        val step = when {
            text(second + 1) == name && second + 3 == close && text(second + 2) == "++" -> 1.0
            text(second + 1) == name && second + 3 == close && text(second + 2) == "--" -> -1.0
            text(second + 2) == name && second + 3 == close && text(second + 1) == "++" -> 1.0
            text(second + 2) == name && second + 3 == close && text(second + 1) == "--" -> -1.0
            text(second + 1) == name && text(second + 2) == "+=" -> value(second + 3, close)
            text(second + 1) == name && text(second + 2) == "-=" -> value(second + 3, close)?.unaryMinus()
            else -> null
        } ?: fail(start, shape)
        fun goesOn(value: Double) = when (text(first + 2)) {
            "<" -> value < limit
            "<=" -> value <= limit
            ">" -> value > limit
            ">=" -> value >= limit
            "!=" -> value != limit
            else -> fail(start, shape)
        }
        var count = 0
        while (goesOn(from + count * step)) check(++count <= MAX_TURNS, start) { "the loop runs too many times" }
        return Range(from, step, count)
    }

    /** 一条语句的最后一个词 */
    private fun statementEnd(start: Int): Int = when (text(start)) {
        "{" -> match(start)
        "for" -> statementEnd(match(start + 1) + 1)
        "if" -> {
            val end = statementEnd(match(start + 1) + 1)
            if (text(end + 1) == "else") statementEnd(end + 2) else end
        }
        else -> until(start, ";")
    }

    /** 只有数字、四则运算和已知常量的式子才算得出来 */
    private fun value(start: Int, end: Int): Double? = Sum(start, end).run { sum().takeIf { index == end } }?.takeIf(Double::isFinite)

    private inner class Sum(var index: Int, private val end: Int) {
        private fun take(mark: String): Boolean = (index < end && text(index) == mark).also { if (it) index++ }

        fun sum(): Double? {
            var total = product() ?: return null
            while (true) total = if (take("+")) total + (product() ?: return null) else if (take("-")) total - (product() ?: return null) else return total
        }

        private fun product(): Double? {
            var total = single() ?: return null
            while (true) total = if (take("*")) total * (single() ?: return null) else if (take("/")) total / (single() ?: return null) else return total
        }

        private fun single(): Double? {
            if (take("-")) return single()?.unaryMinus()
            if (index < end && types[text(index)] in setOf("int", "float")) index++
            if (take("(")) return sum()?.takeIf { take(")") }
            if (index >= end) return null
            val word = text(index++)
            return if (tokens[index - 1].isNumber) word.toDoubleOrNull() else constants[word]
        }
    }

    private fun number(value: Double) = value.toFloat().toString().let { if ('.' in it || 'e' in it || 'E' in it) it else "$it.0" }

    // endregion

    // region 工作量

    /** 循环套循环、函数套函数加起来不能太多，也不能自己调用自己 */
    private fun checkWork(main: Int) {
        val known = HashMap<String, Double>()
        val open = HashSet<String>()
        fun work(name: String): Double = known.getOrPut(name) {
            val at = functions.getValue(name)
            check(open.add(name), at) { "$name calls itself" }
            val body = match(at + 1) + 1
            val end = match(body)
            val turns = ArrayDeque<Pair<Int, Double>>()
            var times = 1.0
            var total = 0.0
            for (index in body..end) {
                if (text(index) == "for") {
                    val close = match(index + 1)
                    turns.addLast(statementEnd(close + 1) to times)
                    times *= range(index, close).count.coerceAtLeast(1)
                }
                total += times
                if (text(index) in functions && text(index + 1) == "(" && text(index - 1) != ".") total += times * work(text(index))
                while (turns.lastOrNull()?.first == index) times = turns.removeLast().second
            }
            open -= name
            total
        }
        check(work("main") <= MAX_WORK, main) { "the shader does too much work for every pixel" }
    }

    // endregion

    private fun assemble(): String = buildString {
        append(PRELUDE)
        append("struct Mod {\n").append(members)
        if (ShaderImage.COVER in images) append("    float2 n_size;\n")
        images.forEach { image ->
            append("    metal::texture2d<float> n_${image.word};\n    float4 n_eval_${image.word}(float2 at) {\n")
            append("        constexpr metal::sampler smooth(metal::filter::linear, metal::address::clamp_to_edge);\n")
            if (image.points != null) append("        return n_${image.word}.sample(smooth, float2(at.x / ${image.points}, 0.5));\n    }\n")
            else {
                append("        float2 spot = at / n_size;\n")
                append("        return spot.x < 0 || spot.y < 0 || spot.x > 1 || spot.y > 1 ? float4(0) : n_${image.word}.sample(smooth, spot);\n    }\n")
            }
        }
        append("#line 1\n").append(out).append("\n};\n")
        append("fragment float4 modFragment(float4 at [[position]], constant float4 *inputs [[buffer(0)]], constant float4 &frame [[buffer(1)]]")
        images.forEach { append(", metal::texture2d<float> ${it.word} [[texture(${it.ordinal})]]") }
        append(") {\n    Mod mod;\n")
        if (ShaderImage.COVER in images) append("    mod.n_size = frame.xy;\n")
        images.forEach { append("    mod.n_${it.word} = ${it.word};\n") }
        inputs.forEachIndexed { index, input -> append("    mod.m_${input.name} = inputs[$index]${"." + "xyzw".take(input.size)};\n") }
        append("    return metal::clamp(mod.m_main(at.xy), 0.0, 1.0) * frame.z;\n}\n")
    }

    private companion object {
        const val MAX_ARRAY = 64
        const val MAX_TURNS = 4_096
        /** 每个像素大约执行多少个词。普通的动效几千，光线步进几万 */
        const val MAX_WORK = 400_000.0
        const val MAX_CHARS = 64 * 1024

        val precisions = setOf("highp", "mediump", "lowp")
        val keywords = setOf("const", "if", "else", "return", "break", "continue", "true", "false", "struct", "for")
        val forbidden = setOf("while", "do", "switch", "case", "default", "goto", "discard", "uniform", "layout")
        val swizzles = listOf("xyzw", "rgba", "stpq")
        val types: Map<String, String> = buildMap {
            for ((from, to) in listOf("float" to "float", "half" to "float", "int" to "int", "short" to "int", "bool" to "bool")) {
                put(from, to)
                for (size in 2..4) put("$from$size", "$to$size")
            }
            for (size in 2..4) {
                put("vec$size", "float$size")
                put("ivec$size", "int$size")
                put("bvec$size", "bool$size")
                put("mat$size", "float${size}x$size")
                for (rows in 2..4) for (from in listOf("float", "half")) put("$from${size}x$rows", "float${size}x$rows")
            }
            put("void", "void")
        }
        val sizes = mapOf("float" to 1, "float2" to 2, "float3" to 3, "float4" to 4)
        private const val ONE = "sin cos tan asin acos exp exp2 log log2 sqrt inversesqrt abs sign floor ceil fract saturate radians degrees round trunc"
        val builtins = (
            "$ONE atan min max mod pow step clamp mix smoothstep length distance dot cross normalize reflect refract faceforward " +
                "transpose determinant inverse matrixCompMult lessThan lessThanEqual greaterThan greaterThanEqual equal notEqual any all not " +
                "unpremul toLinearSrgb fromLinearSrgb"
            ).split(' ').toSet()

        val word = Regex("""[A-Za-z_]\w*|(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?|\+\+|--|&&|\|\||[-+*/=!<>]=|[-+*/=!<>?:;,.(){}\[\]]""")

        fun scan(agsl: String): List<Token> {
            require(agsl.length <= MAX_CHARS) { "the shader is too long" }
            val found = ArrayList<Token>()
            var line = 1
            var index = 0
            while (index < agsl.length) {
                val next = agsl[index]
                when {
                    next == '\n' -> { line++; index++ }
                    next.isWhitespace() -> index++
                    agsl.startsWith("//", index) -> index = agsl.indexOf('\n', index).takeIf { it >= 0 } ?: agsl.length
                    agsl.startsWith("/*", index) -> {
                        val end = agsl.indexOf("*/", index + 2)
                        require(end >= 0) { "line $line: a */ is missing" }
                        line += agsl.substring(index, end).count { it == '\n' }
                        index = end + 2
                    }
                    else -> {
                        val match = requireNotNull(word.matchAt(agsl, index)) { "line $line: unexpected $next" }
                        found += Token(match.value, line)
                        index = match.range.last + 1
                    }
                }
            }
            return found
        }

        /** AGSL 的内置函数。整数会自动当小数用，向量可以和单个数混着写，Metal 自己的没有这么宽松 */
        private val PRELUDE = buildString {
            append("#include <metal_stdlib>\n")
            // 向量类型是全局的，矩阵类型却在 metal 里面
            for (size in 2..4) append("using metal::float${size}x$size;\n")
            append("static float n_f(int v) { return float(v); }\nstatic float n_f(float v) { return v; }\n")
            for (size in 2..4) append("static float$size n_f(float$size v) { return v; }\n")
            append("#define N1(name, made) template <typename A> static auto n_##name(A a) { auto v = n_f(a); return made; }\n")
            append("#define N2(name, made) template <typename A, typename B> static auto n_##name(A a, B b) { ")
            append("using T = decltype(n_f(a) + n_f(b)); T x = T(n_f(a)), y = T(n_f(b)); return made; }\n")
            append("#define N3(name, made) template <typename A, typename B, typename C> static auto n_##name(A a, B b, C c) { ")
            append("using T = decltype(n_f(a) + n_f(b) + n_f(c)); T x = T(n_f(a)), y = T(n_f(b)), z = T(n_f(c)); return made; }\n")
            val own = mapOf("inversesqrt" to "metal::rsqrt(v)", "radians" to "v * 0.017453292519943295f", "degrees" to "v * 57.29577951308232f")
            ONE.split(' ').forEach { append("N1($it, ${own[it] ?: "metal::$it(v)"})\n") }
            append("N1(atan, metal::atan(v))\nN2(atan, metal::atan2(x, y))\nN2(min, metal::min(x, y))\nN2(max, metal::max(x, y))\n")
            append("N2(mod, x - y * metal::floor(x / y))\n")
            // 负数的乘方按绝对值算。AGSL 没有规定，有的显卡会给出无效的数，画面上就是一块黑
            append("N2(pow, metal::pow(metal::abs(x), y))\nN2(step, metal::step(x, y))\n")
            append("N3(clamp, metal::min(metal::max(x, y), z))\nN3(mix, x + (y - x) * z)\n")
            append("template <typename T> static T n_ease(T v) { T t = metal::saturate(v); return t * t * (3.0f - 2.0f * t); }\n")
            append("N3(smoothstep, n_ease((z - x) / (y - x)))\n")
            append("static float n_length(float v) { return metal::abs(v); }\nstatic float n_normalize(float v) { return metal::sign(v); }\n")
            append("static float n_dot(float a, float b) { return a * b; }\n")
            for (size in 2..4) {
                val type = "float$size"
                append("static float n_length($type v) { return metal::length(v); }\nstatic $type n_normalize($type v) { return metal::normalize(v); }\n")
                append("static float n_dot($type a, $type b) { return metal::dot(a, b); }\n")
                append("static $type n_reflect($type i, $type n) { return metal::reflect(i, n); }\n")
                append("static $type n_refract($type i, $type n, float e) { return metal::refract(i, n, e); }\n")
                append("static $type n_faceforward($type n, $type i, $type r) { return metal::faceforward(n, i, r); }\n")
                append("static float${size}x$size n_matrixCompMult(float${size}x$size a, float${size}x$size b) { ")
                append("for (int i = 0; i < $size; ++i) a[i] *= b[i]; return a; }\n")
            }
            append("template <typename A, typename B> static float n_distance(A a, B b) { return n_length(a - b); }\n")
            append("static float3 n_cross(float3 a, float3 b) { return metal::cross(a, b); }\n")
            append("template <typename M> static auto n_transpose(M m) { return metal::transpose(m); }\n")
            append("template <typename M> static float n_determinant(M m) { return metal::determinant(m); }\n")
            append("static float2x2 n_inverse(float2x2 m) { return float2x2(float2(m[1].y, -m[0].y), float2(-m[1].x, m[0].x)) * (1.0f / metal::determinant(m)); }\n")
            append("static float3x3 n_inverse(float3x3 m) { float3 a = metal::cross(m[1], m[2]), b = metal::cross(m[2], m[0]), c = metal::cross(m[0], m[1]); ")
            append("return metal::transpose(float3x3(a, b, c)) * (1.0f / metal::dot(m[0], a)); }\n")
            val relations = listOf("lessThan" to "<", "lessThanEqual" to "<=", "greaterThan" to ">", "greaterThanEqual" to ">=", "equal" to "==", "notEqual" to "!=")
            relations.forEach { (name, sign) -> append("template <typename T> static auto n_$name(T a, T b) { return a $sign b; }\n") }
            append("template <typename T> static bool n_any(T v) { return metal::any(v); }\ntemplate <typename T> static bool n_all(T v) { return metal::all(v); }\n")
            append("template <typename T> static T n_not(T v) { return !v; }\n")
            append("static float4 n_unpremul(float4 c) { return float4(c.rgb / metal::max(c.a, 0.0001f), c.a); }\n")
            append("static float3 n_toLinearSrgb(float3 c) { return metal::select(metal::pow((c + 0.055f) / 1.055f, float3(2.4f)), c / 12.92f, c <= 0.04045f); }\n")
            append("static float3 n_fromLinearSrgb(float3 c) { return metal::select(1.055f * metal::pow(c, float3(1.0f / 2.4f)) - 0.055f, c * 12.92f, c <= 0.0031308f); }\n")
            append("static thread float2 &operator*=(thread float2 &v, float2x2 m) { v = v * m; return v; }\n")
            append("static thread float3 &operator*=(thread float3 &v, float3x3 m) { v = v * m; return v; }\n")
            append("vertex float4 modVertex(uint index [[vertex_id]]) { return float4(index == 1 ? 3 : -1, index == 2 ? 3 : -1, 0, 1); }\n")
        }
    }
}
