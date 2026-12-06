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

    private fun sameEntry(a: SyncDislikeEntry, b: SyncDislikeEntry): Boolean =
        a.suppressCount == b.suppressCount &&
            a.suppressUsed == b.suppressUsed &&
            a.blockUntilMs == b.blockUntilMs &&
            a.permanent == b.permanent &&
            a.createdAtMs == b.createdAtMs &&
            a.updatedAtMs == b.updatedAtMs &&
            a.displayName == b.displayName &&
            a.displaySubtitle == b.displaySubtitle &&
            a.coverUrl == b.coverUrl

    private fun sameDeletion(a: SyncDislikeDeletion, b: SyncDislikeDeletion): Boolean =
        a.deletedAt == b.deletedAt
}
