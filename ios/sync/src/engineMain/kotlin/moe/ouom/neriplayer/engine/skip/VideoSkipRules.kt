package moe.ouom.neriplayer.engine.skip

import moe.ouom.neriplayer.data.model.bilibili.skip.BiliVideoSkipInterval
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliVideoSkipRule
import moe.ouom.neriplayer.data.model.sync.SyncBiliVideoSkipInterval
import moe.ouom.neriplayer.data.model.sync.SyncBiliVideoSkipRule
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliVideoSkipTarget
import moe.ouom.neriplayer.platform.bilibili.skip.policy.intervalsForBiliVideoSkipPlayback
import moe.ouom.neriplayer.platform.bilibili.skip.policy.normalizeBiliVideoSkipIntervals

/** 自己给视频划的跳过片段；怎么合并、放的时候用哪一条都和安卓一致 */
object VideoSkipRules {
    /** [cid] 为 0 表示不知道是第几 P，这个视频只有一条规则时才用 */
    fun ranges(rules: List<SyncBiliVideoSkipRule>, bvid: String, cid: Long): List<Pair<Long, Long>> = intervalsForBiliVideoSkipPlayback(
        rules = rules.mapNotNull { it.toRule() }, target = BiliVideoSkipTarget(bvid, cid), fallbackCid = null, fallbackBvid = bvid
    ).map { it.startMs to it.endMs }

    /** 换掉一个视频的规则；[ranges] 为空就是删掉。本来就没有又传空的，原样返回 */
    fun replace(rules: List<SyncBiliVideoSkipRule>, bvid: String, cid: Long, ranges: List<Pair<Long, Long>>, durationMs: Long, now: Long): List<SyncBiliVideoSkipRule> {
        val target = BiliVideoSkipTarget(bvid, cid).normalizedOrNull() ?: return rules
        val kept = normalizeBiliVideoSkipIntervals(ranges.map { BiliVideoSkipInterval(it.first, it.second) }, durationMs)
        val before = rules.firstOrNull { it.targetOrNull() == target }
        if (before == null && kept.isEmpty()) return rules
        return rules.filter { it.targetOrNull() != target } + SyncBiliVideoSkipRule(
            bvid = target.bvid, cid = target.cid, intervals = kept.map { SyncBiliVideoSkipInterval(it.startMs, it.endMs) },
            modifiedAt = maxOf(now, (before?.modifiedAt ?: 0L) + 1), isDeleted = kept.isEmpty()
        )
    }

    private fun SyncBiliVideoSkipRule.toRule(): BiliVideoSkipRule? =
        targetOrNull()?.let { target -> BiliVideoSkipRule(target, intervals.map { BiliVideoSkipInterval(it.startMs, it.endMs) }, modifiedAt, isDeleted) }
}
