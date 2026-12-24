package moe.ouom.neriplayer.core.mod

import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import java.io.IOException

/**
 * 响一下模组带来的提示音
 *
 * 和按键音走同一条音量，手机静音时听不到，也不会让正在放的歌停下或变轻。一次只响一个，新的接替前面的。
 * 声音直接从内存里读，不往磁盘上写文件
 */
internal class ModSoundPlayer(private val create: () -> MediaPlayer = ::MediaPlayer) {
    private var playing: MediaPlayer? = null

    fun play(sound: ByteArray, volume: Float) {
        val player = create()
        try {
            prepare(player, sound)
        } catch (error: IOException) {
            player.release()
            throw error
        }
        player.setVolume(volume, volume)
        player.setOnCompletionListener(::finish)
        player.setOnErrorListener { failed, _, _ -> finish(failed); true }
        synchronized(this) {
            playing?.release()
            playing = player
            player.start()
        }
    }

    private fun prepare(player: MediaPlayer, sound: ByteArray) {
        try {
            player.setAudioAttributes(QUIET)
            player.setDataSource(Bytes(sound))
            player.prepare()
        } catch (error: IOException) {
            throw IOException("this phone cannot play the sound", error)
        } catch (error: RuntimeException) {
            // 读不懂的文件，各个手机抛出的不一样，有的是 IllegalStateException，有的是 IllegalArgumentException
            throw IOException("this phone cannot play the sound", error)
        }
        if (player.duration > MAX_MILLIS) throw IOException("the sound is longer than ${MAX_MILLIS / 1000} seconds")
    }

    @Synchronized
    private fun finish(player: MediaPlayer) {
        player.release()
        if (playing === player) playing = null
    }

    private class Bytes(private val content: ByteArray) : MediaDataSource() {
        override fun getSize(): Long = content.size.toLong()
        override fun close() = Unit

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= content.size) return -1
            val count = minOf(size, content.size - position.toInt())
            content.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            return count
        }
    }

    private companion object {
        const val MAX_MILLIS = 10_000
        val QUIET: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    }
}
