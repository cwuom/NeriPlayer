package moe.ouom.neriplayer.data.model.insight

/** 高潮与情绪结果的来源。 */
enum class InsightSource(val storageKey: String) {
    Netease("netease"),
    Local("local");

    companion object {
        fun fromStorageKey(key: String?): InsightSource? = entries.firstOrNull { it.storageKey == key }
    }
}

/**
 * 一段高潮。
 *
 * @property peakMs 段内最强的一刻，来源没有给出时为 null
 * @property confidence 0..1；平台标注固定为 1
 */
data class ChorusSpan(
    val startMs: Long,
    val endMs: Long,
    val peakMs: Long? = null,
    val confidence: Float = 1f
) {
    val durationMs: Long get() = endMs - startMs

    fun contains(positionMs: Long): Boolean = positionMs in startMs until endMs
}

/**
 * 一首歌的高潮分布。
 *
 * @property main 主高潮，进度条上着重呈现
 * @property others 同一副歌在别处的复现，按时间升序，不含 [main]
 */
data class TrackChorus(
    val main: ChorusSpan,
    val others: List<ChorusSpan> = emptyList(),
    val source: InsightSource
)

/** 音乐情绪；[storageKey] 会落库，改名时不能动它。 */
enum class MusicMood(val storageKey: String) {
    Happy("happy"),
    Energetic("energetic"),
    Euphoric("euphoric"),
    Passionate("passionate"),
    Confident("confident"),
    Sweet("sweet"),
    Romantic("romantic"),
    Healing("healing"),
    Relaxed("relaxed"),
    Calm("calm"),
    Dreamy("dreamy"),
    Longing("longing"),
    Lonely("lonely"),
    Sad("sad"),
    Heartbroken("heartbroken"),
    Melancholy("melancholy"),
    Tense("tense");

    companion object {
        private val byKey = entries.associateBy(MusicMood::storageKey)

        fun fromStorageKey(key: String): MusicMood? = byKey[key]
    }
}

/** 一种情绪及其占比；同一首歌的 [weight] 之和为 1。 */
data class MoodShare(val mood: MusicMood, val weight: Float)

/**
 * 一首歌的情绪画像。
 *
 * @property moods 按占比降序，可以有多种
 * @property tags 情绪之外的原文标签，例如曲风与场景
 */
data class TrackMood(
    val moods: List<MoodShare>,
    val tags: List<String> = emptyList(),
    val bpm: Int? = null,
    val source: InsightSource
)

/** 一首歌当前可用的结论；两项各自独立回退，来源可以不同。 */
data class TrackInsight(
    val chorus: TrackChorus? = null,
    val mood: TrackMood? = null
)

/** 需要哪几项结论；用户可以只开其中一项。 */
data class InsightParts(val chorus: Boolean, val mood: Boolean) {
    val any: Boolean get() = chorus || mood
}

/**
 * [audioMs] 这个版本的结论能否用在时长为 [playingMs] 的音频上，任一时长未知时不作判断。
 *
 * 同一首歌可能换成别的音源播放，前奏长短不同，高潮的时间点就对不上。
 * 平台时长精确到毫秒；本地时长来自解码，封装格式报告的时长本身会有几秒误差。
 */
fun InsightSource.coversAudio(audioMs: Long?, playingMs: Long?): Boolean {
    if (audioMs == null || playingMs == null || audioMs <= 0L || playingMs <= 0L) return true
    val tolerance = when (this) {
        InsightSource.Netease -> 1_500L
        InsightSource.Local -> maxOf(6_000L, playingMs * 3 / 100)
    }
    return kotlin.math.abs(audioMs - playingMs) <= tolerance
}
