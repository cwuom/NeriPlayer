package moe.ouom.neriplayer.mod.pack

/**
 * 包里的路径怎么写。一律从包的根目录算起，用 / 分隔，开头没有斜杠
 *
 * 这些文件从不按自己的路径写到磁盘上，路径只是名字。仍然不收 `..` 这类写法，免得编辑器和电脑上的工具各有各的理解
 */
object PackPaths {
    /** 清单写在它开头的注释里，应用从它开始执行 */
    const val ENTRY = "mod.js"

    /** 翻译放在这里，每种语言一个文件，例如 `i18n/zh.json` */
    const val WORDS = "i18n/"
    const val MAX_CHARS = 160
    const val MAX_DEPTH = 8

    private val code = setOf("js", "json", "agsl", "glsl", "svg", "html", "css", "txt")
    private val material = setOf(
        "png", "jpg", "jpeg", "webp", "gif", "avif", "mp3", "ogg", "opus", "m4a", "aac", "wav", "flac", "ttf", "otf",
        "md", "csv", "lrc", "xml", "bin", "dat"
    )

    /** 能用 import 引用的种类。js 之外的得到的是内容本身 */
    val IMPORTABLE: Set<String> = code

    /** 装得进来的全部种类。其余的留在外面，写进日志，不影响安装 */
    val KNOWN: Set<String> = code + material

    private val leading = Regex("^(\\.?/)+")

    /** 脚本的路径会出现在报错和引用里，只用这几种字符，两头才认得出彼此 */
    private val scriptSegment = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]*")

    /** 电脑上的工具顺手放进来的，不值得告诉谁 */
    private val clutter = Regex("(^|/)(\\.[^./]|__MACOSX|node_modules|Thumbs\\.db|desktop\\.ini)", RegexOption.IGNORE_CASE)

    fun extension(path: String): String = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    fun isScript(path: String): Boolean = extension(path) == "js"

    /** `neri-mod.d.ts` 和 `jsconfig.json` 只给电脑上的编辑器用 */
    fun isClutter(path: String): Boolean =
        clutter.containsMatchIn(path) || path.endsWith(".d.ts", ignoreCase = true) || path.substringAfterLast('/') in setOf("jsconfig.json", "package.json", "package-lock.json")

    /** 脚本里写的路径，开头的 ./ 和 / 都可以不写 */
    fun clean(path: String): String = path.replace(leading, "")

    /** [from] 里写着引用 [written] 时指的是哪个文件，和引擎的规则一样。不是模组里的文件时为空 */
    fun resolve(from: String, written: String): String? {
        val folders = when {
            written.startsWith("/") -> ArrayList()
            written.startsWith("./") || written.startsWith("../") -> from.split('/').dropLast(1).toMutableList()
            else -> return null
        }
        for (step in written.split('/')) when (step) {
            "", "." -> Unit
            ".." -> if (folders.removeLastOrNull() == null) return null
            else -> folders += step
        }
        return folders.joinToString("/")
    }

    /** 在 [from] 里引用 [to] 时该怎么写 */
    fun relative(from: String, to: String): String {
        val here = from.split('/').dropLast(1)
        val there = to.split('/')
        val shared = here.indices.takeWhile { it < there.size - 1 && here[it] == there[it] }.size
        return "../".repeat(here.size - shared).ifEmpty { "./" } + there.drop(shared).joinToString("/")
    }

    /** 把 [path] 写进代码时用哪种引号。路径里可能有单引号和反引号，但没有双引号和反斜杠，所以 [wanted] 包不住时换成双引号 */
    fun quoteFor(path: String, wanted: Char = '\''): Char = if (wanted in path || wanted == '`' && "\${" in path) '"' else wanted

    /** 路径哪里不对，没有问题时为空。文字写给开发者看 */
    fun problemOf(path: String): String? {
        val segments = path.split('/')
        return when {
            path.isEmpty() || path.length > MAX_CHARS -> "a path has 1 to $MAX_CHARS characters"
            segments.size > MAX_DEPTH -> "at most $MAX_DEPTH folders deep"
            segments.any { it.isEmpty() || it == "." || it == ".." } -> "no empty folders, . or .."
            path.any { it < ' ' || it in "\\:*?\"<>|\u007f" } -> "no \\ : * ? \" < > |"
            segments.any { it != it.trim() || it.endsWith('.') } -> "no spaces at the ends of a name and no dot at the end"
            isScript(path) && !segments.all(scriptSegment::matches) -> "only letters, digits, _ . - in the path of a script"
            else -> null
        }
    }
}
