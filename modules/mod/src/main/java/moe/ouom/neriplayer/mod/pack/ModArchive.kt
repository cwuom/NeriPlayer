package moe.ouom.neriplayer.mod.pack

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem

/**
 * 读写 ZIP
 *
 * 读进来的是陌生人给的文件：大小以真正解出来的为准，不信目录里写的；解到上限就停，压缩炸弹撑不爆内存。
 * 装进应用的那一份由 [write] 重新写成，原来的文件怎么拼凑的都不会带进来
 */
internal object ModArchive {
    /** 应用自己存的那份，第一项是 [PackIndex]。点开头的名字读的时候一律跳过，模组写不出这一项 */
    const val INDEX = ".index"
    private val magic = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4)

    /** 1980 年以前的时间写不进 ZIP。固定下来，同样的内容打出来的包一模一样 */
    private const val TIME = 315_619_200_000L

    /** 目录也算，多到离谱的不往下看 */
    private const val MAX_ENTRIES = 4096

    /** 不看的那些也得解开才跳得过去。电脑上顺手带进来的 .git 和 node_modules 够用，专门塞来拖时间的不够 */
    private const val MAX_IGNORED_BYTES = 4L * ModPackage.MAX_TOTAL_BYTES

    fun isArchive(bytes: ByteArray): Boolean = bytes.size >= magic.size && magic.indices.all { bytes[it] == magic[it] }

    fun write(files: Map<String, ByteArray>, index: PackIndex? = null): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            fun put(path: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(path).apply { time = TIME })
                zip.write(bytes)
                zip.closeEntry()
            }
            if (index != null) put(INDEX, index.toString().toByteArray())
            files.toSortedMap().forEach(::put)
        }
        return output.toByteArray()
    }

    /** 返回要装的文件和留在外面的路径 */
    fun read(bytes: ByteArray): Pair<Map<String, ByteArray>, List<String>> {
        val files = LinkedHashMap<String, ByteArray>()
        val skipped = ArrayList<String>()
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var room = ModPackage.MAX_TOTAL_BYTES.toLong()
                var patience = MAX_IGNORED_BYTES
                var entries = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (++entries > MAX_ENTRIES) throw ManifestException(ManifestProblem.PackageTooLarge)
                    val path = entry.name.replace('\\', '/').removePrefix("./")
                    if (entry.isDirectory || PackPaths.isClutter(path)) {
                        patience -= zip.passOver(patience)
                        continue
                    }
                    // 跳过的也要数着，不然可以拿一大堆不认识的文件拖住安装
                    val content = zip.readUpTo(minOf(room, ModPackage.MAX_FILE_BYTES.toLong()))
                    room -= content.size
                    if (PackPaths.extension(path) !in PackPaths.KNOWN) skipped += path
                    else if (files.put(path, content) != null) throw ManifestException(ManifestProblem.InvalidPath, "$path is there twice")
                }
            }
        } catch (error: IOException) {
            throw ManifestException(ManifestProblem.InvalidArchive, error.message.orEmpty())
        } catch (error: IllegalArgumentException) {
            // 名字不是 UTF-8 时，这里抛出的不是 IOException
            throw error as? ManifestException ?: ManifestException(ManifestProblem.InvalidArchive, error.message.orEmpty())
        }
        val folder = folderOf(files.keys)
        return files.mapKeys { it.key.removePrefix(folder) } to skipped.map { it.removePrefix(folder) }
    }

    /** 从 GitHub 下载的，或者在电脑上右键压缩文件夹得到的，外面都多套着一层文件夹 */
    private fun folderOf(paths: Set<String>): String {
        if (PackPaths.ENTRY in paths) return ""
        val folder = paths.firstOrNull()?.substringBefore('/', "").orEmpty() + "/"
        return folder.takeIf { it.length > 1 && it + PackPaths.ENTRY in paths && paths.all { path -> path.startsWith(it) } }.orEmpty()
    }

    private fun InputStream.readUpTo(limit: Long): ByteArray {
        val output = ByteArrayOutputStream()
        eachChunk(limit) { chunk, count -> output.write(chunk, 0, count) }
        return output.toByteArray()
    }

    /** 解开但什么也不留下，返回有多少 */
    private fun InputStream.passOver(limit: Long): Long = eachChunk(limit) { _, _ -> }

    private inline fun InputStream.eachChunk(limit: Long, use: (ByteArray, Int) -> Unit): Long {
        val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = read(chunk)
            if (count < 0) return total
            total += count
            if (total > limit) throw ManifestException(ManifestProblem.PackageTooLarge)
            use(chunk, count)
        }
    }
}
