@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lyrics.align

import androidx.core.net.toUri
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TeeDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.audio.analysis.TrackInsightAnalyzer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.prefetch.PrefetchCallFactory
import moe.ouom.neriplayer.core.player.prefetch.readServerPrefetch
import moe.ouom.neriplayer.data.model.SongItem
import okhttp3.Call
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

/** 要听的一份音频；另取来的带着临时文件，听完关闭就删掉 */
internal class FetchedAudio(val audio: TrackAudio, private val temporary: File? = null) : AutoCloseable {
    override fun close() {
        temporary?.delete()
    }
}

/**
 * 把一首歌另取一份最低音质，存成临时文件
 *
 * 不进播放缓存，否则以后会用低音质播放。按流量计费的网络上不取，只等正在播放的那份缓存完整。
 * 可以同时取几首，各存各的文件；[directory] 只能给一个实例用
 */
internal class LowestQualityFetcher(
    private val directory: File,
    private val calls: Call.Factory,
    /** 现在的网络不按流量计费；下载途中变了也会停下 */
    private val unmetered: () -> Boolean,
    /** 按顺序试的地址，没有合适的就为空；playingKey 是正在播放的那份录音，不在播放时为空串 */
    private val resolve: suspend (song: SongItem, playingKey: String) -> List<String>,
    /** 播放器还没准备好时返回 null */
    private val sources: (Call.Factory) -> DataSource.Factory?
) {
    private val names = AtomicInteger()

    /** 上次退出应用时没听完的，这次第一回用到时清掉 */
    private val emptied by lazy { directory.also(File::deleteRecursively) }

    /** 太长、取不到或者中途断开时返回 null；[permitted] 可以比 [unmetered] 更严 */
    suspend fun fetch(song: SongItem, playingKey: String = "", permitted: () -> Boolean = unmetered): FetchedAudio? {
        if (song.durationMs > TrackInsightAnalyzer.MAX_SECONDS * 1_000L || !permitted()) return null
        var fetched: FetchedAudio? = null
        try {
            withContext(Dispatchers.IO) {
                fetched = runCatchingNonCancellation { resolve(song, playingKey) }
                    .onFailure { NPLogger.w(TAG, "no lowest quality address: id=${song.id}", it) }
                    .getOrDefault(emptyList())
                    .firstNotNullOfOrNull { download(it, permitted) }
            }
            return fetched
        } catch (cancellation: CancellationException) {
            // 刚下载完就被取消时，调用方拿不到它
            fetched?.close()
            throw cancellation
        }
    }

    private suspend fun download(url: String, permitted: () -> Boolean): FetchedAudio? {
        emptied.mkdirs()
        val file = File(emptied, FILE_NAME + names.incrementAndGet())
        var fetched: FetchedAudio? = null
        try {
            val bytes = copyTo(file, url, permitted)
            NPLogger.d(TAG, "fetched $bytes bytes of the lowest quality: ${playbackLogReference(url)}")
            if (bytes in 1 until MAX_BYTES) fetched = FetchedAudio(TrackAudio.Local(file.path), file)
        } catch (error: IOException) {
            NPLogger.w(TAG, "lowest quality download failed: ${playbackLogReference(url)}", error)
        } finally {
            if (fetched == null) file.delete()
        }
        return fetched
    }

    private suspend fun copyTo(file: File, url: String, permitted: () -> Boolean): Long {
        val cancellable = PrefetchCallFactory(calls)
        val upstream = sources(cancellable)?.createDataSource() ?: throw IOException("Player is not ready")
        var allowed = true
        val bytes = readServerPrefetch(TeeDataSource(upstream, FileSink(file)), DataSpec(url.toUri()), MAX_BYTES, cancellable) {
            allowed = allowed && permitted()
            allowed
        }
        if (!allowed) throw IOException("The network became metered")
        return bytes
    }

    private class FileSink(private val file: File) : DataSink {
        private var output: OutputStream? = null

        override fun open(dataSpec: DataSpec) {
            output = FileOutputStream(file)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            checkNotNull(output).write(buffer, offset, length)
        }

        override fun close() {
            output?.close()
            output = null
        }
    }

    internal companion object {
        private const val TAG = "LyricAlign"
        private const val FILE_NAME = "song"

        /** 最低音质的 15 分钟歌曲也只有十几 MB，超过这个数说明给的不是低音质 */
        const val MAX_BYTES = 40L * 1024 * 1024
    }
}
