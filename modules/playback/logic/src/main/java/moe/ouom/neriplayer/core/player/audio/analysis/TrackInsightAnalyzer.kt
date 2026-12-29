package moe.ouom.neriplayer.core.player.audio.analysis

import moe.ouom.neriplayer.core.player.audio.analysis.mood.MoodListener
import moe.ouom.neriplayer.data.model.insight.InsightParts
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackMood

/** 本地分析的结论；没有要求的那一项，或证据不足以判断时为 null。 */
data class TrackAnalysis(val chorus: TrackChorus?, val mood: TrackMood?)

/** 本地分析入口：特征进、结论出，不碰线程、文件和网络。 */
object TrackInsightAnalyzer {
    /** 再长就不是一首歌，而是播客、有声书或串烧；自相似矩阵的内存也随时长平方增长。 */
    const val MAX_SECONDS = 900

    private const val MIN_CELLS = 48
    private const val TITLE_WEIGHT = 0.5f

    /**
     * 太短的片段（试听、提示音）和超过 [MAX_SECONDS] 的音频谈不上歌曲结构，返回 null。
     *
     * 计算途中会反复调用 [checkpoint]，调用方可以在其中抛出异常来中止。
     */
    fun analyze(
        features: TrackFeatures,
        lyrics: List<TimedLyric>,
        title: String,
        wanted: InsightParts = InsightParts(chorus = true, mood = true),
        checkpoint: () -> Unit = {}
    ): TrackAnalysis? {
        if (features.cellCount < MIN_CELLS || features.durationSeconds > MAX_SECONDS) return null
        checkpoint()
        return TrackAnalysis(
            chorus = if (wanted.chorus) findChorus(features, lyrics, title, checkpoint) else null,
            mood = if (wanted.mood) readMood(features, lyrics, title, checkpoint) else null
        )
    }

    private fun findChorus(
        features: TrackFeatures,
        lyrics: List<TimedLyric>,
        title: String,
        checkpoint: () -> Unit
    ): TrackChorus? {
        val chroma = Tonality.foldChroma(features)
        val curve = IntensityAnalyzer.analyze(features, chroma)
        checkpoint()
        val matrix = RefrainMatrix.build(features, chroma, checkpoint)
        val sheet = LyricSheetReader.read(lyrics, title, features.durationSeconds, checkpoint)
        return ChorusDetector(features, curve, matrix, sheet, checkpoint).detect()
    }

    /** 声音证据不足时不让歌词或公式里的常数项单独决定情绪 */
    private fun readMood(
        features: TrackFeatures,
        lyrics: List<TimedLyric>,
        title: String,
        checkpoint: () -> Unit
    ): TrackMood? {
        val cues = MoodListener.read(features, checkpoint) ?: return null
        return TrackMood(
            moods = MoodClassifier.classify(cues, textEvidence(lyrics, title)),
            bpm = cues.bpm,
            source = InsightSource.Local
        )
    }

    // 只在缺歌词时借用歌名，避免重算副歌，也不让版本名或歌名盖过歌词里的否定
    private fun textEvidence(lyrics: List<TimedLyric>, title: String): Map<MusicMood, Float> {
        if (lyrics.any { it.text.isNotBlank() }) return LyricMoodLexicon.evidence(lyrics)
        val name = withoutTitleNotes(title).trim()
        if (name.isEmpty()) return emptyMap()
        return LyricMoodLexicon.evidence(listOf(TimedLyric(0L, name))).mapValues { it.value * TITLE_WEIGHT }
    }

    // 闭合时才删掉配对的备注，嵌套版本名和缺右括号的歌名都能保留正文
    private fun withoutTitleNotes(title: String): String = buildString(title.length) {
        val notes = ArrayDeque<Pair<Char, Int>>()
        for (ch in title) {
            if (notes.lastOrNull()?.first == ch) {
                setLength(notes.removeLast().second)
                append(' ')
                continue
            }
            when (ch) {
                '(' -> notes.addLast(')' to length)
                '（' -> notes.addLast('）' to length)
                '[' -> notes.addLast(']' to length)
                '【' -> notes.addLast('】' to length)
            }
            append(ch)
        }
    }
}
