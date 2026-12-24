package moe.ouom.neriplayer.kmp.library

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliSponsorBlockSegment
import moe.ouom.neriplayer.engine.skip.VideoSkipRules
import moe.ouom.neriplayer.kmp.bilibili.BiliVideoId
import moe.ouom.neriplayer.kmp.bilibili.SponsorBlock
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.netease.runCatchingApi
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.SegmentSource

/** 视频里要跳过的一段 */
data class SkipRange(val startMs: Long, val endMs: Long)

/** 自己给哔哩哔哩视频划的跳过片段，按分 P 记，和安卓互相同步 */
class VideoSkips internal constructor(
    private val context: LibraryContext,
    private val marked: SponsorBlock,
    /** 查这首是视频的第几 P，要联网 */
    private val findPart: suspend (Song) -> Long,
    private val mainDispatcher: CoroutineDispatcher,
    private val player: () -> PlayerController
) {
    /** 从搜索和热门里加的歌、下载的文件都不带分 P 编号，查到过就记着 */
    private val parts = MutableStateFlow<Map<String, Long>>(emptyMap())

    internal val source = SegmentSource { song, stream, durationMs, wantsMarked ->
        ranges(video(song, stream)).map { BiliSponsorBlockSegment("own:${it.startMs}:${it.endMs}", "own", it.startMs, it.endOf(durationMs)) } +
            if (wantsMarked && stream.videoId != null) runCatchingApi { marked.segments(stream, durationMs) }.orEmpty() else emptyList()
    }

    /** 这个视频划了哪些。没网时查不到是第几 P，只划过一条就用那条，否则报错，不会当成没划过 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun saved(song: Song): List<SkipRange> = guarded {
        try {
            ranges(known(song))
        } catch (error: NeriException) {
            ranges(video(song, null)).ifEmpty { throw error }
        }
    }

    /** 重叠的会并成一段，返回并好以后的样子；全部删掉就是传空。正在放的马上就起作用 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun save(song: Song, ranges: List<SkipRange>): List<SkipRange> = guarded {
        val video = known(song)
        val durationMs = player().current.takeIf { it.song?.key == song.key }?.durationMs?.takeIf { it > 0 } ?: song.durationMs
        context.edit {
            val data = carriedSync()
            val rules = VideoSkipRules.replace(data.biliVideoSkipRules, video.id, video.part, ranges.map { it.startMs to it.endMs }, durationMs, context.now())
            if (rules != data.biliVideoSkipRules) putCarriedSync(data.copy(biliVideoSkipRules = rules))
        }
        withContext(mainDispatcher) { player().loadSegments() }
        ranges(video)
    }

    /** 分 P 编号为 0 时，按“这个视频只划过一条”来认，见 [VideoSkipRules.ranges] */
    private data class Video(val id: String, val part: Long)

    /** 下载的视频没有在线地址，编号从歌曲信息里拿 */
    private fun video(song: Song, stream: ResolvedStream?) = Video(
        id = stream?.videoId ?: BiliVideoId.legacy(song.id)?.first ?: song.id,
        part = stream?.videoPart?.takeIf { it > 0 } ?: song.partId.takeIf { it > 0 } ?: parts.value[song.key] ?: 0
    )

    private suspend fun known(song: Song): Video {
        if (song.platform != Platform.BILIBILI) throw NeriException(ErrorKind.UNAVAILABLE, "only videos have skip ranges")
        val video = video(song, player().current.takeIf { it.song?.key == song.key }?.stream)
        if (video.part > 0) return video
        val part = findPart(song)
        parts.update { it + (song.key to part) }
        return video.copy(part = part)
    }

    private suspend fun ranges(video: Video): List<SkipRange> =
        VideoSkipRules.ranges(context.database.use { carriedSync().biliVideoSkipRules }, video.id, video.part).map { (start, end) -> SkipRange(start, end) }

    private fun SkipRange.endOf(durationMs: Long): Long = if (durationMs > 0) minOf(endMs, durationMs) else endMs
}
