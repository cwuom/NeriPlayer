package moe.ouom.neriplayer.data.sync.merge.stats

import moe.ouom.neriplayer.data.model.sync.SyncTrackMood

/** 各设备认出来的情绪怎样合到一起。 */
object SyncTrackMoodPolicy {
    // 两台设备各自分析会有细微出入，取谁都行，但每台设备必须取到同一个，否则会反复互相改写
    private val preference = compareBy(SyncTrackMood::revision, SyncTrackMood::moods, SyncTrackMood::tags)
        .thenBy { it.bpm }
        .thenBy { it.subject }

    /** 去掉空结论，每个来源只留一条，按来源排好。 */
    fun normalize(moods: List<SyncTrackMood?>?): List<SyncTrackMood> {
        val answered = moods.orEmpty().filterNotNull().map(::tidied).filter(::isAnswered)
        if (answered.size < 2) return answered
        return answered.groupBy(SyncTrackMood::source).values.map { it.maxWith(preference) }.sortedBy(SyncTrackMood::source)
    }

    fun merge(left: List<SyncTrackMood>, right: List<SyncTrackMood>): List<SyncTrackMood> =
        if (left.isEmpty() && right.isEmpty()) emptyList() else normalize(left + right)

    /**
     * [offered] 里这台设备应该记下来的部分。
     *
     * 自己换过匹配的歌保留自己的结论；更新版本才会产出的结论先不动，留给升级后的版本处理。
     */
    fun lessons(known: List<SyncTrackMood>, offered: List<SyncTrackMood>): List<SyncTrackMood> {
        if (known == offered) return emptyList()
        val own = known.associateBy(SyncTrackMood::source)
        return normalize(offered).filter { it.isUnderstood && improves(own[it.source], it) }
    }

    /** 问过但什么都没有的不算结论。只有节拍也算有 */
    fun isAnswered(mood: SyncTrackMood): Boolean =
        mood.source.isNotBlank() && (mood.moods.isNotBlank() || mood.tags.isNotBlank() || (mood.bpm ?: 0) > 0)

    // “没有”只留一种写法，否则内容相同的两条会被当成不同
    private fun tidied(mood: SyncTrackMood): SyncTrackMood {
        val bpm = mood.bpm?.takeIf { it > 0 }
        val subject = mood.subject?.takeIf(String::isNotBlank)
        return if (bpm == mood.bpm && subject == mood.subject) mood else mood.copy(bpm = bpm, subject = subject)
    }

    private fun improves(own: SyncTrackMood?, offered: SyncTrackMood): Boolean =
        own == null || own.subject == offered.subject && preference.compare(offered, own) > 0
}
