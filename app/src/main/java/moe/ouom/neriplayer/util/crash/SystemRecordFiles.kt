package moe.ouom.neriplayer.util.crash

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 系统在应用卡死或内存不足时留下的文件。内存快照里可能有登录信息，所以只放在应用私有目录，由用户自己导出 */
internal object SystemRecordFiles {
    /** 内存快照动辄上百 MB，只留最近一份 */
    enum class Kind(val prefix: String, val keep: Int) {
        HangTrace("anr_trace", 3),
        MemorySnapshot("memory_snapshot", 1)
    }

    fun directory(context: Context): File = File(context.filesDir, "system_records")

    /** 把系统写好的文件收进 [directory]，文件名里的时间是系统写完它的时候；收不进来时返回 null，原文件还在 */
    fun store(directory: File, source: File, kind: Kind): File? {
        if (!source.isFile || !(directory.isDirectory || directory.mkdirs())) return null
        val time = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(source.lastModified()))
        val target = File(directory, "${kind.prefix}_$time.${source.extension}")
        if (!source.renameTo(target)) return null
        list(directory).filter { it.name.startsWith(kind.prefix) }.drop(kind.keep).forEach(File::delete)
        return target
    }

    fun list(directory: File): List<File> =
        directory.listFiles { file -> file.isFile }?.sortedByDescending(File::lastModified).orEmpty()

    fun clear(directory: File): Int = list(directory).count(File::delete)

    fun isMemorySnapshot(file: File): Boolean = file.name.startsWith(Kind.MemorySnapshot.prefix)
}
