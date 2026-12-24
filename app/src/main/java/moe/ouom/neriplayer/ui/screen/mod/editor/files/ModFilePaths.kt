package moe.ouom.neriplayer.ui.screen.mod.editor.files

import java.util.Locale
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.ModWords
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.WorkingCopy

/** 一个路径为什么不能用。[text] 是给用户看的说明 */
internal enum class ModPathIssue(val text: Int) {
    Empty(CoreCommonR.string.mod_file_name_empty),

    /** 脚本的路径会出现在报错里，只能用字母、数字和 `_ . -` */
    Script(CoreCommonR.string.mod_file_name_script),
    Characters(CoreCommonR.string.mod_file_name_characters),
    Kind(CoreCommonR.string.mod_file_name_kind),
    Taken(CoreCommonR.string.mod_file_name_taken),

    /** 同一个名字又是文件又是文件夹 */
    Folder(CoreCommonR.string.mod_file_name_folder),
    Full(CoreCommonR.string.mod_file_too_many)
}

/** 新文件可以是什么。[folder] 是平时放的地方，[extension] 是平时的后缀 */
internal enum class ModFileKind(val title: Int, val folder: String, val extension: String) {
    Code(CoreCommonR.string.mod_file_kind_code, "lib/", "js"),
    Words(CoreCommonR.string.mod_file_kind_words, PackPaths.WORDS, "json"),
    Data(CoreCommonR.string.mod_file_kind_data, "data/", "json"),
    Shader(CoreCommonR.string.mod_file_kind_shader, "looks/", "agsl"),
    Notes(CoreCommonR.string.mod_file_kind_notes, "", "md")
}

/** 路径怎么起、对不对，都不碰界面 */
internal object ModFilePaths {
    private val pictures = setOf("png", "jpg", "jpeg", "webp", "gif", "avif")
    private val materials = pictures + setOf("svg", "mp3", "ogg", "opus", "m4a", "aac", "wav", "flac", "ttf", "otf", "bin", "dat", "lrc")
    private val forbidden = Regex("""[\\:*?"<>|/\u0000-\u001f\u007f]""")
    private val outsideScript = Regex("[^A-Za-z0-9_.-]+")

    /** 应用自己有的语言，翻译按这个顺序建议 */
    private val languages = listOf("en", "zh", "zh-Hant", "ja", "ko", "es", "pt", "fr", "de", "it", "ru", "tr", "id", "vi", "th")

    /** 没写后缀时按脚本算，手机上能少打几个字 */
    fun completed(written: String): String {
        val path = PackPaths.clean(written.trim())
        return if (path.isEmpty() || path.endsWith('/') || '.' in path.substringAfterLast('/')) path else "$path.js"
    }

    /** [paths] 是已经有的文件，[own] 是正在改名的那个 */
    fun issueOf(path: String, paths: Set<String>, own: String? = null): ModPathIssue? {
        val others = if (own == null) paths else paths - own
        return when {
            path.isEmpty() || path.endsWith('/') -> ModPathIssue.Empty
            PackPaths.problemOf(path) != null -> if (isScriptNameOnly(path)) ModPathIssue.Script else ModPathIssue.Characters
            // 图片改了后缀也不会变成文字，反过来也一样
            PackPaths.extension(path) !in PackPaths.KNOWN || own != null && ModCode.isBinary(own) != ModCode.isBinary(path) -> ModPathIssue.Kind
            // 手机上分大小写，Windows 和 macOS 不分，解开以后会互相覆盖
            others.any { it.equals(path, ignoreCase = true) } -> ModPathIssue.Taken
            others.any { it.startsWith("$path/", ignoreCase = true) || path.startsWith("$it/", ignoreCase = true) } -> ModPathIssue.Folder
            others.size >= ModPackage.MAX_FILES -> ModPathIssue.Full
            else -> null
        }
    }

    /** 换一种文件就没有问题，说明只是脚本的名字管得更严 */
    private fun isScriptNameOnly(path: String): Boolean = PackPaths.isScript(path) && PackPaths.problemOf(path.dropLast(2) + "txt") == null

