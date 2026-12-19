package moe.ouom.neriplayer.data.sync.archive

import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncLyricTexts

/** 记录中的歌词字段与内存文本之间的转换，默认按旧协议直接内嵌全文 */
internal interface SyncRecordLyrics {
    fun override(song: SyncSong): SyncSong = SyncLyricTexts.share(song)
    fun container(song: SyncSong): SyncSong = SyncLyricTexts.share(song)

    companion object : SyncRecordLyrics
}
