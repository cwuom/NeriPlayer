package moe.ouom.neriplayer.data.model.insight

object InsightRevision {
    const val NETEASE = 2
    const val LOCAL = 6
}

/** 高潮与情绪结果的来源；[revision] 是这一版应用产出结论时的算法或解析版本。 */
enum class InsightSource(val storageKey: String, val revision: Int) {
    Netease("netease", InsightRevision.NETEASE),
    Local("local", InsightRevision.LOCAL);

    companion object {
        fun fromStorageKey(key: String?): InsightSource? = entries.firstOrNull { it.storageKey == key }
    }
}

/**
 * 一段高潮。
 *
 * @property peakMs 段内最强的一刻，来源没有给出时为 null
 * @property confidence 0..1，同一次分析里越高证据越强；平台标注固定为 1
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
 * @property others 其余高潮：同一副歌在别处的复现，以及证据与主高潮相近的段落；按时间升序，不含 [main]
 * @property supplement 参与补充或修正的另一来源
 * @property tentative [main] 只是粗略估计，还没有得到印证，不能当作主高潮呈现
 */
data class TrackChorus(
    val main: ChorusSpan,
    val others: List<ChorusSpan> = emptyList(),
    val source: InsightSource,
    val supplement: InsightSource? = null,
    val tentative: Boolean = false
)

/**
 * 音乐情绪；[storageKey] 会落库，改名时不能动它。
 *
 * @property valence 效价，0 低落 1 明快
 * @property arousal 唤醒度，0 沉静 1 亢奋
 */
enum class MusicMood(val storageKey: String, val valence: Float, val arousal: Float) {
    Happy("happy", 0.80f, 0.62f),
    Energetic("energetic", 0.64f, 0.78f),
    Euphoric("euphoric", 0.66f, 0.90f),
    Passionate("passionate", 0.50f, 0.80f),
    Confident("confident", 0.55f, 0.70f),
    Sweet("sweet", 0.76f, 0.46f),
    Romantic("romantic", 0.60f, 0.42f),
    Healing("healing", 0.60f, 0.34f),
    Relaxed("relaxed", 0.64f, 0.28f),
    Calm("calm", 0.50f, 0.14f),
    Dreamy("dreamy", 0.46f, 0.32f),
    Longing("longing", 0.34f, 0.36f),
    Lonely("lonely", 0.24f, 0.26f),
    Sad("sad", 0.20f, 0.34f),
    Heartbroken("heartbroken", 0.20f, 0.46f),
    Melancholy("melancholy", 0.15f, 0.26f),
    Tense("tense", 0.22f, 0.78f);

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
 * @property supplement 参与补充的另一来源
 */
data class TrackMood(
    val moods: List<MoodShare>,
    val tags: List<String> = emptyList(),
    val bpm: Int? = null,
    val source: InsightSource,
    val supplement: InsightSource? = null
)

/** 一首歌当前可用的结论；两项各自合成，来源可以不同。 */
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