    /** 新建时先填好的路径，已经有了就往后数 */
    fun suggested(kind: ModFileKind, paths: Set<String>, language: String): String = when (kind) {
        ModFileKind.Words -> nextLanguage(paths, language)
        ModFileKind.Notes -> free("README.md", paths)
        ModFileKind.Code -> free("lib/api.js", paths)
        ModFileKind.Data -> free("data/list.json", paths)
        ModFileKind.Shader -> free("looks/background.agsl", paths)
    }

    /** 先是界面正在用的语言，再是英文，然后是别的 */
    private fun nextLanguage(paths: Set<String>, language: String): String {
        val wanted = (listOf(language.substringBefore('-').lowercase(Locale.ROOT), "en") + languages).map { "${PackPaths.WORDS}$it.json" }
        return wanted.firstOrNull { it !in paths } ?: free(wanted.first(), paths)
    }

    /** `lib/api.js` 有人用了就是 `lib/api-2.js` */
    fun free(path: String, paths: Set<String>): String {
        val taken = paths.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        if (path.lowercase(Locale.ROOT) !in taken) return path
        val end = PackPaths.extension(path).let { if (it.isEmpty()) path.length else path.length - it.length - 1 }
        return generateSequence(2) { it + 1 }.map { path.substring(0, end) + "-$it" + path.substring(end) }.first { it.lowercase(Locale.ROOT) !in taken }
    }

    /** 从手机里选来的文件放在哪里。名字里不能用的字符换掉，用不了的种类为空 */
    fun placeFor(name: String): String? {
        val extension = PackPaths.extension(name)
        val folder = when {
            extension !in PackPaths.KNOWN || PackPaths.isClutter(name) -> return null
            name == PackPaths.ENTRY || extension == "md" -> ""
            extension == "js" -> ModFileKind.Code.folder
            extension in materials -> "assets/"
            extension == "agsl" || extension == "glsl" -> ModFileKind.Shader.folder
            else -> ModFileKind.Data.folder
        }
        val base = name.dropLast(extension.length + 1)
        val clean = if (extension == "js") base.replace(outsideScript, "-").trim('-', '.') else base.replace(forbidden, "-").trim(' ', '.')
        return "$folder${clean.ifEmpty { "file" }.take(MAX_NAME)}.$extension".takeIf { PackPaths.problemOf(it) == null }
    }

    fun isPicture(path: String): Boolean = PackPaths.extension(path) in pictures

    private const val MAX_NAME = 80
}

/** 新文件里先写点什么 */
internal object ModFileTemplates {
    private val json = Regex("""\bjson\b""")

    fun textOf(path: String, content: WorkingCopy, name: String): String = when {
        path.startsWith(PackPaths.WORDS) -> wordsToTranslate(content) ?: "{\n  \"hello\": \"\"\n}\n"
        PackPaths.isScript(path) -> "export function ${functionName(path)}() {\n  \n}\n"
        PackPaths.extension(path).matches(json) -> "{\n  \n}\n"
        PackPaths.extension(path) == "agsl" -> "half4 main(float2 position) {\n  return half4(0);\n}\n"
        path.substringAfterLast('/').startsWith("README", ignoreCase = true) -> "# ${name.ifEmpty { "Mod" }}\n\n"
        else -> ""
    }

    /** 已经有别的语言时抄一份过来，照着翻译就行 */
    private fun wordsToTranslate(content: WorkingCopy): String? =
        content.paths.filter(ModWords::isWords).minByOrNull { if (it == "${PackPaths.WORDS}en.json") "" else it }?.let(content::text)

    /** `lib/play-list.js` 里第一个函数叫 `playList` */
    private fun functionName(path: String): String {
        val words = path.substringAfterLast('/').removeSuffix(".js").split('-', '_', '.').filter(String::isNotEmpty)
        val name = words.withIndex().joinToString("") { (index, word) -> if (index == 0) word.replaceFirstChar(Char::lowercase) else word.replaceFirstChar(Char::uppercase) }
        return if (name.firstOrNull()?.isLetter() == true) name else "run"
    }
}
