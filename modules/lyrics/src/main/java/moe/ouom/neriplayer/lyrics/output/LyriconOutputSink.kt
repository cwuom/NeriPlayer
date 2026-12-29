package moe.ouom.neriplayer.lyrics.output

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

internal interface LyriconOutputSink {
    /** [song] 为 null 表示队列空了，上一首的歌词要撤下 */
    fun updateSong(song: SongItem?, lyrics: List<LyricEntry>?, translatedLyrics: List<LyricEntry>?, lyricOffsetMs: Long)
    fun setPlaybackState(playing: Boolean)
    fun setLyricOffset(offsetMs: Long)
    fun setPosition(positionMs: Long)
}
