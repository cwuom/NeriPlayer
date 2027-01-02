package moe.ouom.neriplayer.common.io

import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * 一个有上限的目录存满时删到了哪一刻：在这之前存的、后来没再用过的已经不在了
 *
 * 记着“这首做过”的地方靠它知道哪些要重做，不用逐个去找文件。自己不加锁，由拿着目录的那一方保证
 */
class EvictionMark(private val file: File) {
    /** 还没读过时为空 */
    private var known: Long? = null

    /** 没有删过时为 0 */
    val untilMs: Long
        get() = known ?: try {
            file.takeIf(File::isFile)?.readText()?.toLongOrNull() ?: 0L
        } catch (error: IOException) {
            NPLogger.w(TAG, "eviction time is unreadable: ${file.parentFile?.name}", error)
            0L
        }.also { known = it }

    /** 从 1970 年算起的第几天；没有删过时为空 */
    fun untilDay(): Long? = untilMs.takeIf { it > 0L }
        ?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay() }

    fun note(deletedUntilMs: Long) {
        if (deletedUntilMs <= untilMs) return
        known = deletedUntilMs
        try {
            file.writeTextAtomically(deletedUntilMs.toString())
        } catch (error: IOException) {
            NPLogger.w(TAG, "eviction time was not stored: ${file.parentFile?.name}", error)
        }
    }

    fun clear() {
        known = null
        file.delete()
    }

    private companion object {
        const val TAG = "EvictionMark"
    }
}
