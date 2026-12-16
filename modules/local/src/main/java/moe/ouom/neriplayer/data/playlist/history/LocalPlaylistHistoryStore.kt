package moe.ouom.neriplayer.data.playlist.history

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure

internal data class LocalPlaylistHistoryLimits(
    val maxEntries: Int = 300,
    val maxTotalBytes: Long = 8L * 1024 * 1024,
    val maxAgeMs: Long = 30L * 24 * 60 * 60 * 1000
)

/**
 * 每条记录单独 gzip 存一个文件，另有一个只含摘要的索引
 *
 * 列表页只读索引，展开或撤销时才解压对应记录；
 * 单条损坏只影响那一条，不会拖垮整个历史
 */
internal class LocalPlaylistHistoryStore(
    directory: File,
    private val gson: Gson = Gson()
) {
    private val entriesDir = File(directory, "entries")
    private val indexFile = File(directory, "index.json")
    private val summaryListType = object : TypeToken<List<LocalPlaylistHistorySummary>>() {}.type

    /**
     * 返回 null 表示索引存在但读不出来（I/O 错误或内容损坏），
     * 调用方要从记录文件重建，不能当成空索引去清理"孤儿"文件
     */
    fun readIndex(): List<LocalPlaylistHistorySummary>? {
        if (!indexFile.exists()) return emptyList()
        val bytes = try {
            indexFile.readBytes()
        } catch (error: IOException) {
            NPLogger.w(TAG, "playlist history index cannot be read", error)
            return null
        }
        val parsed = runCatching {
            gson.fromJson<List<LocalPlaylistHistorySummary?>>(String(bytes, Charsets.UTF_8), summaryListType)
        }.logFailure(TAG) { "playlist history index is corrupt" }.getOrNull() ?: return null
        // 任何一条缺少必需字段都说明索引不可信，整体交给重建，不能只丢掉那一条而把它的记录文件当孤儿删掉
        val complete = parsed.all { summary ->
            listOf<Any?>(summary, summary?.action, summary?.playlistIds, summary?.playlistNames, summary?.revertOf, summary?.sampleSongs)
                .all { field -> field != null }
        }
        return if (complete) parsed.filterNotNull().map { it.normalized() } else null
    }

    /** 索引损坏时逐个读取记录文件重建摘要，撤销关系也从记录里恢复 */
    fun rebuildIndexFromEntries(): List<LocalPlaylistHistorySummary> {
        val files = entriesDir.listFiles { file -> file.name.endsWith(ENTRY_SUFFIX) }.orEmpty()
        val entries = files.mapNotNull { file ->
            val id = file.name.removeSuffix(ENTRY_SUFFIX).toLongOrNull() ?: return@mapNotNull null
            readEntry(id)?.let { it to file.length() }
        }
        val summaries = entries.associate { (entry, size) -> entry.id to entry.toSummary(size) }.toMutableMap()
        entries.map { it.first }.sortedBy { it.id }.forEach { entry ->
            entry.revertOf.forEach { target ->
                summaries[target]?.let { summaries[target] = it.markRevertedBy(entry.id, entry.revertScope) }
            }
        }
        return summaries.values.sortedByDescending { it.id }
    }

    fun writeIndex(summaries: List<LocalPlaylistHistorySummary>) {
        writeAtomically(indexFile) { stream ->
            stream.write(gson.toJson(summaries, summaryListType).toByteArray(Charsets.UTF_8))
        }
    }

    /** 返回压缩后的字节数，用于总量控制 */
    fun writeEntry(entry: LocalPlaylistHistoryEntry): Long {
        val target = entryFile(entry.id)
        writeAtomically(target) { stream ->
            GZIPOutputStream(NonClosingOutputStream(stream)).bufferedWriter(Charsets.UTF_8).use { writer ->
                gson.toJson(entry, writer)
            }
        }
        return target.length()
    }

    fun readEntry(id: Long): LocalPlaylistHistoryEntry? {
        val file = entryFile(id)
        if (!file.isFile) return null
        return runCatching {
            GZIPInputStream(file.inputStream()).bufferedReader(Charsets.UTF_8).use { reader ->
                gson.fromJson(reader, LocalPlaylistHistoryEntry::class.java)
            }
        }.logFailure(TAG) { "playlist history entry is corrupt: id=$id" }
            .getOrNull()?.takeIf { listOf<Any?>(it.changes, it.action, it.revertOf).all { field -> field != null } }
    }

    fun deleteEntry(id: Long) {
        entryFile(id).delete()
    }

    /** 索引里没有的记录文件是中途崩溃留下的孤儿，启动时清掉 */
    fun deleteOrphans(knownIds: Set<Long>) {
        entriesDir.listFiles()?.forEach { file ->
            val id = file.name.substringBefore('.').toLongOrNull()
            if (id == null || id !in knownIds || file.name.endsWith(TEMP_SUFFIX)) file.delete()
        }
    }

    /** 删不掉时抛出异常，让调用方提示重试；原本就不存在视为成功 */
    fun clear() {
        if (entriesDir.exists() && !entriesDir.deleteRecursively()) {
            throw IOException("Unable to delete playlist history entries")
        }
        if (indexFile.exists() && !indexFile.delete()) {
            throw IOException("Unable to delete playlist history index")
        }
    }

    private fun entryFile(id: Long) = File(entriesDir, "$id$ENTRY_SUFFIX")

    /** 先写临时文件并落盘再改名，崩溃时要么是旧文件要么是完整的新文件 */
    private fun writeAtomically(target: File, write: (FileOutputStream) -> Unit) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + TEMP_SUFFIX)
        try {
            FileOutputStream(temp).use { stream ->
                write(stream)
                stream.flush()
                stream.fd.sync()
            }
            if (!temp.renameTo(target)) throw IOException("rename failed: ${target.name}")
        } catch (error: IOException) {
            temp.delete()
            throw error
        }
    }

    private class NonClosingOutputStream(private val delegate: java.io.OutputStream) : java.io.FilterOutputStream(delegate) {
        override fun write(b: ByteArray, off: Int, len: Int) = delegate.write(b, off, len)
        // 外层还要拿原始流做 fsync，gzip 收尾时不能把它关掉
        override fun close() = flush()
    }
}

/** 超出条数、总大小或保存时长的旧记录从最旧的开始淘汰 */
internal fun pruneLocalPlaylistHistory(
    summaries: List<LocalPlaylistHistorySummary>,
    limits: LocalPlaylistHistoryLimits,
    now: Long
): List<LocalPlaylistHistorySummary> {
    val newestFirst = summaries.sortedByDescending { it.id }
    val kept = ArrayList<LocalPlaylistHistorySummary>(minOf(newestFirst.size, limits.maxEntries))
    var totalBytes = 0L
    for (summary in newestFirst) {
        val tooOld = now - summary.time > limits.maxAgeMs
        val overBudget = kept.isNotEmpty() && totalBytes + summary.sizeBytes > limits.maxTotalBytes
        if (kept.size >= limits.maxEntries || tooOld || overBudget) break
        kept += summary
        totalBytes += summary.sizeBytes
    }
    return kept
}

private const val TAG = "PlaylistHistory"
private const val TEMP_SUFFIX = ".tmp"
private const val ENTRY_SUFFIX = ".json.gz"
