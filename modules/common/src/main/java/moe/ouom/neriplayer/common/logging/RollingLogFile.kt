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
        FileOutputStream(current, true).use { output ->
            if (isNewFile) output.write(header().toByteArray())
            output.write(bytes)
        }
        if (isNewFile) onNewFile()
    }
}

/**
 * 日志量随日志点增多，按份数和总量淘汰最旧的文件，正在写的文件永远保留。
 * 正在写的文件还会增长，统一按 [activeFileBytes] 预留，两次换段之间目录也不会超额。
 */
internal fun pruneLogFiles(
    directory: File,
    active: Set<File>,
    activeFileBytes: Long,
    maxFiles: Int,
    maxTotalBytes: Long
): Int {
    val closed = directory.listFiles { file -> file.isFile && file.name.endsWith(".txt") && file !in active }
        ?.sortedByDescending(File::lastModified)
        ?: return 0
    var count = active.size
    var totalBytes = active.size * activeFileBytes
    var removed = 0
    for (file in closed) {
        count += 1
        totalBytes += file.length()
        if (count <= maxFiles && totalBytes <= maxTotalBytes) continue
        if (file.delete()) removed += 1
    }
    return removed
}
