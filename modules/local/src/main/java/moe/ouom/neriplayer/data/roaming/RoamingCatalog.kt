package moe.ouom.neriplayer.data.roaming

import kotlin.math.ceil
import kotlin.math.ln
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import moe.ouom.neriplayer.data.model.insight.TrackMood

/** 按一种心情、一个场景或一类歌自动凑成的歌单，[choice] 只限了其中一项 */
class RoamingMix<out Song>(val choice: RoamingChoice, internal val tracks: List<RoamingTrack<Song>>) {
    val size: Int get() = tracks.size

    /** 打开了才要歌的列表，其余时候只用数目 */
    val songs: List<Song> get() = tracks.map { it.song }
}

/** 读一遍曲库花了 [spent]，预处理期间又一直有新结果时，歇多久再读。这样最多占一个核的百分之几 */
fun roamingRest(spent: Duration): Duration = maxOf(1.seconds, spent * REST_RATIO)

private const val REST_RATIO = 25

/**
 * 漫游范围里的歌，分成分析过和没分析过的。
 *
 * 歌单都是从分析结果现算的，不存盘；分析到新的歌，歌单里就有了。[coverUrl] 取一首歌的封面
 */
class RoamingCatalog<Song>(val tracks: List<RoamingTrack<Song>>, val unanalyzed: List<Song>, private val coverUrl: (Song) -> String?) {
    val total: Int get() = tracks.size + unanalyzed.size

    /** 分析过多少首才能漫游。歌单本身不大时按比例算，总有几首取不到音频 */
    val required: Int get() = ceil(total * SMALL_SOURCE_SHARE).toInt().coerceIn(MIN_TRACKS, FULL_TRACKS)
    val ready: Boolean get() = tracks.size >= required

    /** 全分析完也不够，只能多选几个歌单 */
    val tooSmall: Boolean get() = total < MIN_TRACKS

    /** 凑得成歌单的才列出来让人选，曲风只留最多的几种 */
    val kinds: List<RoamingKind> by lazy {
        val fixed = listOf<RoamingKind>(RoamingKind.Instrumental) + RoamingLanguage.entries.map(RoamingKind::Language)
        val genres = tracks.flatMap { it.genres }.groupingBy { it }.eachCount().entries
            .filter { it.value >= MIN_MIX }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { RoamingKind.Genre(it.key) }
            .take(MAX_GENRES)
        fixed.filter { kind -> tracks.count { it.isOf(kind) } >= MIN_MIX } + genres
    }

    /** 歌多的在前；一样多时照心情、场景、类型的先后 */
    val mixes: List<RoamingMix<Song>> get() = allMixes.value

    private val allMixes = lazy {
        val feelings = RoamingFeeling.entries.map { RoamingChoice(feeling = it) }
        val scenes = RoamingScene.entries.map { RoamingChoice(scene = it) }
        (feelings + scenes + kinds.map { RoamingChoice(kinds = setOf(it)) }).map(::select).filter { it.size >= MIN_MIX }.sortedByDescending { it.size }
    }

    /** 每个自动歌单的封面。尽量用前面的歌单没用过的，不然好几个歌单长得一样 */
    private val covers: Map<RoamingChoice, String> by lazy {
        val used = HashSet<String>()
        buildMap {
            for (mix in mixes) {
                val candidates = mix.tracks.asSequence().mapNotNull { track -> coverUrl(track.song)?.takeIf(String::isNotBlank) }
                val cover = candidates.firstOrNull { it !in used } ?: candidates.firstOrNull() ?: continue
                used += cover
                put(mix.choice, cover)
            }
        }
    }

    fun coverOf(choice: RoamingChoice): String? = covers[choice.copy(sources = emptySet())]

    /** 歌单和封面都要把所有歌过几遍，先在后台算好，界面上直接用 */
    fun prepare() {
        if (ready) {
            val _ = covers
        }
    }

    /** 只认归类时沿用下来的：记录库改的是别的东西时，歌单不用重算，界面也不用重画 */
    fun hasSameSongs(other: RoamingCatalog<Song>): Boolean = tracks == other.tracks && unanalyzed == other.unanalyzed

