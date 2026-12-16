package moe.ouom.neriplayer.common.logging

import java.io.File
import java.io.FileOutputStream

/** 单次记录的日志文件，写满后换新分段，每段开头都带环境信息，单独导出一段也能看懂 */
internal class RollingLogFile(
    private val directory: File,
    private val baseName: String,
    private val maxFileBytes: Long,
    private val header: () -> String
) {
    private var part = 1

    @Volatile
    var current: File = File(directory, "$baseName.txt")
        private set

    /** 日志页可能直接删掉正在写的文件，重新创建时要补回头部 */
    fun append(text: String, onNewFile: () -> Unit) {
        val bytes = text.toByteArray()
        val existing = current.length()
        if (existing > 0 && existing + bytes.size > maxFileBytes) {
            part += 1
            current = File(directory, "${baseName}_p$part.txt")
        }
        val isNewFile = current.length() == 0L
        if (isNewFile) onNewFile()
        FileOutputStream(current, true).use { output ->
            if (isNewFile) output.write(header().toByteArray())
            output.write(bytes)
        }
    }
}

/** 日志量随日志点增多，按份数和总量淘汰最旧的文件，正在写的文件永远保留 */
internal fun pruneLogFiles(
    directory: File,
    keep: Set<File>,
    maxFiles: Int,
    maxTotalBytes: Long
): Int {
    val files = directory.listFiles { file -> file.isFile && file.name.endsWith(".txt") }
        ?.sortedByDescending(File::lastModified)
        ?: return 0
    var count = 0
    var totalBytes = 0L
    var removed = 0
    for (file in files) {
        count += 1
        totalBytes += file.length()
        if (file in keep || (count <= maxFiles && totalBytes <= maxTotalBytes)) continue
        if (file.delete()) removed += 1
    }
    return removed
}
