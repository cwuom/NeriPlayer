package moe.ouom.neriplayer.lyrics.lyricon

import android.content.Context
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

object LyriconManager {
    private val controller = LyriconController()

    fun initialize(context: Context, logoRes: Int) = controller.initialize(context, logoRes)

    fun setEnabled(isEnabled: Boolean) = controller.setEnabled(isEnabled)

    fun isInitialized(): Boolean = controller.isInitialized()

    fun release() = controller.release()

    fun setPlaybackState(isPlaying: Boolean) = controller.setPlaybackState(isPlaying)

    fun setPosition(positionMs: Long) = controller.setPosition(positionMs)

    fun setScreenInteractive(interactive: Boolean) = controller.setScreenInteractive(interactive)

    fun updatePlaybackProgress(positionMs: Long, durationMs: Long, speed: Float) =
        controller.updatePlaybackProgress(positionMs, durationMs, speed)

    fun setPlaybackSpeed(speed: Float) = controller.setPlaybackSpeed(speed)

    fun setLyricOffset(lyricOffsetMs: Long) = controller.setLyricOffset(lyricOffsetMs)

    fun updateSong(
        song: SongItem?,
        lyrics: List<LyricEntry>?,
        translatedLyrics: List<LyricEntry>?,
        lyricOffsetMs: Long = 0L,
    ) = controller.updateSong(song, lyrics, translatedLyrics, lyricOffsetMs)
}
