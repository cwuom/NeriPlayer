package moe.ouom.neriplayer.data.roaming

import kotlin.math.exp
import kotlin.math.hypot
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackMood

/**
 * 漫游时可以选的心情，每一种收着几种相近的情绪；名字会存盘，不能改，界面上照这里的先后排。
 *
 * 情绪有十七种，全摆出来没法选，相近的几种听起来也分不开
 */
enum class RoamingFeeling(vararg moods: MusicMood) {
    HAPPY(MusicMood.Happy, MusicMood.Sweet),
    ENERGETIC(MusicMood.Energetic, MusicMood.Euphoric, MusicMood.Passionate, MusicMood.Confident),
    SAD(MusicMood.Sad, MusicMood.Heartbroken, MusicMood.Melancholy, MusicMood.Lonely),
    LONGING(MusicMood.Longing, MusicMood.Lonely),
    ROMANTIC(MusicMood.Romantic, MusicMood.Sweet),
    RELAXED(MusicMood.Relaxed, MusicMood.Healing),
    CALM(MusicMood.Calm, MusicMood.Dreamy),
    TENSE(MusicMood.Tense);

    private val members: Set<MusicMood> = moods.toSet()

    /** 界面上用哪种情绪的名字和颜色代表它 */
    val face: MusicMood = moods.first()

    /** 每首歌都要问，一共只有这么几种情绪，先算好 */
    private val near = FloatArray(MusicMood.entries.size) { closeness(MusicMood.entries[it]) }

    /** 一首歌有多贴近这种心情，0..1；相邻的情绪也算一点，离得远的接近 0 */
    fun affinity(mood: TrackMood): Float = mood.affinityBy(near)

    /** 这种心情在歌里占到主要位置，才收进它的歌单 */
    fun leads(mood: TrackMood): Boolean =
        mood.moods.sumOf { if (it.mood in members) it.weight.toDouble() else 0.0 } >= LEADING_SHARE

    private fun closeness(mood: MusicMood): Float {
        if (mood in members) return 1f
        return moodCloseness(members.minOf { hypot(it.valence - mood.valence, it.arousal - mood.arousal) })
    }

    private companion object {
        const val LEADING_SHARE = 0.4
    }
}

private const val NEIGHBOR_SPREAD = 0.12f

/** 各种情绪按占比加起来，[near] 照 [MusicMood] 的先后排 */
internal fun TrackMood.affinityBy(near: FloatArray): Float {
    var sum = 0f
    for (share in moods) sum += share.weight * near[share.mood.ordinal]
    return sum.coerceIn(0f, 1f)
}

/** 在情绪的明暗和激烈程度上差 [distance] 时还剩多少相近，差得越多掉得越快 */
internal fun moodCloseness(distance: Float): Float = exp(-0.5f * (distance / NEIGHBOR_SPREAD) * (distance / NEIGHBOR_SPREAD))

enum class RoamingLanguage { CHINESE, JAPANESE, KOREAN, WESTERN }

/** 想听哪一类；[key] 会存盘 */
sealed interface RoamingKind {
    val key: String

    data object Instrumental : RoamingKind {
        override val key = "instrumental"
    }

    data class Language(val language: RoamingLanguage) : RoamingKind {
        override val key get() = LANGUAGE_PREFIX + language.name
    }

    /** [name] 是平台给的曲风大类，原样保留 */
    data class Genre(val name: String) : RoamingKind {
        override val key get() = GENRE_PREFIX + name
    }

    companion object {
        private const val LANGUAGE_PREFIX = "language:"
        private const val GENRE_PREFIX = "genre:"

        /** 同时选了几种时按这个先后念出来，和先点了哪个无关 */
        val Order: Comparator<RoamingKind> = compareBy<RoamingKind> { kind ->
            when (kind) {
                Instrumental -> 0
                is Language -> 1
                is Genre -> 2
            }
        }.thenBy { it.key }

        fun of(key: String): RoamingKind? = when {
            key == Instrumental.key -> Instrumental
            key.startsWith(GENRE_PREFIX) -> key.removePrefix(GENRE_PREFIX).takeIf(String::isNotBlank)?.let(::Genre)
            else -> RoamingLanguage.entries.firstOrNull { LANGUAGE_PREFIX + it.name == key }?.let(::Language)
        }

        fun of(keys: Collection<String>): Set<RoamingKind> = keys.mapNotNullTo(LinkedHashSet()) { of(it) }
    }
}

/**
 * 一次漫游的选择；哪一项为空就是不限。
 *
 * @property kinds 符合其中任意一种就算
 * @property sources 从哪些歌单里漫游，空着是所有分析过的歌
 */
data class RoamingChoice(
    val feeling: RoamingFeeling? = null,
    val scene: RoamingScene? = null,
    val kinds: Set<RoamingKind> = emptySet(),
    val sources: Set<String> = emptySet()
)
