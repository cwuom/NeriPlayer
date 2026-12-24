package moe.ouom.neriplayer.mod.pack

import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** 已经写进磁盘的一份。只在读的时候打开文件，读到哪个核对哪个 */
internal class StoredCode(val file: File) : ModCode {
    override val isPackage: Boolean = file.extension == ARCHIVE
    private val index by lazy { PackIndex.parse(entry(ModArchive.INDEX)?.toString(Charsets.UTF_8).orEmpty()) }
    private val content by lazy { file.readText() }

    override val sizes: Map<String, Long> get() = if (isPackage) index.entries.mapValues { it.value.size } else mapOf(PackPaths.ENTRY to file.length())
    override val sha256: String get() = if (isPackage) index.sha256 else ModCode.digestOf(content)
    override val script: String get() = if (isPackage) super.script else content

    override fun read(path: String): ByteArray? {
        if (!isPackage) return if (path == PackPaths.ENTRY) content.toByteArray() else null
        val expected = index.entries[path] ?: return null
        val bytes = entry(path)
        if (bytes == null || PackIndex.hex(bytes) != expected.sha256) throw IOException("$path does not match its installed digest")
        return bytes
    }

    /** 整个读进内存，编辑和导出时用 */
    fun whole(): ModPackage = if (isPackage) ModPackage.of(sizes.keys.associateWith { checkNotNull(read(it)) }) else ModPackage.ofScript(content)

    private fun entry(path: String): ByteArray? = ZipFile(file).use { zip ->
        zip.getEntry(path)?.let { zip.getInputStream(it).use { stream -> stream.readBytes() } }
    }

    companion object {
        const val SCRIPT = "js"
        const val ARCHIVE = "zip"

        fun extensionOf(code: ModPackage): String = if (code.isPackage) ARCHIVE else SCRIPT

        fun bytesOf(code: ModPackage): ByteArray = if (code.isPackage) ModArchive.write(code.files(), code.index) else code.toBytes()

        private fun ModPackage.files(): Map<String, ByteArray> = sizes.keys.associateWith { checkNotNull(read(it)) }
    }
}
