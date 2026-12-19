package moe.ouom.neriplayer.core.player.lyrics.align

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.lyrics.align.AlignedLyricLine
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * 一次对齐的结果
 *
 * [lyricOffsetMs] 是对齐时这首歌的歌词偏移。对齐已经把歌词放到了唱的那一刻，当时的偏移不用再算；
 * 用户以后再调，就在它的基础上整体移动
 */
internal class StoredAlignment(val alignment: LyricAlignment, val lyricOffsetMs: Long)

/** 音频、歌词、模型和对齐的算法都相同，对齐结果才相同；文件名里看不出是哪首歌 */
internal fun alignmentKey(audioIdentity: String, lyricFingerprint: String, modelVersion: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(listOf(audioIdentity, lyricFingerprint, modelVersion, ALIGNER_REVISION).joinToString("\u0000").toByteArray())
        .take(KEY_BYTES).joinToString("") { "%02x".format(it) }

/** 对齐的规则改了就加一，以前存的结果不再使用 */
private const val ALIGNER_REVISION = 2
private const val KEY_BYTES = 20
private const val EXTENSION = ".align"
private const val FORMAT = 1
private const val MAX_LINES = 20_000
private const val MAX_UNITS = 4_096

/** 放在缓存目录里，一首歌几 KB；太多时先删最久没用过的 */
internal class LyricAlignmentStore(private val directory: File, private val limit: Int = DEFAULT_LIMIT) {

    @Synchronized
    fun read(key: String): StoredAlignment? {
        val file = fileOf(key)
        if (!file.isFile) return null
        return try {
            DataInputStream(file.inputStream().buffered()).use(::decode).also {
                file.setLastModified(System.currentTimeMillis())
            }
        } catch (error: IOException) {
            NPLogger.w(TAG, "stored alignment is damaged", error)
            file.delete()
            null
        }
    }

    /** 存不下只影响下次打开的速度 */
    @Synchronized
    fun write(key: String, stored: StoredAlignment) {
        try {
            directory.mkdirs()
            val temporary = File(directory, "$key.tmp")
            DataOutputStream(temporary.outputStream().buffered()).use { encode(stored, it) }
            if (!temporary.renameTo(fileOf(key))) throw IOException("cannot move alignment into place")
            trim()
        } catch (error: IOException) {
            NPLogger.w(TAG, "alignment was not stored", error)
        }
    }

    private fun fileOf(key: String) = File(directory, key + EXTENSION)

    private fun trim() {
        val files = directory.listFiles { file -> file.name.endsWith(EXTENSION) } ?: return
        if (files.size <= limit) return
        files.sortedBy(File::lastModified).take(files.size - limit).forEach(File::delete)
    }

    private fun encode(stored: StoredAlignment, output: DataOutputStream) {
        val alignment = stored.alignment
        output.writeByte(FORMAT)
        output.writeLong(stored.lyricOffsetMs)
        output.writeBoolean(alignment.timed)
        output.writeBoolean(alignment.offsetMs != null)
        output.writeInt(alignment.offsetMs ?: 0)
        output.writeInt(alignment.lines.size)
        alignment.lines.forEach { line ->
            output.writeInt(line.entryIndex)
            output.writeBoolean(line.trusted)
            output.writeInt(line.unitEnds.size)
            listOf(line.unitEnds, line.startMs, line.endMs).forEach { values -> values.forEach(output::writeInt) }
        }
    }

    private fun decode(input: DataInputStream): StoredAlignment {
        if (input.readByte().toInt() != FORMAT) throw IOException("Unknown alignment format")
        val lyricOffsetMs = input.readLong()
        val timed = input.readBoolean()
        val hasOffset = input.readBoolean()
        val offsetMs = input.readInt().takeIf { hasOffset }
        val lines = List(input.readCount(MAX_LINES)) {
            val entryIndex = input.readInt()
            val trusted = input.readBoolean()
            val units = input.readCount(MAX_UNITS)
            AlignedLyricLine(entryIndex, input.readInts(units), input.readInts(units), input.readInts(units), trusted)
        }
        return StoredAlignment(LyricAlignment(lines, offsetMs, timed), lyricOffsetMs)
    }

    private fun DataInputStream.readCount(limit: Int): Int =
        readInt().takeIf { it in 1..limit } ?: throw IOException("Unexpected alignment size")

    private fun DataInputStream.readInts(count: Int) = IntArray(count) { readInt() }

    private companion object {
        const val TAG = "LyricAlign"
        const val DEFAULT_LIMIT = 2_000
    }
}
