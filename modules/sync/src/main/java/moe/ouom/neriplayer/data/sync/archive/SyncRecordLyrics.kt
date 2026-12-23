package moe.ouom.neriplayer.data.sync.archive

import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncLyricTexts

/** 记录中的歌词字段与内存文本之间的转换，默认按旧协议直接内嵌全文 */
internal interface SyncRecordLyrics {
    fun override(song: SyncSong): SyncSong = SyncLyricTexts.share(song)
    fun container(song: SyncSong): SyncSong = SyncLyricTexts.share(song)

    /** 不还原文本，只把这条记录引用的歌词计入展开预算；全文内嵌时已随记录本身计量 */
    fun measure(payload: ByteArray) = Unit

    companion object : SyncRecordLyrics
}
