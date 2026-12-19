package moe.ouom.neriplayer.core.player.lyrics.align.engine

import moe.ouom.neriplayer.lyrics.align.LyricAlignLanguage
import moe.ouom.neriplayer.lyrics.align.LyricPronouncer
import java.io.File
import java.io.IOException
import java.lang.ref.Reference
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** 普通话、粤语、英语和日语的读音表；文件只映射进内存，用到哪一页才读哪一页 */
internal class PronunciationTable private constructor(
    private val handle: Long,
    private val data: MappedByteBuffer
) : LyricPronouncer, AutoCloseable {

    override fun pronounce(text: String, unitEnds: IntArray, language: LyricAlignLanguage): List<IntArray> {
        val flat = LyricAlignNativeBridge.pronounce(handle, text, unitEnds, language.nativeId)
        // 原生层直接读这块内存；不写明还在用，正式版会删掉这个字段，内存就可能提前被回收
        Reference.reachabilityFence(data)
        return flat?.let { splitPronunciations(it, unitEnds.size) }.orEmpty()
    }

    override fun close() {
        LyricAlignNativeBridge.closePronunciation(handle)
        Reference.reachabilityFence(data)
    }

    companion object {
        /** @throws IOException 文件读不了或内容不对 */
        fun open(file: File): PronunciationTable {
            val data = FileChannel.open(file.toPath(), StandardOpenOption.READ).use {
                it.map(FileChannel.MapMode.READ_ONLY, 0L, it.size())
            }
            val handle = LyricAlignNativeBridge.openPronunciation(data)
            if (handle == 0L) throw IOException("Pronunciation table is damaged")
            return PronunciationTable(handle, data)
        }
    }
}

/** [flat] 依次是每个字的符号个数和符号编号 */
internal fun splitPronunciations(flat: IntArray, units: Int): List<IntArray> {
    val result = ArrayList<IntArray>(units)
    var position = 0
    while (position < flat.size) {
        val count = flat[position++]
        result += flat.copyOfRange(position, position + count)
        position += count
    }
    return result
}
