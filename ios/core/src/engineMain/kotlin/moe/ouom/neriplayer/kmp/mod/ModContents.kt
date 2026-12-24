package moe.ouom.neriplayer.kmp.mod

import moe.ouom.neriplayer.mod.authoring.script.ScriptScanner
import moe.ouom.neriplayer.mod.authoring.script.ScriptStyle
import moe.ouom.neriplayer.mod.authoring.script.ScriptTokens
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 一个文件是做什么用的，图标和怎么预览都看它 */
enum class ModFileKind { CODE, DATA, WORDS, SHADER, WEB, PICTURE, SOUND, FONT, OTHER }

data class ModFileEntry(val path: String, val sizeBytes: Long) {
    val name: String get() = path.substringAfterLast('/')
    val kind: ModFileKind get() = if (path.startsWith(PackPaths.WORDS)) ModFileKind.WORDS else kinds[PackPaths.extension(path)] ?: ModFileKind.OTHER

    /** 能当文字看 */
    val isText: Boolean get() = !ModCode.isBinary(path)

    private companion object {
        val kinds = mapOf(
            ModFileKind.CODE to "js", ModFileKind.DATA to "json xml csv", ModFileKind.SHADER to "agsl glsl", ModFileKind.WEB to "html css",
            ModFileKind.PICTURE to "png jpg jpeg webp gif avif svg", ModFileKind.SOUND to "mp3 ogg opus m4a aac wav flac", ModFileKind.FONT to "ttf otf"
        ).flatMap { (kind, names) -> names.split(' ').map { it to kind } }.toMap()
    }
}

/** 同一个文件夹里的，最外面那一层的 [path] 是空的 */
data class ModFolder(val path: String, val files: List<ModFileEntry>)

enum class ModCodeStyle { COMMENT, TAG, TEXT, NUMBER, KEYWORD }

/** 从第几个 UTF-16 字符到第几个 */
data class ModCodeSpan(val start: Int, val end: Int, val style: ModCodeStyle)

data class ModCodeLine(val text: String, val spans: List<ModCodeSpan>)

/** 一个模组的全部文件，装之前和装好以后都能看。只看不改 */
class ModContents internal constructor(private val code: ModPackage) {
    val isPackage: Boolean get() = code.isPackage
    val fileCount: Int get() = code.sizes.size
    val sizeBytes: Long get() = code.sizes.values.sum()

    /** 入口排在最前面，文件夹按名字接在后面 */
    val folders: List<ModFolder> by lazy {
        code.sizes.map { (path, size) -> ModFileEntry(path, size) }.groupBy { it.path.substringBeforeLast('/', "") }.toList().sortedBy { it.first }
            .map { (path, files) -> ModFolder(path, files.sortedWith(compareBy({ it.path != PackPaths.ENTRY }, { it.name.lowercase() }))) }
    }

    /** 图片这类文件的内容 */
    fun data(path: String): PlatformData? = code.read(path)?.asData()

    fun text(path: String): String = code.text(path).orEmpty()

    /** 分成一行一行，滚到哪里排到哪里。太长的行和太大的文件只取前面一段 */
    fun lines(path: String): List<ModCodeLine> {
        val text = text(path).take(MOST_CHARS)
        val tokens = if (PackPaths.extension(path) in colored) ScriptScanner(text).scan() else ScriptTokens.None
        val lines = ArrayList<ModCodeLine>()
        var from = 0
        while (from <= text.length) {
            val end = text.indexOf('\n', from).let { if (it < 0) text.length else it }
            val cut = minOf(end, from + MOST_LINE_CHARS)
            lines += ModCodeLine(text.substring(from, cut) + if (cut < end) "…" else "", spans(tokens, from, cut))
            from = end + 1
        }
        return lines
    }

    /** 注释可能从前面几行就开始了，只取落在这一行里的部分 */
    private fun spans(tokens: ScriptTokens, from: Int, end: Int): List<ModCodeSpan> = generateSequence(tokens.firstAfter(from)) { it + 1 }
        .takeWhile { it < tokens.size && tokens.start(it) < end }.mapNotNull { index ->
            styleOf(tokens.style(index))?.let { ModCodeSpan(maxOf(tokens.start(index), from) - from, minOf(tokens.end(index), end) - from, it) }
        }.toList()

    private fun styleOf(style: ScriptStyle): ModCodeStyle? = when (style) {
        ScriptStyle.Comment -> ModCodeStyle.COMMENT
        ScriptStyle.Tag -> ModCodeStyle.TAG
        ScriptStyle.Text -> ModCodeStyle.TEXT
        ScriptStyle.Number -> ModCodeStyle.NUMBER
        ScriptStyle.Keyword -> ModCodeStyle.KEYWORD
        else -> null
    }

    /** 能直接交给别人安装的一份：单个脚本，或者 ZIP。[extras] 只给电脑上的编辑器用，装进来时会跳过 */
    internal fun archive(extras: Map<String, String>): PlatformData = (if (extras.isEmpty()) code.toBytes() else code.toArchive(extras)).asData()

    private companion object {
        val colored = setOf("js", "json", "agsl", "glsl")
        const val MOST_CHARS = 300_000
        const val MOST_LINE_CHARS = 1_000
    }
}

/** 一个包最多多大，提示里要写 */
object ModLimits {
    const val FILES = ModPackage.MAX_FILES
    const val MEGABYTES = ModPackage.MAX_TOTAL_BYTES / 1024 / 1024
}

/** 分享出去的一份 */
class ModArchive internal constructor(val fileName: String, val data: PlatformData)

/** 名字里不能当文件名的字符换掉 */
internal fun fileNameOf(name: String): String = name.replace(notInNames, "-").trim(' ', '.', '-').take(80).ifEmpty { "mod" }

private val notInNames = Regex("""[\\/:*?"<>|\u0000-\u001f\u007f]+""")
