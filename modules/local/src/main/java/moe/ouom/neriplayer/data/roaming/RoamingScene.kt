package moe.ouom.neriplayer.data.roaming

import kotlin.math.hypot
import moe.ouom.neriplayer.data.model.insight.MusicMood

/**
 * 漫游时可以选的场景；名字会存盘，不能改。
 *
 * 分析结果里没有场景，只能从情绪推：[energy] 是合适的激烈程度，[brightness] 是至少要多明快。
 * 平台写明了场景的歌直接算
 *
 * @property wordless 有人唱歌会分心，没人唱的排前面
 */
enum class RoamingScene(
    private val energy: ClosedFloatingPointRange<Float>,
    private val brightness: Float,
    private val wordless: Boolean,
    private vararg val tags: String
) {
    STUDY(0.10f..0.44f, 0.42f, true, "学习", "读书", "阅读", "专注", "學習", "讀書", "閱讀", "專注"),
    WORKOUT(0.66f..1f, 0.45f, false, "运动", "健身", "跑步", "運動"),
    COMMUTE(0.42f..0.80f, 0.50f, false, "驾车", "开车", "旅行", "通勤", "駕車", "開車"),
    CAFE(0.24f..0.48f, 0.55f, false, "咖啡", "下午茶"),
    SLEEP(0f..0.34f, 0.42f, true, "助眠", "睡前", "睡眠", "催眠");

    private val near = FloatArray(MusicMood.entries.size) { closeness(MusicMood.entries[it], moodChosen = false) }
    private val nearWithMood = FloatArray(MusicMood.entries.size) { closeness(MusicMood.entries[it], moodChosen = true) }

    /** 一首歌有多适合，0..1。[moodChosen] 时明快还是低落听心情的，不然学习时就选不到伤感的歌 */
    fun fit(track: RoamingTrack<*>, moodChosen: Boolean): Float {
        if (track.isNamedFor(this)) return 1f
        val fit = track.mood.affinityBy(if (moodChosen) nearWithMood else near)
        return if (wordless && !track.instrumental) fit * SUNG_SHARE else fit
    }

    private fun isNamedBy(tag: String): Boolean = tags.any { it in tag }

    private fun closeness(mood: MusicMood, moodChosen: Boolean): Float {
        val tooWild = maxOf(energy.start - mood.arousal, mood.arousal - energy.endInclusive, 0f)
        val tooGloomy = if (moodChosen) 0f else (brightness - mood.valence).coerceAtLeast(0f)
        return moodCloseness(hypot(tooWild, tooGloomy))
    }

    companion object {
        private const val SUNG_SHARE = 0.7f

        /** 平台把场景和曲风放在一起给，场景不能再当成曲风列一遍 */
        internal fun names(tag: String): Boolean = entries.any { it.isNamedBy(tag) }

        /** 平台写明了适合哪几个场景，一个场景占一位 */
        internal fun namedIn(tags: List<String>): Int =
            entries.fold(0) { found, scene -> if (tags.any(scene::isNamedBy)) found or (1 shl scene.ordinal) else found }
    }
}
