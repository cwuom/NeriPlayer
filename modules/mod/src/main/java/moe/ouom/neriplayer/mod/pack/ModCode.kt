package moe.ouom.neriplayer.mod.pack

import moe.ouom.neriplayer.mod.manifest.ModManifestParser

/** 一个模组的全部内容：单个脚本，或者一个包。读文件可能要读磁盘，应在后台线程调用 */
interface ModCode {
    /** 由几个文件组成，存成 ZIP。单个脚本时为 false，那时只有入口这一个文件 */
    val isPackage: Boolean

    /** 每个文件的路径和字节数 */
    val sizes: Map<String, Long>

    /** 安装时记下、运行前核对的那个值 */
    val sha256: String

    /** 内容和表里记的摘要对不上时抛出 IOException，没有这个文件时为空 */
    fun read(path: String): ByteArray?

    /** 入口脚本，清单在它开头 */
    val script: String get() = checkNotNull(text(PackPaths.ENTRY)) { "there is no ${PackPaths.ENTRY}" }

    fun text(path: String): String? = read(path)?.toString(Charsets.UTF_8)

    /**
     * 启动时要交给引擎的文件，不包含入口。单个脚本时为空
     *
     * 脚本全部交出去；别的文字太大的不在里面，那样的内容应当在用到时才读，不该常驻在脚本的内存里
     */
    fun importable(): Map<String, String>? {
        if (!isPackage) return null
        return sizes.filter { (path, size) -> path != PackPaths.ENTRY && isImportable(path, size) }.keys.associateWith { checkNotNull(text(it)) }
    }

    private fun isImportable(path: String, size: Long): Boolean =
        PackPaths.isScript(path) || (PackPaths.extension(path) in PackPaths.IMPORTABLE && !path.startsWith(PackPaths.WORDS) && size <= MAX_TEXT_BYTES)

    companion object {
        /** 能直接 import 的数据和文字最多这么大，再大的用 `neri.assets` 读 */
        const val MAX_TEXT_BYTES = 256 * 1024L

        fun isBinary(path: String): Boolean = PackPaths.extension(path) !in TEXT

        private val TEXT = PackPaths.IMPORTABLE + setOf("md", "csv", "lrc", "xml")

        internal fun digestOf(script: String): String = ModManifestParser.sha256Hex(script)
    }
}
