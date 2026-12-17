package moe.ouom.neriplayer.platform.netease.insight

import java.io.IOException
import kotlin.math.abs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.ChorusSpan
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.encyclopedia.parseNeteaseEncyclopediaSummary
import moe.ouom.neriplayer.platform.netease.encyclopedia.parseNeteaseSongDetail
import moe.ouom.neriplayer.platform.netease.encyclopedia.resolveNeteaseSongId
import org.json.JSONObject

/**
 * 网易云侧的高潮与情绪。
 *
 * 两个端点都可匿名访问。返回 null 表示平台没有收录这首歌；请求失败向上抛出，
 * 调用方据此区分“没有”和“没问到”，后者不能落库。
 */
class NeteaseTrackInsightSource internal constructor(
    private val loadChorus: suspend (Long) -> String,
    private val loadSummary: suspend (Long) -> String,
    private val loadDetail: suspend (Long) -> String
) {
    constructor(client: NeteaseClient) : this(
        client::getSongChorusCancellable,
        client::getSongEncyclopediaSummaryCancellable,
        { songId -> client.getSongDetailByIdsCancellable(listOf(songId)) }
    )

    /**
     * 确认 [subjectOf] 给出的曲目能代表这首歌，不能时返回 null。
     *
     * 其他来源的歌可能匹配过网易云曲目，但匹配的是歌名而不是录音版本；
     * 时长对不上说明前奏或剪辑不同，平台给的时间点放上去就是错的。
     */
    suspend fun resolveSongId(song: SongItem): Long? {
        resolveNeteaseSongId(song)?.let { return it }
        val matched = subjectOf(song) ?: return null
        if (song.durationMs <= 0L) return null
        val raw = loadDetail(matched)
        JSONObject(raw).requireSuccess("song detail")
        val duration = parseNeteaseSongDetail(raw)?.durationMs ?: return null
        return matched.takeIf { abs(duration - song.durationMs) <= MATCHED_DURATION_TOLERANCE_MS }
    }

    suspend fun chorus(songId: Long): TrackChorus? = parseNeteaseChorus(loadChorus(songId), songId)

    /** 平台可能只给曲风而不给情绪，此时 [TrackMood.moods] 为空，标签仍然有效。 */
    suspend fun mood(songId: Long): TrackMood? {
        val summary = parseNeteaseEncyclopediaSummary(loadSummary(songId)) ?: return null
        return TrackMood(
            moods = NeteaseMoodTags.moodsOf(summary.tags),
            tags = summary.genres + NeteaseMoodTags.nonMoodTags(summary.tags),
            bpm = summary.bpm,
            source = InsightSource.Netease
        )
    }

    companion object {
        private const val MATCHED_DURATION_TOLERANCE_MS = 1_500L

        /** 这首歌对应哪首平台曲目；只看已有信息，不产生请求。 */
        fun subjectOf(song: SongItem): Long? = resolveNeteaseSongId(song)
            ?: song.matchedSongId?.toLongOrNull()?.takeIf { it > 0L && song.matchedLyricSource == MusicPlatform.CLOUD_MUSIC }
    }
}

/** 风控等业务失败也会正常返回内容，不能当成“平台没有这首歌”。 */
private fun JSONObject.requireSuccess(request: String) {
    val code = optInt("code", -1)
    if (code != 200) throw IOException("NetEase $request request failed: code=$code")
}

/** 解析 `/api/song/chorus`；未收录时平台返回空数组，业务失败抛出 [IOException]。 */
internal fun parseNeteaseChorus(raw: String, songId: Long): TrackChorus? {
    val root = JSONObject(raw)
    root.requireSuccess("chorus")
    val items = root.optJSONArray("chorus") ?: root.optJSONArray("data") ?: return null
    val spans = (0 until items.length()).mapNotNull(items::optJSONObject)
        .filter { it.optLong("id", songId) == songId }
        .map { ChorusSpan(startMs = it.optLong("startTime", -1L), endMs = it.optLong("endTime", -1L)) }
        .filter { it.startMs >= 0L && it.endMs > it.startMs }
    val main = spans.firstOrNull() ?: return null
    return TrackChorus(main = main, others = spans.drop(1).sortedBy(ChorusSpan::startMs), source = InsightSource.Netease)
}
