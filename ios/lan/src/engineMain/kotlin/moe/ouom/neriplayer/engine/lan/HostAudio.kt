package moe.ouom.neriplayer.engine.lan

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import moe.ouom.neriplayer.lanltw.media.LanMediaStreamInput

/** 房主手里的一份声音，可能还在往本机下 */
interface HostAudio {
    val path: String
    val lengthBytes: Long

    /** 从 [offset] 起连着有多少字节可以读；0 表示还没下到，会接着去下；负数表示下不到了。任何线程都会来问 */
    fun available(offset: Long): Long
}

/** 边下边分享给房间。[onBroken] 在读不下去时报一次，由会话换一份新的 */
fun LanMediaServer.share(id: String, mimeType: String, audio: HostAudio, onBroken: () -> Unit) =
    publishStream(id, mimeType, audio.lengthBytes) { offset, limit ->
        val length = (audio.lengthBytes - offset).let { rest -> limit?.coerceAtMost(rest) ?: rest }
        LanMediaStreamInput(HostAudioInput(audio, offset, offset + length, onBroken), length)
    }

private class HostAudioInput(private val audio: HostAudio, private var position: Long, private val end: Long, private val onBroken: () -> Unit) : InputStream() {
    private val file = RandomAccessFile(File(audio.path), "r")
    private val single = ByteArray(1)

    @Volatile
    private var isClosed = false

    override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (position >= end) return -1
        if (length == 0) return 0
        val ready = awaitBytes()
        val count = synchronized(file) {
            if (isClosed) throw IOException("LOCAL_TRANSFER")
            file.seek(position)
            file.read(bytes, offset, minOf(length.toLong(), ready, end - position).toInt())
        }
        if (count <= 0) throw IOException("LOCAL_READ")
        position += count
        return count
    }

    private fun awaitBytes(): Long {
        repeat(WAITS) {
            if (isClosed) throw IOException("LOCAL_TRANSFER")
            val ready = audio.available(position)
            if (ready > 0) return ready
            if (ready < 0) {
                onBroken()
                throw IOException("SOURCE_CHANGED")
            }
            Thread.sleep(WAIT_MS)
        }
        // 对面等不了这么久，断开以后它会从停下的地方重新来取
        throw IOException("LOCAL_TRANSFER")
    }

    /** 换歌时由别的线程来关，不能关在读到一半的时候 */
    override fun close() = synchronized(file) {
        isClosed = true
        file.close()
    }

    private companion object {
        const val WAIT_MS = 20L
        const val WAITS = 600
    }
}
