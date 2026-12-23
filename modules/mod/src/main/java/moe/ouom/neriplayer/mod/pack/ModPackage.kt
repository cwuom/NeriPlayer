package moe.ouom.neriplayer.mod.pack

import java.util.TreeMap
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.ModManifestParser

/** 全部放在内存里的一份，安装、导出和编辑时用。[skipped] 是装的时候留在外面的文件 */
class ModPackage private constructor(
    private val contents: Map<String, ByteArray>, override val isPackage: Boolean, val skipped: List<String> = emptyList()
) : ModCode {
    val index: PackIndex by lazy { PackIndex.of(contents) }
    override val sizes: Map<String, Long> get() = contents.mapValues { it.value.size.toLong() }
    override val sha256: String by lazy { if (isPackage) index.sha256 else ModCode.digestOf(script) }
    override val script: String by lazy { super.script }

    override fun read(path: String): ByteArray? = contents[path]

    /** 换掉或者加上一个文件，得到新的一份。单个脚本加了别的文件就成了包 */
    fun with(path: String, bytes: ByteArray): ModPackage = of(contents + (path to bytes), isPackage || path != PackPaths.ENTRY)

    fun with(path: String, text: String): ModPackage = with(path, text.toByteArray())

    fun without(path: String): ModPackage = of(contents - path, isPackage)

    /** 变成包以后，入口就是一个模块了 */
    fun asPackage(): ModPackage = if (isPackage) this else ModPackage(contents, isPackage = true)

    /** 能直接交给别人安装的一份：单个脚本，或者 ZIP */
    fun toBytes(): ByteArray = if (isPackage) ModArchive.write(contents) else contents.getValue(PackPaths.ENTRY)

    /** 拿去接着写的 ZIP。[extras] 是 `neri-mod.d.ts` 这类只给电脑上的编辑器用的文件，装进来时会跳过 */
    fun toArchive(extras: Map<String, String> = emptyMap()): ByteArray = ModArchive.write(contents + extras.mapValues { it.value.toByteArray() })

    companion object {
        const val MAX_FILES = 512
        const val MAX_FILE_BYTES = 16 * 1024 * 1024

        /** 全部解开以后 */
        const val MAX_TOTAL_BYTES = 32 * 1024 * 1024

        fun ofScript(script: String) = ModPackage(mapOf(PackPaths.ENTRY to script.toByteArray()), isPackage = false)

        fun of(files: Map<String, ByteArray>): ModPackage = of(files, isPackage = true)

        /** 看内容就知道是 ZIP 还是脚本，和文件叫什么名字无关 */
        fun read(bytes: ByteArray): ModPackage {
            if (!ModArchive.isArchive(bytes)) return ofScript(bytes.toString(Charsets.UTF_8))
            val (kept, skipped) = ModArchive.read(bytes)
            return of(kept, isPackage = true, skipped)
        }

        private fun of(files: Map<String, ByteArray>, isPackage: Boolean, skipped: List<String> = emptyList()): ModPackage {
            val sorted = TreeMap(files)
            check(sorted)
            return ModPackage(sorted, isPackage, skipped)
        }

        private fun check(files: Map<String, ByteArray>) {
            if (PackPaths.ENTRY !in files) throw ManifestException(ManifestProblem.MissingEntry)
            for (path in files.keys) {
                PackPaths.problemOf(path)?.let { throw ManifestException(ManifestProblem.InvalidPath, "$path: $it") }
                if (PackPaths.extension(path) !in PackPaths.KNOWN) throw ManifestException(ManifestProblem.InvalidPath, "$path: this kind of file is not used by mods")
            }
            // Windows 和 macOS 不分大小写，解开以后会互相覆盖
            files.keys.groupBy(String::lowercase).values.firstOrNull { it.size > 1 }?.let {
                throw ManifestException(ManifestProblem.InvalidPath, it.joinToString(" = "))
            }
            files.keys.firstOrNull { path -> files.keys.any { it.startsWith("$path/") } }?.let {
                throw ManifestException(ManifestProblem.InvalidPath, "$it is a file and a folder")
            }
            val tooLarge = files.size > MAX_FILES || files.values.any { it.size > MAX_FILE_BYTES } || files.values.sumOf { it.size.toLong() } > MAX_TOTAL_BYTES
            if (tooLarge) throw ManifestException(ManifestProblem.PackageTooLarge)
            // 代码启动时要全部交给引擎，上限和单个脚本一样
            val scripts = files.filterKeys(PackPaths::isScript).values.sumOf { it.size.toLong() }
            if (scripts > ModManifestParser.MAX_SCRIPT_CHARS * BYTES_PER_CHAR) throw ManifestException(ManifestProblem.TooLarge)
        }

        /** 一个汉字三个字节 */
        private const val BYTES_PER_CHAR = 3L
    }
}
