package moe.ouom.neriplayer.core.player.audio.analysis

import moe.ouom.neriplayer.data.model.insight.InsightParts
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.TrackChorus
import moe.ouom.neriplayer.data.model.insight.TrackMood

/** 本地分析的结论；没有要求的那一项，或证据不足以判断时为 null。 */
data class TrackAnalysis(val chorus: TrackChorus?, val mood: TrackMood?)

/** 本地分析入口：特征进、结论出，不碰线程、文件和网络。 */
object TrackInsightAnalyzer {
    /** 再长就不是一首歌，而是播客、有声书或串烧；自相似矩阵的内存也随时长平方增长。 */
    const val MAX_SECONDS = 900

    private const val MIN_CELLS = 48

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
        val chroma = Tonality.foldChroma(features)
        val curve = IntensityAnalyzer.analyze(features, chroma)
        checkpoint()
        return TrackAnalysis(
            chorus = if (wanted.chorus) findChorus(features, chroma, curve, lyrics, title, checkpoint) else null,
            mood = if (wanted.mood) readMood(features, curve, lyrics, checkpoint) else null
        )
    }

    private fun findChorus(
        features: TrackFeatures,
        chroma: ChromaTrack,
        curve: IntensityCurve,
        lyrics: List<TimedLyric>,
        title: String,
        checkpoint: () -> Unit
    ): TrackChorus? {
        val matrix = RefrainMatrix.build(features, chroma, checkpoint)
        val sheet = LyricSheetReader.read(lyrics, title, features.durationSeconds, checkpoint)
        return ChorusDetector(features, curve, matrix, sheet, checkpoint).detect()
    }

    /** 从头到尾没有声音时返回 null，否则公式里的常数项会凭空给出一种情绪。 */
    private fun readMood(
        features: TrackFeatures,
        curve: IntensityCurve,
        lyrics: List<TimedLyric>,
        checkpoint: () -> Unit
    ): TrackMood? {
        if (IntensityAnalyzer.audibleRange(features).isEmpty()) return null
        val cues = MoodCueReader.read(features, curve, checkpoint)
        return TrackMood(
            moods = MoodClassifier.classify(cues, LyricMoodLexicon.evidence(lyrics)),
            bpm = cues.bpm,
            source = InsightSource.Local
        )
    }
}
