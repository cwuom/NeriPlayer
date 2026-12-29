package moe.ouom.neriplayer.lyrics.lyricon

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.output.LyriconOutputSink

/** 和应用里一样交给 [LyriconController]，只是不经过全局的 [LyriconManager] */
internal class ControllerOutputSink(private val controller: LyriconController) : LyriconOutputSink {
    override fun updateSong(song: SongItem?, lyrics: List<LyricEntry>?, translatedLyrics: List<LyricEntry>?, lyricOffsetMs: Long) =
        controller.updateSong(song, lyrics, translatedLyrics, lyricOffsetMs)

    override fun setPlaybackState(playing: Boolean) = controller.setPlaybackState(playing)

    override fun setLyricOffset(offsetMs: Long) = controller.setLyricOffset(offsetMs)

    override fun setPosition(positionMs: Long) = controller.setPosition(positionMs)
}
