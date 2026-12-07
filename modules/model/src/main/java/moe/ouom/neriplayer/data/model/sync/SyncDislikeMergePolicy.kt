package moe.ouom.neriplayer.data.model.sync

/**
 * 「不喜欢」名单合并策略。
 *
 * 为什么放在 `modules/model` 而不是 `modules/sync` 的 merge 目录：
 * - 合并要用到两侧的原始条目，而本地落地时也要用同一套规则去重，
 *   两处必须完全一致，否则会出现「合并结果和落地结果对不上」
 * - 本模块不依赖网络与存储，纯数据变换，测试直接当普通 JUnit 跑
 *
 * 为什么不用「整份替换」：名单是两台设备各自增删的，整份替换会让一侧
 * 刚加的条目被另一侧的旧快照顶掉。逐条合并才能既不丢新增、又能传播删除。
 */
object SyncDislikeMergePolicy {

    /**
     * 合并两侧条目。
     *
     * 规则按优先级：
     * 1. 键为空或类型非法的条目直接丢弃，避免脏数据进本地存储
     * 2. 同一 (key, kind) 取 [SyncDislikeEntry.updatedAtMs] 较新的一方；
     *    相等时保留本地，减少一次无意义的写盘
     * 3. `suppressUsed` 取两侧较大值：跳过次数是「已经消耗掉」的事实，
     *    取小等于让用户白看一遍已经跳过的歌
     * 4. 墓碑比条目新 → 删除；条目比墓碑新 → 保留（用户重新标记过）
     *
     * 墓碑过滤必须在 [pickNewer] 之前：同一身份可能同时带回墓碑前的高
     * `suppressUsed` 旧版本和墓碑后的新版本，先取较新再裁会把旧版本的次数
     * 带进来，合并结果与本地落地对不上。
     */
    fun merge(
        local: List<SyncDislikeEntry>,
        remote: List<SyncDislikeEntry>,
        localDeletions: List<SyncDislikeDeletion>,
        remoteDeletions: List<SyncDislikeDeletion>,
    ): List<SyncDislikeEntry> {
        // 先合并墓碑再过滤条目：只裁一次墓碑，避免同一份数据被两趟处理
        val deletions = mergeDeletions(localDeletions, remoteDeletions)
        return mergeEntries(local = local, remote = remote, deletions = deletions)
    }

    /**
     * 逐条合并，并按墓碑裁剪。
     *
     * 单独暴露是因为调用方有时已持有合并后的墓碑（例如交由本地落地），
     * 再裁一次属于重复劳动；重复调用是幂等的。
     */
    fun mergeEntries(
        local: List<SyncDislikeEntry>,
        remote: List<SyncDislikeEntry>,
        deletions: List<SyncDislikeDeletion>,
    ): List<SyncDislikeEntry> {
        val deletionByKey = deletions.associateBy { it.key to it.kind }
        return (local + remote)
            .filter { entry ->
                entry.key.isNotBlank() && entry.isValidKind() &&
                    (deletionByKey[entry.key to entry.kind]?.let { entry.updatedAtMs >= it.deletedAt } ?: true)
            }
            .groupBy { it.key to it.kind }
            .map { (identity, group) -> pickNewer(group) }
    }

    /** 同一身份的两份快照取较新者；修改时间相同保留先出现的那份。 */
    private fun pickNewer(group: List<SyncDislikeEntry>): SyncDislikeEntry {
        var winner = group.first()
        for (candidate in group.drop(1)) {
            if (candidate.updatedAtMs > winner.updatedAtMs) {
                winner = candidate
            }
        }
        val maxUsed = group.maxOf { it.suppressUsed }
        // 用最大已用次数覆盖：修改时间只能决定策略字段，跳过次数是独立事实
        return if (winner.suppressUsed >= maxUsed) winner else winner.copy(suppressUsed = maxUsed)
    }

    /** 墓碑合并：同一身份取较晚的删除时刻。 */
    fun mergeDeletions(
        local: List<SyncDislikeDeletion>,
        remote: List<SyncDislikeDeletion>,
    ): List<SyncDislikeDeletion> {
        val candidates = (local + remote).filter { it.key.isNotBlank() }
        if (candidates.isEmpty()) return emptyList()
        return candidates
            .groupBy { it.key to it.kind }
            .map { (_, group) -> group.maxBy { it.deletedAt } }
    }

    /**
     * 裁剪墓碑：条目已经被重新标记（修改时间晚于删除时刻）时，墓碑已无用。
     *
     * 不裁会让墓碑随同步次数线性增长，最终撑大上传体积。
     */
    fun pruneResolvedDeletions(
        deletions: List<SyncDislikeDeletion>,
        entries: List<SyncDislikeEntry>,
    ): List<SyncDislikeDeletion> {
        if (deletions.isEmpty()) return emptyList()
        val entryByKey = entries.associateBy { it.key to it.kind }
        return deletions.filterNot { deletion ->
            val entry = entryByKey[deletion.key to deletion.kind] ?: return@filterNot false
            entry.updatedAtMs > deletion.deletedAt
        }
    }

    /** 只接受协议里声明过的类型名，其余视作脏数据。 */
    private fun SyncDislikeEntry.isValidKind(): Boolean =
        kind == DISLIKE_KIND_SONG || kind == DISLIKE_KIND_ARTIST
}

/** 供测试与调用方直接使用：带墓碑的完整合并。 */
fun mergeDislikeEntries(
    local: List<SyncDislikeEntry>,
    remote: List<SyncDislikeEntry>,
    deletions: List<SyncDislikeDeletion>,
): List<SyncDislikeEntry> = SyncDislikeMergePolicy.mergeEntries(local, remote, deletions)

/** 供测试与调用方直接使用：墓碑合并。 */
fun mergeDislikeDeletions(
    local: List<SyncDislikeDeletion>,
    remote: List<SyncDislikeDeletion>,
): List<SyncDislikeDeletion> = SyncDislikeMergePolicy.mergeDeletions(local, remote)

/** 供测试与调用方直接使用：墓碑裁剪。 */
fun pruneResolvedDislikeDeletions(
    deletions: List<SyncDislikeDeletion>,
    entries: List<SyncDislikeEntry>,
): List<SyncDislikeDeletion> = SyncDislikeMergePolicy.pruneResolvedDeletions(deletions, entries)