package moe.ouom.neriplayer.core.player.lyrics.align

import moe.ouom.neriplayer.common.io.writeTextAtomically
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.lyrics.align.AlignedLyricLine
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * 一次对齐的结果
 *
 * [lyricOffsetMs] 是第一次换上它时这首歌的歌词偏移。对齐已经把歌词放到了唱的那一刻，当时的偏移不用再算；
 * 用户以后再调，就在它的基础上整体移动。还没有换上过时为空
 */
internal class StoredAlignment(val alignment: LyricAlignment, val lyricOffsetMs: Long? = null)

/** 音频、歌词、模型和对齐的算法都相同，对齐结果才相同；文件名里看不出是哪首歌 */
internal fun alignmentKey(audioIdentity: String, lyricFingerprint: String, modelVersion: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(listOf(audioIdentity, lyricFingerprint, modelVersion, ALIGNER_REVISION).joinToString("\u0000").toByteArray())
        .take(KEY_BYTES).joinToString("") { "%02x".format(it) }

/** 预处理的结果不分音质，按录音存；开头不会和播放时的缓存键混淆 */
internal fun recordingIdentity(ownRecording: String): String = "recording|$ownRecording"

/** 对齐的规则改了就加一，以前存的结果不再使用 */
internal const val ALIGNER_REVISION = 10
private const val KEY_BYTES = 20
private const val EXTENSION = ".align"
private const val BATCH_FILE = "batch"
private const val EVICTED_FILE = "evicted"
private const val FORMAT = 2
private const val MAX_LINES = 20_000
private const val MAX_UNITS = 4_096

/** 以前放在缓存目录里，系统会清掉；搬过来接着用。搬不动时从头存，只是要重算 */
internal fun keptAlignments(directory: File, cached: File): File = directory.also {
    if (it.exists() || !cached.isDirectory) return@also
    it.parentFile?.mkdirs()
    if (!cached.renameTo(it)) NPLogger.w("LyricAlign", "stored alignments could not be moved")
}

/** 听过的音频不留，只留这里的结果，一首歌几 KB；太多时先删最久没用过的 */
internal class LyricAlignmentStore(private val directory: File, private val limit: Int = DEFAULT_LIMIT) {
    /** 没能写进磁盘的，这次运行里照样要读得到：丢了 [StoredAlignment.lyricOffsetMs]，用户调过的偏移就会被当成刚换上时的 */
    private val unsaved = LinkedHashMap<String, StoredAlignment>()

    /** 怎么都对不上的，只在这次运行里记着；音频、歌词或模型变了，键也跟着变 */
    private val unmatched = LinkedHashSet<String>()

    /** 还没读过时为空 */
    private var evictedUntilMs: Long? = null

    @Synchronized
    fun read(key: String): StoredAlignment? {
        unsaved[key]?.let { return it }
        if (key in unmatched) return NOTHING_MATCHED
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

    /** 记下刚算出来的结果，对不上的也记，省得再听一遍 */
    fun remember(key: String, alignment: LyricAlignment?): StoredAlignment =
        if (alignment == null) rememberUnmatched(key) else StoredAlignment(alignment).also { write(key, it) }

    /** 不写进磁盘：原生层内存不够时也是这个结果，重启以后值得再试 */
    @Synchronized
    fun rememberUnmatched(key: String): StoredAlignment {
        unmatched += key
        if (unmatched.size > MAX_UNMATCHED) unmatched.remove(unmatched.first())
        return NOTHING_MATCHED
    }

    /** 存不下只影响下次启动以后的速度 */
    @Synchronized
    fun write(key: String, stored: StoredAlignment) {
        // 没有一行的读不回来
        if (stored.alignment.lines.isEmpty()) return
        val temporary = File(directory, "$key.tmp")
        try {
            directory.mkdirs()
            DataOutputStream(temporary.outputStream().buffered()).use { encode(stored, it) }
            Files.move(temporary.toPath(), fileOf(key).toPath(), StandardCopyOption.REPLACE_EXISTING)
            unsaved.remove(key)
            trim()
        } catch (error: IOException) {
            NPLogger.w(TAG, "alignment was not stored", error)
            temporary.delete()
            unsaved[key] = stored
            if (unsaved.size > MAX_UNSAVED) unsaved.remove(unsaved.keys.first())
        }
    }

    @Synchronized
    fun clear() {
        unsaved.clear()
        unmatched.clear()
        evictedUntilMs = null
        directory.listFiles()?.forEach(File::delete)
    }

    /** 这一批结果的编号，清空以后会换；靠它才知道记录里“做过”的那些还在不在 */
    @Synchronized
    fun batch(): String {
        val file = File(directory, BATCH_FILE)
        return try {
            if (!file.isFile) file.writeTextAtomically(UUID.randomUUID().toString())
            file.readText()
        } catch (error: IOException) {
            NPLogger.w(TAG, "alignment batch is unreadable", error)
            ""
        }
    }

    /** 存满时删到了哪一刻：在这之前算好、后来没再用过的已经不在了。没有删过时为 0 */
    @Synchronized
    fun evictedUntilMs(): Long = evictedUntilMs ?: try {
        File(directory, EVICTED_FILE).takeIf(File::isFile)?.readText()?.toLongOrNull() ?: 0L
    } catch (error: IOException) {
        NPLogger.w(TAG, "eviction time is unreadable", error)
        0L
    }.also { evictedUntilMs = it }

    private fun noteEviction(untilMs: Long) {
        if (untilMs <= evictedUntilMs()) return
        evictedUntilMs = untilMs
        try {
            File(directory, EVICTED_FILE).writeTextAtomically(untilMs.toString())
        } catch (error: IOException) {
            NPLogger.w(TAG, "eviction time was not stored", error)
        }
    }

    private fun fileOf(key: String) = File(directory, key + EXTENSION)

    private fun trim() {
        val (files, unfinished) = (directory.listFiles() ?: return).filter { it.name != BATCH_FILE && it.name != EVICTED_FILE }.partition { it.name.endsWith(EXTENSION) }
        unfinished.forEach(File::delete)
        if (files.size <= limit) return
        // 多删一成，不用每存一首都来排一次；先取出时间，排序时不再反复读文件信息
        val oldest = files.map { it to it.lastModified() }.sortedBy { it.second }.take(files.size - limit + limit / 10)
        oldest.forEach { it.first.delete() }
        oldest.lastOrNull()?.let { noteEviction(it.second) }
    }

    private fun encode(stored: StoredAlignment, output: DataOutputStream) {
        val alignment = stored.alignment
        output.writeByte(FORMAT)
        output.writeBoolean(stored.lyricOffsetMs != null)
        output.writeLong(stored.lyricOffsetMs ?: 0L)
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
        val started = input.readBoolean()
        val lyricOffsetMs = input.readLong().takeIf { started }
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
        const val DEFAULT_LIMIT = 10_000
        const val MAX_UNSAVED = 16
        const val MAX_UNMATCHED = 256
        val NOTHING_MATCHED = StoredAlignment(LyricAlignment(emptyList(), offsetMs = null, timed = false))
    }
}
