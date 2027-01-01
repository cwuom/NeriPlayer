package moe.ouom.neriplayer.core.player.spatial

import moe.ouom.neriplayer.common.io.EvictionMark
import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/** 摆法的算法改了就加一，和核心里的版本号一起改；以前存的不再使用，第一次用到时删掉 */
internal const val SPATIAL_REVISION = 1

internal class SpatialUsage(val songs: Int, val bytes: Long)

/** 算过的结果 */
internal sealed interface SpatialResult {
    class Map(val data: ByteArray) : SpatialResult

    /** 放出来会比原曲差，所以一直放原曲 */
    data object KeepOriginal : SpatialResult
}

/**
 * 每首歌的空间摆法，不含任何声音，一首约 0.3 MB
 *
 * 文件名里看不出是哪首歌；空文件表示这首放原曲。总大小有上限，太多时先删最久没用过的
 */
internal class SpatialMapStore(
    private val directory: File, private val limitBytes: Long = DEFAULT_LIMIT_BYTES, private val revision: Int = SPATIAL_REVISION
) {
    private val evicted = EvictionMark(File(directory, EVICTED_FILE))
    private var cleaned = false

    @Synchronized
    fun read(recording: String): SpatialResult? {
        val file = fileOf(recording)
        if (!file.isFile) return null
        return try {
            val data = file.readBytes()
            file.setLastModified(System.currentTimeMillis())
            if (data.isEmpty()) SpatialResult.KeepOriginal else SpatialResult.Map(data)
        } catch (error: IOException) {
            NPLogger.w(TAG, "stored placement is unreadable", error)
            null
        }
    }

    @Synchronized
    fun contains(recording: String): Boolean = fileOf(recording).isFile

    /** @throws IOException 存不下 */
    @Synchronized
    fun write(recording: String, result: SpatialResult) {
        directory.mkdirs()
        val temporary = File(directory, "${UUID.randomUUID()}.tmp")
        try {
            temporary.writeBytes((result as? SpatialResult.Map)?.data ?: ByteArray(0))
            Files.move(temporary.toPath(), fileOf(recording).toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
        trim()
    }

    /** 损坏的删掉，下次可以重新算 */
    @Synchronized
    fun forget(recording: String) {
        fileOf(recording).delete()
    }

    /** 快满时自动预处理不再往里加，免得把更可能听到的挤掉 */
    @Synchronized
    fun hasRoom(): Boolean = files().sumOf(File::length) < limitBytes / 10 * 9

    /** 存着的结果是“放原曲” */
    @Synchronized
    fun keepsOriginal(recording: String): Boolean = fileOf(recording).let { it.isFile && it.length() == 0L }

    /** 存了多少首，一共多大 */
    @Synchronized
    fun usage(): SpatialUsage = files().let { SpatialUsage(it.size, it.sumOf(File::length)) }

    /** 存满时删到了哪一天，见 [EvictionMark] */
    @Synchronized
    fun evictedUntilDay(): Long? {
        dropOutdated()
        return evicted.untilDay()
    }

    private fun fileOf(recording: String): File {
        dropOutdated()
        val digest = MessageDigest.getInstance("SHA-256").digest("$recording\u0000$revision".toByteArray())
        return File(directory, digest.take(KEY_BYTES).joinToString("") { "%02x".format(it) } + EXTENSION)
    }

    private fun files(): List<File> {
        dropOutdated()
        return stored()
    }

    private fun stored(): List<File> = directory.listFiles().orEmpty().filter { it.name.endsWith(EXTENSION) }

    /** 文件名里看不出是哪一版算法存的，所以整个目录记一个版本；对不上就全部删掉，以后重新算 */
    private fun dropOutdated() {
        if (cleaned) return
        cleaned = true
        val mark = File(directory, REVISION_FILE)
        try {
            val made = if (mark.isFile) mark.readText().trim() else FIRST_REVISION
            if (made == revision.toString()) return
            val old = stored()
            old.forEach(File::delete)
            evicted.clear()
            directory.mkdirs()
            mark.writeTextAtomically(revision.toString())
            if (old.isNotEmpty()) NPLogger.i(TAG, "dropped ${old.size} placements made by another revision")
        } catch (error: IOException) {
            NPLogger.w(TAG, "could not clear outdated placements", error)
        }
    }

    private fun trim() {
        val files = files()
        var total = files.sumOf(File::length)
        if (total <= limitBytes) return
        // 一次多删一点，不用每首都整理一遍
        var deletedUntil = 0L
        for ((file, used) in files.map { it to it.lastModified() }.sortedBy { it.second }) {
            if (total <= limitBytes / 10 * 9) break
            total -= file.length()
            file.delete()
            deletedUntil = used
        }
        evicted.note(deletedUntil)
    }

    internal companion object {
        private const val TAG = "SpatialAudio"
        private const val EXTENSION = ".map"
        private const val EVICTED_FILE = "evicted"
        private const val REVISION_FILE = "revision"

        /** 第一版没有记版本 */
        private const val FIRST_REVISION = "1"
        private const val KEY_BYTES = 20

        /** 大约 1,700 首四分钟的歌 */
        const val DEFAULT_LIMIT_BYTES = 512L * 1024 * 1024
    }
}
