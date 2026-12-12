package moe.ouom.neriplayer.data.sync.change

import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncDislikeDeletion
import moe.ouom.neriplayer.data.model.sync.SyncDislikeEntry

/**
 * B1：「不喜欢」名单的变化检测。
 *
 * 与其余 section 一样只做逐字段比较，不判断语义合并是否「应该」产生变化：
 * 上传侧依赖本检测决定要不要写远端，漏检会导致合并结果永远推不上去。
 */
internal object SyncDislikeChangeDetector {
    fun changed(remote: SyncData, merged: SyncData): Boolean =
        SyncCollectionComparison.keyedChanged(
            remote.dislikeEntries, merged.dislikeEntries,
            key = { it.key to it.kind },
            same = ::sameEntry,
        ) || SyncCollectionComparison.keyedChanged(
            remote.dislikeDeletions, merged.dislikeDeletions,
            key = { it.key to it.kind },
            same = ::sameDeletion,
        )

    /**
     * 逐字段比较两条条目。
     *
     * 直接委托给 data class 的 `equals`：`SyncDislikeEntry` 是
     * `@Serializable data class`，全字段比较与手写逐字段比较语义一致
     * （还多比较被外层 key 匹配忽略的 `key`/`kind`，只会更严格，不会漏判）。
     *
     * 为什么不写成一条 6 个 `&&` 的表达式：CRAP 门禁按方法复杂度计分
     * （`C²×(1−cov)³+C`），6 个 `&&` 会把复杂度推到 7，实测 CRAP 24.86
     * 超过阈值 9；改成 `equals` 后复杂度为 1，也不会随覆盖率波动越线。
     */
    private fun sameEntry(a: SyncDislikeEntry, b: SyncDislikeEntry): Boolean = a == b

    private fun sameDeletion(a: SyncDislikeDeletion, b: SyncDislikeDeletion): Boolean =
        a.deletedAt == b.deletedAt
}
