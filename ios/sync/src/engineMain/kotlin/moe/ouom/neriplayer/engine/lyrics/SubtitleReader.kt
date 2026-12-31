package moe.ouom.neriplayer.engine.lyrics

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.platform.bilibili.lyrics.biliSubtitleTrackCandidates
import moe.ouom.neriplayer.platform.bilibili.lyrics.parseBiliSubtitleCues
import moe.ouom.neriplayer.platform.bilibili.lyrics.parseBiliSubtitleTracks
import moe.ouom.neriplayer.platform.bilibili.lyrics.selectBiliTranslatedSubtitleTrack
import moe.ouom.neriplayer.platform.bilibili.lyrics.toBiliSubtitleLyricEntries
import org.json.JSONObject

/** 视频带的一条字幕。[language] 是平台的写法，例如 `zh-Hans`、`ai-zh` */
data class SubtitleTrack(val language: String, val name: String, val isAiGenerated: Boolean)

/** 把哔哩哔哩的 CC 字幕当歌词用；选哪条轨道、怎么切行都和安卓一致 */
class SubtitleReader(private val loadText: suspend (url: String) -> String?) {
    /**
     * [isWhole] 为 false 是有的轨道没读到，再读一次可能不一样。一条字幕都没有时 [lines] 是空的。
     * [isSubstitute] 是最该用的那条没读到，拿后面的顶上来的
     */
    class Result(val lines: List<LyricEntry>, val translation: List<LyricEntry>, val isWhole: Boolean, val isSubstitute: Boolean = false)

    /**
     * [subtitle] 是播放接口里 subtitle 那一段的原文。[language] 空着就是自动，中文优先；
     * [usesAi] 为 false 时只用人工做的，除非 [language] 点名要自动生成的
     */
    suspend fun read(subtitle: String, language: String = "", usesAi: Boolean = true): Result {
        val list = JSONObject(subtitle)
        val tracks = parseBiliSubtitleTracks(list)
        val candidates = biliSubtitleTrackCandidates(tracks, language, usesAi)
        for (track in candidates) {
            val lines = cues(track.url)
            if (lines.isEmpty()) continue
            val other = selectBiliTranslatedSubtitleTrack(track, tracks, aiSubtitleAllowed = usesAi)
            val translation = other?.let { cues(it.url) }.orEmpty()
            val isSubstitute = track != candidates.first()
            return Result(lines, translation, isWhole = !isSubstitute && (other == null || translation.isNotEmpty()), isSubstitute)
        }
        // 平台有时给的清单缺一截，那时说不准到底有没有
        return Result(emptyList(), emptyList(), isWhole = candidates.isEmpty() && list.optJSONArray("subtitles")?.length() == tracks.size)
    }

    fun tracks(subtitle: String): List<SubtitleTrack> =
        parseBiliSubtitleTracks(JSONObject(subtitle)).map { SubtitleTrack(it.lan, it.lanDoc, it.isAiGenerated) }.distinctBy { it.language }

    private suspend fun cues(url: String): List<LyricEntry> {
        val text = loadText(url) ?: return emptyList()
        return runCatching { toBiliSubtitleLyricEntries(parseBiliSubtitleCues(JSONObject(text))) }.getOrDefault(emptyList())
    }
}