    /** 一个自动歌单，或者照 [choice] 现凑一个。最贴近的排在前面 */
    fun mix(choice: RoamingChoice): RoamingMix<Song> {
        // 只要一个时不为它把所有歌单都算出来
        val ready = if (allMixes.isInitialized()) mixes.firstOrNull { it.choice == choice.copy(sources = emptySet()) } else null
        return ready ?: select(choice)
    }

    private fun select(choice: RoamingChoice): RoamingMix<Song> {
        val kept = tracks.filter { track ->
            choice.feeling?.leads(track.mood) != false && track.isOfAny(choice.kinds) && choice.sceneFit(track) >= LEADING_SCENE
        }
        // 只限了类型时都一样贴近，不用排
        if (choice.feeling == null && choice.scene == null) return RoamingMix(choice, kept)
        return RoamingMix(choice, kept.map { it to weightOf(it, choice) }.sortedByDescending { it.second }.map { it.first })
    }

    /** 把 [chosen] 这几个自动歌单合成一份，几个歌单里都有的歌只留一次 */
    fun songsIn(chosen: Set<RoamingChoice>): List<Song> = mixes.asSequence().filter { it.choice in chosen }
        // 同一首歌在各个歌单里是同一个对象，不用比编号
        .flatMap { it.tracks }.toCollection(LinkedHashSet()).map { it.song }

    fun countOf(choice: RoamingChoice): Int = tracks.count { it.isOfAny(choice.kinds) && weightOf(it, choice) > 0 }

    /** 每次的顺序都不一样；越贴近选的心情和场景，越可能排在前面 */
    fun shuffled(choice: RoamingChoice, random: Random = Random.Default): List<Song> = weighted(choice)
        .map { (track, weight) -> track.song to ln(random.nextDouble().coerceAtLeast(Double.MIN_VALUE)) / weight }
        .sortedByDescending { it.second }
        .map { it.first }

    private fun weighted(choice: RoamingChoice): List<Pair<RoamingTrack<Song>, Double>> =
        tracks.filter { it.isOfAny(choice.kinds) }.map { it to weightOf(it, choice) }.filter { it.second > 0 }

    /** 心情和场景有一项离得太远就不要，0 表示不要 */
    private fun weightOf(track: RoamingTrack<Song>, choice: RoamingChoice): Double {
        val affinity = choice.feeling?.affinity(track.mood) ?: 1f
        if (affinity < MIN_AFFINITY) return 0.0
        val fit = choice.sceneFit(track)
        if (fit < MIN_AFFINITY) return 0.0
        val both = (affinity * fit).toDouble()
        return both * both
    }

    private fun RoamingChoice.sceneFit(track: RoamingTrack<Song>): Float = scene?.fit(track, moodChosen = feeling != null) ?: 1f

    companion object {
        /** 约两小时不重样，八种心情里常见的几种也凑得出歌 */
        const val FULL_TRACKS = 30
        const val MIN_TRACKS = 10

        /** 少于这么多首不单独成一个歌单 */
        const val MIN_MIX = 8
        private const val MAX_GENRES = 8
        private const val SMALL_SOURCE_SHARE = 0.8
        private const val MIN_AFFINITY = 0.3f

        /** 场景是推出来的，合适一半以上才收进它的歌单 */
        private const val LEADING_SCENE = 0.5f

        /** 按能不能认出情绪或曲风分成两堆；编号相同的只留先出现的。[known] 里归过类又没变的直接拿来用 */
        fun <Song> from(
            songs: Sequence<Pair<String, Song>>, moods: Map<String, TrackMood>, words: (Song) -> RoamingWords, coverUrl: (Song) -> String?,
            known: RoamingCatalog<Song>? = null
        ): RoamingCatalog<Song> {
            val classified = known?.tracks?.associateBy { it.key }.orEmpty()
            val seen = HashSet<String>()
            val tracks = ArrayList<RoamingTrack<Song>>()
            val unanalyzed = ArrayList<Song>()
            for ((key, song) in songs) {
                if (!seen.add(key)) continue
                val mood = moods[key]?.takeIf(TrackMood::isConclusive)
                if (mood == null) {
                    unanalyzed += song
                } else {
                    val text = words(song)
                    tracks += classified[key]?.takeIf { it.isSame(song, mood, text) } ?: RoamingTrack.of(key, song, mood, text)
                }
            }
            return RoamingCatalog(tracks, unanalyzed, coverUrl)
        }
    }
}
