package moe.ouom.neriplayer.core.player.heartbeat

import moe.ouom.neriplayer.core.player.queue.heartbeat.DislikeBlockingRule
import moe.ouom.neriplayer.core.player.queue.heartbeat.DislikeRuleIndex
import moe.ouom.neriplayer.core.player.queue.heartbeat.DislikeTarget
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntryRevision
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.heartbeat.dislikeSongKeys

/** 写回这次跳过了哪些条目、放行了哪些条目，返回其中刚刚放行、要提示用户的 */
typealias DislikeOutcomeRecorder =
    suspend (rejected: Set<DislikeEntryRevision>, released: Set<DislikeEntryRevision>) -> List<DislikeEntry>

/** 名单存储条目对应的判定规则 */
internal class DislikeEntryRule(val entry: DislikeEntry) : DislikeBlockingRule {
    override val keys = if (entry.kind == DislikeKind.SONG) dislikeSongKeys(entry.key) else setOf(entry.key)
    override val target = when (entry.kind) {
        DislikeKind.SONG -> DislikeTarget.SONG
        DislikeKind.ARTIST -> DislikeTarget.ARTIST
    }
    override val artistNameKey = entry.numberedArtistNameKey
    override val suppressCount = entry.suppressCount
    override val suppressUsed = entry.suppressUsed
    override val blockUntilMs = entry.blockUntilMs
    override val permanent = entry.permanent
}

/** 永久屏蔽的排在前面：同时命中永久和按次数的条目时，不该消耗那条的次数 */
internal fun dislikeRulesOf(entries: List<DislikeEntry>): DislikeRuleIndex<DislikeEntryRule> =
    DislikeRuleIndex(entries.sortedByDescending { it.permanent }.map(::DislikeEntryRule))

/**
 * 按名单筛一批歌，心动补歌、电台补歌和队列切歌都用它
 *
 * 筛的时候只记在这里，不写盘。结果真的用上以后再调用 [accept]，作废的那一批不算跳过
 */
class DislikeScreening internal constructor(
    private val rules: () -> DislikeRuleIndex<DislikeEntryRule>,
    private val nowMs: () -> Long,
) {
    private val rejected = mutableSetOf<DislikeEntryRevision>()
    private val released = mutableMapOf<String, DislikeEntryRevision>()

    /** 有歌因为名单被拦下 */
    var filteredAny = false
        private set

    fun allows(song: SongItem): Boolean {
        val matching = rules().matching(song)
        val now = nowMs()
        val blocking = matching.firstOrNull { it.entry.isBlockingAt(now) }
        if (blocking != null) {
            filteredAny = true
            if (!blocking.permanent && blocking.suppressCount != null) rejected.add(blocking.entry.revision)
            return false
        }
        val release = matching.firstOrNull { it.entry.countExhausted && !it.entry.releaseAnnounced }
        if (release != null) released[HeartbeatSongIdentity.identityKey(song)] = release.entry.revision
        return true
    }

    /** 这次拦下的条目里，[counted] 已经有的不再算跳过，没有的记进去 */
    fun countOnce(counted: MutableSet<DislikeEntryRevision>) {
        rejected.removeAll { !counted.add(it) }
    }

    /** [songs] 是真正用上的歌，一首都没用上也要调用。返回次数刚用完、这次又放回来的歌 */
    suspend fun accept(songs: List<SongItem>, record: DislikeOutcomeRecorder): List<Pair<SongItem, DislikeEntry>> {
        val back = mutableMapOf<DislikeEntryRevision, SongItem>()
        for (song in songs) {
            val revision = released[HeartbeatSongIdentity.identityKey(song)] ?: continue
            back.putIfAbsent(revision, song)
        }
        if (rejected.isEmpty() && back.isEmpty()) return emptyList()
        return record(rejected, back.keys).mapNotNull { entry -> back[entry.revision]?.let { it to entry } }
    }
}
