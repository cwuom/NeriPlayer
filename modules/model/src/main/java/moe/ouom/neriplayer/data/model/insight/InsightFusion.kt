package moe.ouom.neriplayer.data.model.insight

import kotlin.math.abs
import kotlin.math.hypot

/**
 * 把平台标注与本地分析合成一份结论。
 *
 * 平台标注有两种：精确到毫秒的听感标注可信；起止都落在整半秒上的是粗略估计，
 * 需要本地分析印证。对照过的 95 首歌里，前者只有 2% 标在歌曲的前 15%，后者占了一半以上，
 * 标中的其实是前奏或主歌。情绪以平台为主，本地补充相近的几种。
 */
object InsightFusion {
    private const val MAX_MARKS = 5
    private const val COARSE_STEP_MS = 500L
    private const val SAME_START_MS = 3_000L
    private const val SAME_SPAN_OVERLAP = 0.3f
    private const val COLLIDING_SHARE = 0.15f
    private const val EARLIEST_CLIMAX = 0.15f
    private const val CONFIRMING_STRENGTH = 0.5f

    private const val MAX_MOODS = 4
    private const val LOCAL_MOOD_SHARE = 0.35f
    private const val CONFLICT_DISTANCE = 0.5f

    /**
     * [preferred] 为本地时不掺入平台标注，本地没有结论才用它；这时粗略标注无从印证，只作待定。
     *
     * [trackMs] 是歌曲时长，用来判断粗略标注是否过于靠前，未知时不作判断。
     */
    fun chorus(candidates: List<TrackChorus>, preferred: InsightSource, trackMs: Long? = null): TrackChorus? {
        val platform = candidates.firstOrNull { it.source == InsightSource.Netease }
        val local = candidates.firstOrNull { it.source == InsightSource.Local }
        if (platform == null) return local
        if (local == null) return platform.copy(tentative = platform.main.isCoarse())
        if (preferred == InsightSource.Local) return local
        val twin = local.marks().maxBy { it.overlap(platform.main) }.takeIf { it.isSamePassAs(platform.main) }
        val main = when {
            !platform.main.isCoarse() -> platform.main.copy(peakMs = twin?.peakMs?.takeIf(platform.main::contains))
            platform.main.startMs < (trackMs ?: 0L) * EARLIEST_CLIMAX -> local.main
            else -> twin?.takeIf { it.confidence >= local.main.confidence * CONFIRMING_STRENGTH } ?: local.main
        }
        val marked = arrayListOf(main)
        for (span in platform.others + local.marks() + platform.main) {
            if (marked.size < MAX_MARKS && marked.none { it.collidesWith(span) }) marked += span
        }
        return TrackChorus(
            main = main,
            others = marked.drop(1).sortedBy(ChorusSpan::startMs),
            source = InsightSource.Netease,
            supplement = InsightSource.Local
        )
    }

    /** 情绪、标签与速度各自取有值的来源；两边都有情绪时按权重合并。 */
    fun mood(candidates: List<TrackMood>, preferred: InsightSource): TrackMood? {
        val ordered = candidates.sortedByDescending { it.source == preferred }
        val origin = ordered.firstOrNull { it.moods.isNotEmpty() }
        val tags = ordered.firstNotNullOfOrNull { mood -> mood.tags.ifEmpty { null } }.orEmpty()
        val bpm = ordered.firstNotNullOfOrNull(TrackMood::bpm)
        val source = (origin ?: ordered.firstOrNull { it.tags.isNotEmpty() || it.bpm != null })?.source ?: return null
        val local = ordered.firstOrNull { it.source == InsightSource.Local }?.moods.orEmpty()
        val original = origin?.moods.orEmpty()
        val added = if (source == InsightSource.Netease) local.filter { it.weight > 0f && it.agreesWith(original) } else emptyList()
        val moods = if (added.isEmpty()) original else blend(original, added)
        val supplemented = added.any { share -> moods.any { it.mood == share.mood } }
        return TrackMood(
            moods = moods,
            tags = tags,
            bpm = bpm,
            source = source,
            supplement = InsightSource.Local.takeIf { supplemented }
        )
    }

    private fun blend(platform: List<MoodShare>, local: List<MoodShare>): List<MoodShare> {
        val weights = LinkedHashMap<MusicMood, Float>()
        fun add(shares: List<MoodShare>, portion: Float) {
            val total = shares.sumOf { it.weight.toDouble() }.toFloat()
            for (share in shares) weights.merge(share.mood, share.weight / total * portion, Float::plus)
        }
        // 冲突项被过滤后，把它们的份额还给平台，避免把仅剩的微弱线索放大成主情绪
        val localShare = LOCAL_MOOD_SHARE * local.sumOf { it.weight.toDouble() }.toFloat().coerceAtMost(1f)
        add(platform, 1f - localShare)
        add(local, localShare)
        val kept = weights.entries.sortedByDescending { it.value }.take(MAX_MOODS)
        val total = kept.sumOf { it.value.toDouble() }.toFloat()
        return kept.map { (mood, weight) -> MoodShare(mood, weight / total) }
    }

    /** 伤感的歌不会同时亢奋；离平台给出的每一种情绪都很远，说明本地这次听错了。 */
    private fun MoodShare.agreesWith(known: List<MoodShare>): Boolean = known.any {
        hypot(it.mood.valence - mood.valence, it.mood.arousal - mood.arousal) <= CONFLICT_DISTANCE
    }

    private fun TrackChorus.marks(): List<ChorusSpan> = listOf(main) + others

    private fun ChorusSpan.isCoarse(): Boolean = startMs % COARSE_STEP_MS == 0L && endMs % COARSE_STEP_MS == 0L

    private fun ChorusSpan.shared(other: ChorusSpan): Long =
        (minOf(endMs, other.endMs) - maxOf(startMs, other.startMs)).coerceAtLeast(0L)

    /** 交并比 */
    private fun ChorusSpan.overlap(other: ChorusSpan): Float {
        val shared = shared(other)
        return shared.toFloat() / (durationMs + other.durationMs - shared).coerceAtLeast(1L)
    }

    private fun ChorusSpan.isSamePassAs(other: ChorusSpan): Boolean =
        abs(startMs - other.startMs) <= SAME_START_MS || overlap(other) >= SAME_SPAN_OVERLAP

    private fun ChorusSpan.collidesWith(other: ChorusSpan): Boolean =
        shared(other) > minOf(durationMs, other.durationMs) * COLLIDING_SHARE
}
