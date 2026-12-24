package moe.ouom.neriplayer.mod.authoring.project

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.mod.authoring.script.ScriptCall
import moe.ouom.neriplayer.mod.authoring.script.ScriptEdit
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblem
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind
import moe.ouom.neriplayer.mod.authoring.script.lineAt
import moe.ouom.neriplayer.mod.authoring.script.nearest
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.pack.ModWords
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 文件之间对不上的地方：引用了没有的文件或名字，读不存在的素材，取没写过的文字，数据文件写错了 */
internal class LinkInspector(private val project: ScriptProject, private val files: List<ScriptFile>) {
    private val exports = ScriptExports(files)
    private val broken = ArrayList<ScriptProblem>()

    /** 全部语言里写过的键。写坏的语言文件不算 */
    private val keys: Set<String> = project.texts.filterKeys(ModWords::isWords).flatMapTo(HashSet()) { (path, text) -> keysOf(path, text) }

    fun inspect(): List<ScriptProblem> = broken + data() + files.flatMap { file -> file.links.imports.flatMap { import(file, it) } + calls(file) }

    // ---------- 数据文件 ----------

    private fun keysOf(path: String, text: String): Set<String> {
        val syntax = syntaxOf(path, text)
        if (syntax != null) return emptySet<String>().also { broken += syntax }
        return try {
            ModWords.parse(path, text).keys
        } catch (error: ManifestException) {
            broken += ScriptProblem(ScriptProblemKind.Manifest, error.detail, 1, manifest = error, file = path)
            emptySet()
        }
    }

    private fun data() = project.texts.filterKeys { PackPaths.extension(it) == "json" && !ModWords.isWords(it) }.mapNotNull { (path, text) -> syntaxOf(path, text) }

    private fun syntaxOf(path: String, text: String): ScriptProblem? = try {
        Json.parseToJsonElement(text)
        null
    } catch (error: SerializationException) {
        val message = error.message.orEmpty().lineSequence().first()
        val offset = JSON_OFFSET.find(message)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        ScriptProblem(ScriptProblemKind.Syntax, message.substringAfter(": "), lineAt(text, offset), file = path)
    }

    // ---------- 引用 ----------

    private fun import(file: ScriptFile, import: ScriptImport): List<ScriptProblem> {
        fun problem(kind: ScriptProblemKind, detail: String, offset: Int, fix: ScriptEdit? = null) =
            ScriptProblem(kind, detail, lineAt(file.text, offset), fix, file = file.path)
        val path = PackPaths.resolve(file.path, import.path)
        if (path == null || path !in project.paths) {
            val fix = found(path ?: import.path)?.let { ScriptEdit(import.offset, import.offset + import.path.length, PackPaths.relative(file.path, it), file.path) }
            return listOf(problem(ScriptProblemKind.MissingFile, import.path, import.offset, fix))
        }
        if (PackPaths.extension(path) !in PackPaths.IMPORTABLE) return listOf(problem(ScriptProblemKind.NotImportable, import.path, import.offset))
        val known = exports.of(path) ?: return emptyList()
        return import.names.filter { it.name !in known }.map { name ->
            val fix = nearest(name.name, known.toList())?.takeIf { name.name != ScriptLinks.DEFAULT && it != ScriptLinks.DEFAULT }
            problem(ScriptProblemKind.MissingExport, name.name, name.offset, fix?.let { ScriptEdit(name.offset, name.offset + name.name.length, it, file.path) })
        }
    }

    /** 忘了写 .js，或者文件在别的文件夹里 */
    private fun found(path: String): String? {
        val name = path.substringAfterLast('/')
        return project.paths.firstOrNull { it == "$path.js" }
            ?: project.paths.filter { PackPaths.extension(it) in PackPaths.IMPORTABLE }.singleOrNull { it.substringAfterLast('/') in setOf(name, "$name.js") }
    }

    // ---------- 素材和文字 ----------

    /** 路径和键是拼出来的就不管，看不出最后是什么 */
    private fun calls(file: ScriptFile): List<ScriptProblem> = file.reading.calls.mapNotNull { call ->
        val value = call.first?.takeIf { isWhole(file.text, call, it) } ?: return@mapNotNull null
        val kind = when (call.path) {
            in ASSETS -> ScriptProblemKind.MissingFile.takeIf { PackPaths.clean(value) !in project.paths }
            "neri.t" -> ScriptProblemKind.UnknownText.takeIf { value !in keys }
            else -> null
        } ?: return@mapNotNull null
        ScriptProblem(kind, value, lineAt(file.text, call.offset), file = file.path)
    }

    /** 第一个参数就是这段引号里的文本，后面没有再拼别的 */
    private fun isWhole(text: String, call: ScriptCall, value: String): Boolean {
        val open = text.indexOf(value, text.indexOf('(', call.offset)) - 1
        // 从这个位置往后看，不能从开头数过来：长脚本里有几千处调用
        val after = (open + value.length + 2 until text.length).firstOrNull { !text[it].isWhitespace() }?.let(text::get)
        return text.getOrElse(open) { ' ' } in "'\"" && (after == null || after in ",)")
    }

    private companion object {
        val ASSETS = setOf("neri.assets.text", "neri.assets.json", "neri.assets.bytes")
        val JSON_OFFSET = Regex("""offset (\d+)""")
    }
}
