package moe.ouom.neriplayer.data.model.sync

const val DISLIKE_MAX_SONG_ENTRIES = 1_000
const val DISLIKE_MAX_ARTIST_ENTRIES = 200
const val DISLIKE_MAX_DELETIONS = 2_000

object SyncDislikeMergePolicy {
    fun mergeSections(
        localEntries: List<SyncDislikeEntry>,
        remoteEntries: List<SyncDislikeEntry>,
        localDeletions: List<SyncDislikeDeletion>,
        remoteDeletions: List<SyncDislikeDeletion>,
    ): SyncDislikeSections {
        val deletions = reconcileDeletions(localDeletions + remoteDeletions)
        val inputEntries = localEntries + remoteEntries
        val merged = inputEntries
            .filter { entry ->
                isValidDislikeIdentity(entry.key, entry.kind) &&
                    deletions[entry.key to entry.kind]?.let { entry.revisionTime >= it.deletedAt } != false
            }
            .groupBy { it.key to it.kind }
            .values.map(::mergeRevisions)
        val (entries, evicted) = partitionDislikeEntries(
            merged,
            SyncDislikeEntry::kind,
            SyncDislikeEntry::createdAtMs,
            SyncDislikeEntry::key,
        )
        val allDeletions = deletions.values + evicted.map { it.evictionDeletion() }
        val deletedKeys = allDeletions.mapTo(HashSet()) { it.key to it.kind }
        val inputKeys = inputEntries.mapTo(HashSet()) { it.key to it.kind }
        val relevantKeys = deletedKeys.intersect(inputKeys)
        // 本地应用会用合并结果再次合并当前存储，容量不足时优先保护本地条目的删除
        val priorityKeys = if (relevantKeys.size <= DISLIKE_MAX_DELETIONS) relevantKeys
        else localEntries.mapTo(HashSet()) { it.key to it.kind }
        val boundedDeletions = pruneDislikeDeletions(allDeletions, entries, priorityKeys)
        return SyncDislikeSections(entries, boundedDeletions)
    }

    private val revisionOrder = compareBy<SyncDislikeEntry>(
        { it.revisionTime },
        { it.createdAtMs },
        { it.permanent },
        { it.blockUntilMs ?: -1L },
        { it.suppressCount ?: -1 },
    )
        // 缺失值和显式写入的兜底值相同时仍需确定顺序
        .thenBy { it.blockUntilMs }
        .thenBy { it.suppressCount }
        .thenBy { it.updatedAtMs }

    private fun mergeRevisions(group: List<SyncDislikeEntry>): SyncDislikeEntry {
        val winner = group.maxWith(revisionOrder)
        val sameRevision = group.filter { it.revisionTime == winner.revisionTime }
        val samePolicy = sameRevision.filter {
            it.permanent == winner.permanent &&
                it.suppressCount == winner.suppressCount &&
                it.blockUntilMs == winner.blockUntilMs
        }
        return winner.copy(
            suppressUsed = samePolicy.maxOf { it.suppressUsed },
            title = sameRevision.mapNotNull { it.title }.maxOrNull(),
            subtitle = sameRevision.mapNotNull { it.subtitle }.maxOrNull(),
        )
    }
}

fun isValidDislikeIdentity(key: String?, kind: String?): Boolean =
    !key.isNullOrBlank() && (kind == DISLIKE_KIND_SONG || kind == DISLIKE_KIND_ARTIST)

/** 按类型与标记时间排序，同时返回保留条目和需要记录墓碑的条目 */
fun <T> partitionDislikeEntries(
    entries: Iterable<T>,
    kind: (T) -> String,
    createdAtMs: (T) -> Long,
    key: (T) -> String,
): Pair<List<T>, List<T>> {
    val retained = mutableListOf<T>()
    val evicted = mutableListOf<T>()
    val sorted = entries.sortedWith(compareBy(kind, createdAtMs, key))
    for ((entryKind, items) in sorted.groupBy(kind)) {
        val capacity = if (entryKind == DISLIKE_KIND_ARTIST) DISLIKE_MAX_ARTIST_ENTRIES else DISLIKE_MAX_SONG_ENTRIES
        val dropped = (items.size - capacity).coerceAtLeast(0)
        evicted += items.take(dropped)
        retained += items.drop(dropped)
    }
    return retained to evicted
}

fun SyncDislikeEntry.evictionDeletion(): SyncDislikeDeletion =
    SyncDislikeDeletion(key, kind, revisionTime.coerceAtMost(Long.MAX_VALUE - 1L) + 1L)

private val SyncDislikeEntry.revisionTime get() = updatedAtMs.takeIf { it > 0L } ?: createdAtMs

fun pruneDislikeDeletions(
    deletions: List<SyncDislikeDeletion>,
    entries: List<SyncDislikeEntry>,
    priorityKeys: Set<Pair<String, String>> = emptySet(),
): List<SyncDislikeDeletion> {
    val latestRevisionByIdentity = entries.groupingBy { it.key to it.kind }
        .fold(Long.MIN_VALUE) { latest, entry -> maxOf(latest, entry.revisionTime) }
    return reconcileDeletions(deletions).values
        .filterNot { deletion ->
            latestRevisionByIdentity[deletion.key to deletion.kind]?.let { it > deletion.deletedAt } == true
        }
        .sortedWith(compareByDescending<SyncDislikeDeletion> { it.key to it.kind in priorityKeys }
            .thenByDescending { it.deletedAt }.thenBy { it.key }.thenBy { it.kind })
        .take(DISLIKE_MAX_DELETIONS)
        .sortedWith(compareBy({ it.kind }, { it.key }))
}

private fun reconcileDeletions(deletions: List<SyncDislikeDeletion>): Map<Pair<String, String>, SyncDislikeDeletion> =
    deletions.filter { isValidDislikeIdentity(it.key, it.kind) }
        .groupBy { it.key to it.kind }
        .mapValues { (_, group) -> group.maxBy { it.deletedAt } }
