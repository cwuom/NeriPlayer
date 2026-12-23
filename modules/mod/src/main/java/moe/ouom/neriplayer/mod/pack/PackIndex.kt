package moe.ouom.neriplayer.mod.pack

import java.security.MessageDigest

/**
 * 包里有哪些文件，每个多大、摘要是什么
 *
 * 整个包的摘要由这张表算出来，安装记录里只存它。之后读到哪个文件就核对哪个，不必每次启动都把图片和字体全读一遍；
 * 压缩方式和时间不在表里，同样的内容重新打包还是同一个摘要
 */
class PackIndex internal constructor(val entries: Map<String, Entry>) {
    class Entry internal constructor(val size: Long, val sha256: String)

    val sha256: String by lazy { hex(toString().toByteArray()) }
    val totalBytes: Long get() = entries.values.sumOf(Entry::size)

    override fun toString(): String = entries.toSortedMap().entries.joinToString("\n") { (path, entry) -> "${entry.sha256} ${entry.size} $path" }

    companion object {
        internal fun of(files: Map<String, ByteArray>) = PackIndex(files.mapValues { (_, bytes) -> Entry(bytes.size.toLong(), hex(bytes)) })

        /** 读不懂时返回空的表，它的摘要对不上任何安装记录 */
        internal fun parse(text: String): PackIndex = PackIndex(text.lineSequence().mapNotNull { line ->
            val parts = line.split(' ', limit = 3)
            val size = parts.getOrNull(1)?.toLongOrNull()
            if (parts.size < 3 || size == null) null else parts[2] to Entry(size, parts[0])
        }.toMap())

        internal fun hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
