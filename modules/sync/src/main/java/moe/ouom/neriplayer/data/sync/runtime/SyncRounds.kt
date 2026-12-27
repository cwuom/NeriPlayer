package moe.ouom.neriplayer.data.sync.runtime

import moe.ouom.neriplayer.data.model.sync.SyncResult

/**
 * 读取、合并、上传、写回本机走完一遍的结果。
 *
 * [published] 表示这一轮真的写进了云端；[settled] 为 false 时本机还没收到合并结果，马上再来一轮才有意义
 */
internal class SyncRound(
    val result: Result<SyncResult>,
    val published: Boolean = false,
    val settled: Boolean = true,
    val needsFollowUp: Boolean = false
) {
    val succeeded: Boolean get() = result.getOrNull()?.success == true
}

/** 接连几轮合成一次同步：已经写进云端的，不会因为补做的没成而变成失败 */
internal class SyncRounds(first: SyncRound) {
    var outcome = first
        private set
    var needsFollowUp = first.needsFollowUp
        private set
    private var published = first.published

    fun add(next: SyncRound) {
        published = published || next.published
        if (next.succeeded || !published) outcome = next
        if (next.result.isSuccess) needsFollowUp = next.needsFollowUp
    }
}
