package moe.ouom.neriplayer.core.player.lyrics.align

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.core.player.lyrics.align.engine.AlignableSong
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics
import moe.ouom.neriplayer.lyrics.align.LyricAlignPlan
import java.io.IOException

/** 照着歌声对过一首歌的几份候选歌词以后得到的结果 */
sealed interface LibraryLyricTiming {
    /** 第 [index] 份和歌声对得上；[lyrics] 直接存下来，用默认偏移播放就是同步的 */
    data class Timed(val index: Int, val lyrics: AlignedLyrics, val alignedLines: Int, val totalLines: Int) : LibraryLyricTiming

    /** 听过了，但没有一份对得上，多半不是这首歌或这个版本的歌词 */
    data object NoMatch : LibraryLyricTiming

    /** 取不到音频、读不了，或者歌太长 */
    data object Unavailable : LibraryLyricTiming
}

/**
 * 给歌单里没在播放的歌听出逐字时间
 *
 * 每首歌只听一遍，几份候选歌词都拿来对，留下对得最多的那份。已经下载的直接读文件，
 * 没下载的取一份最低音质，听完就删。和播放页共用一套模型，两边轮流用
 */
class LibraryLyricAligner internal constructor(
    private val aligner: LyricAligner,
    private val assets: Flow<LyricAlignAssets?>,
    /** 现在的网络不按流量计费；否则只能听已经下载的歌 */
    private val canDownload: () -> Boolean,
    private val audio: suspend (SongItem) -> FetchedAudio?,
    /** 这首歌播放时会用的歌词偏移，听出来的时间要按它存 */
    private val lyricOffsetMs: (SongItem) -> Long
) {
    private val turn = Mutex()

    /** 模型装好没有 */
    val installed: Flow<Boolean> = assets.map { it != null }

    fun canDownloadAudio(): Boolean = canDownload()

    /**
     * 可以几首一起调用：音频同时取，模型一次只听一首
     *
     * [song] 按补全以后的样子传进来：歌词来源不同，播放时用的默认偏移也不同
     */
    suspend fun time(song: (Int) -> SongItem, candidates: List<List<LyricEntry>>): LibraryLyricTiming {
        // 刚启动时还没查清楚有没有装好，等一会儿就有结果
        val installed = withTimeoutOrNull(ASSETS_WAIT_MS) { assets.firstOrNull() } ?: return LibraryLyricTiming.Unavailable
        return try {
            val copy = audio(song(0)) ?: return LibraryLyricTiming.Unavailable
            copy.use { turn.withLock { compare(it.audio, installed, song, candidates) } }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: IOException) {
            unreadable(error)
        } catch (error: RuntimeException) {
            unreadable(error)
        } catch (error: LinkageError) {
            unreadable(error)
        }
    }

    private fun unreadable(error: Throwable): LibraryLyricTiming {
        NPLogger.w(TAG, "song could not be listened to", error)
        return LibraryLyricTiming.Unavailable
    }

    private suspend fun compare(
        audio: TrackAudio,
        installed: LyricAlignAssets,
        song: (Int) -> SongItem,
        candidates: List<List<LyricEntry>>
    ): LibraryLyricTiming {
        repeat(DECODER_ATTEMPTS) {
            val timing = aligner.borrow { engine ->
                val plans = candidates.map { engine.plan(it, installed) }
                if (plans.all { it == null }) return@borrow LibraryLyricTiming.NoMatch
                engine.hear(audio, installed) {}?.use { heard -> best(heard, plans, song, candidates) }
            }
            if (timing != null) return timing
            delay(DECODER_RETRY_MS)
        }
        return LibraryLyricTiming.Unavailable
    }

    private fun best(
        heard: AlignableSong,
        plans: List<LyricAlignPlan?>,
        song: (Int) -> SongItem,
        candidates: List<List<LyricEntry>>
    ): LibraryLyricTiming {
        val timed = plans.mapIndexedNotNull { index, plan ->
            val alignment = plan?.let(heard::align)?.takeIf { it.mostlyTrusted } ?: return@mapIndexedNotNull null
            val entries = candidates[index]
            // 自带逐字时间的整份挪一下就准时，保留它原来的字
            val calibration = if (entries.any { !it.words.isNullOrEmpty() }) LyricCalibration.SHIFT_FIRST else LyricCalibration.ALL_WORDS
            alignment.calibrate(entries, calibration) { lyricOffsetMs(song(index)) }
                ?.let { LibraryLyricTiming.Timed(index, it.lyrics, it.alignedLines, it.totalLines) }
        }
        // 一样多时留排在前面的，它本来就更像这首歌
        return timed.maxByOrNull { it.alignedLines } ?: LibraryLyricTiming.NoMatch
    }

    internal companion object {
        private const val TAG = "LyricAlign"
        private const val ASSETS_WAIT_MS = 5_000L
        const val DECODER_ATTEMPTS = 6
        const val DECODER_RETRY_MS = 5_000L
    }
}
