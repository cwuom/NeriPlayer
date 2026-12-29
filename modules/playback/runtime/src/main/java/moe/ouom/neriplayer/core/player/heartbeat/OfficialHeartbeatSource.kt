package moe.ouom.neriplayer.core.player.heartbeat

import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.queue.heartbeat.DislikeRuleIndex
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatBatchSelection
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatNextTrackSelector
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.data.heartbeat.DislikedSongRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.platform.netease.playmode.NeteasePlaymodeIntelligenceRepository

/** 保留官方推荐顺序，并按本地不喜欢名单过滤候选 */
class OfficialHeartbeatSource(
    private val repository: NeteasePlaymodeIntelligenceRepository,
    private val dislikedSongRepository: DislikedSongRepository? = null,
    private val onSuppressReleased: (song: SongItem, entry: DislikeEntry) -> Unit = { _, _ -> },
) : HeartbeatNextTrackSelector {
    private val pendingLock = Any()
    private var pendingBatch: PendingBatch? = null

    private class PendingBatch(val anchor: String, val screening: DislikeScreening)

    override suspend fun selectNext(currentSong: SongItem, currentQueue: List<SongItem>): SongItem? {
        if (!repository.isLoggedIn()) return null
        val rules = readRules()
        repeat(MAX_DISLIKE_RETRIES + 1) { attempt ->
            val song = fetchOnce(currentSong, bypassCache = attempt > 0) ?: return null
            if (rules.blocking(song, System.currentTimeMillis()) == null) return song
        }
        return null
    }

    override suspend fun selectBatch(
        currentSong: SongItem,
        currentQueue: List<SongItem>,
        limit: Int,
    ): HeartbeatBatchSelection {
        val rules = readRules()
        val now = System.currentTimeMillis()
        val screening = DislikeScreening({ rules }, { now })
        val pending = PendingBatch(HeartbeatSongIdentity.identityKey(currentSong), screening)
        val batch = if (repository.isLoggedIn()) loadBatch(currentSong, currentQueue, limit, pending)
        else HeartbeatBatchSelection(emptyList())
        synchronized(pendingLock) { pendingBatch = pending }
        return batch
    }

    override suspend fun onBatchAccepted(currentSong: SongItem, accepted: List<SongItem>) {
        val anchor = HeartbeatSongIdentity.identityKey(currentSong)
        val pending = synchronized(pendingLock) {
            val outcome = pendingBatch?.takeIf { it.anchor == anchor } ?: return
            pendingBatch = null
            outcome
        }
        val local = dislikedSongRepository ?: return
        pending.screening.accept(accepted) { rejected, released ->
            local.recordBatchOutcome(rejected, released, System.currentTimeMillis())
        }.forEach { (song, entry) -> onSuppressReleased(song, entry) }
    }

    private suspend fun loadBatch(
        seedSong: SongItem,
        currentQueue: List<SongItem>,
        limit: Int,
        pending: PendingBatch,
    ): HeartbeatBatchSelection {
        val queueKeys = currentQueue.mapTo(HashSet(), HeartbeatSongIdentity::identityKey)
        queueKeys.add(pending.anchor)
        return try {
            val songs = repository.fetchSongBatch(seedSong.id, limit) { candidate ->
                val key = HeartbeatSongIdentity.identityKey(candidate)
                key !in queueKeys && pending.screening.allows(candidate)
            }
            HeartbeatBatchSelection(songs, filteredByDislikes = songs.isEmpty() && pending.screening.filteredAny)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            NPLogger.w(LOG_TAG, "拉取心动推荐失败: seedSongId=${seedSong.id}, limit=$limit", error)
            HeartbeatBatchSelection(emptyList())
        }
    }

    private suspend fun fetchOnce(currentSong: SongItem, bypassCache: Boolean): SongItem? = try {
        repository.fetchNextSong(currentSong.id, bypassCache)
    } catch (error: Throwable) {
        if (error is CancellationException) throw error
        NPLogger.w(LOG_TAG, "拉取下一首心动推荐失败: currentSongId=${currentSong.id}, bypassCache=$bypassCache", error)
        null
    }

    private suspend fun readRules(): DislikeRuleIndex<DislikeEntryRule> {
        val local = dislikedSongRepository ?: return dislikeRulesOf(emptyList())
        val entries = runCatching { local.snapshotEntries() }.getOrElse { error ->
            if (error is CancellationException) throw error
            NPLogger.w(LOG_TAG, "读取不感兴趣列表失败，本次推荐不过滤", error)
            emptyList()
        }
        return dislikeRulesOf(entries)
    }

    companion object {
        private const val LOG_TAG = "NERI-Heartbeat"
        private const val MAX_DISLIKE_RETRIES = 2
    }
}
