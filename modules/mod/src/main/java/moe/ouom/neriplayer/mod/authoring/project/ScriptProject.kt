package moe.ouom.neriplayer.mod.authoring.project

import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.mod.authoring.script.ScriptReading
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.PackPaths

/** 正在写的整个模组。[texts] 是代码、数据和文字，[paths] 是包里的全部文件，图片这些只有路径 */
class ScriptProject(val texts: Map<String, String>, val paths: Set<String> = texts.keys) {
    val entry: String get() = texts[PackPaths.ENTRY].orEmpty()

    companion object {
        fun of(script: String) = ScriptProject(mapOf(PackPaths.ENTRY to script))

        /** 会读包里的每个文字文件，应在后台线程调用 */
        fun of(code: ModCode): ScriptProject {
            val texts = code.sizes.filter { (path, size) -> PackPaths.isScript(path) || (!ModCode.isBinary(path) && size <= ModCode.MAX_TEXT_BYTES) }
            return ScriptProject(texts.keys.associateWith { code.text(it).orEmpty() }, code.sizes.keys)
        }
    }
}

/** 通读过的一个脚本 */
internal class ScriptFile(val path: String, val text: String, val reading: ScriptReading) {
    val links: ScriptLinks by lazy { ScriptLinks.of(text, reading.tokens) }
}

/** 只重新读改过的那个文件，别的沿用上一次的结果 */
internal class ScriptShelf(private val read: (String) -> ScriptReading) {
    private val files = ConcurrentHashMap<String, ScriptFile>()

    /** 刚通读过的，不用再读一遍 */
    fun keep(file: ScriptFile) {
        files[file.path] = file
    }

    fun open(project: ScriptProject): List<ScriptFile> {
        files.keys.retainAll(project.texts.keys)
        return project.texts.filterKeys(PackPaths::isScript).map { (path, text) ->
            files[path]?.takeIf { it.text == text } ?: ScriptFile(path, text, read(text)).also { files[path] = it }
        }
    }
}
