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
    class Result(val lines: List<LyricEntry>, val translation: List<LyricEntry>)

    /**
     * [subtitle] 是播放接口里 subtitle 那一段的原文。[language] 空着就是自动，中文优先；
     * [usesAi] 为 false 时只用人工做的，除非 [language] 点名要自动生成的
     */
    suspend fun read(subtitle: String, language: String = "", usesAi: Boolean = true): Result? {
        val tracks = parseBiliSubtitleTracks(JSONObject(subtitle))
        for (track in biliSubtitleTrackCandidates(tracks, language, usesAi)) {
            val lines = cues(track.url)
            if (lines.isEmpty()) continue
            val translation = selectBiliTranslatedSubtitleTrack(track, tracks, aiSubtitleAllowed = usesAi)
            return Result(lines, translation?.let { cues(it.url) }.orEmpty())
        }
        return null
    }

    fun tracks(subtitle: String): List<SubtitleTrack> =
        parseBiliSubtitleTracks(JSONObject(subtitle)).map { SubtitleTrack(it.lan, it.lanDoc, it.isAiGenerated) }.distinctBy { it.language }

    private suspend fun cues(url: String): List<LyricEntry> {
        val text = loadText(url) ?: return emptyList()
        return runCatching { toBiliSubtitleLyricEntries(parseBiliSubtitleCues(JSONObject(text))) }.getOrDefault(emptyList())
    }
}
