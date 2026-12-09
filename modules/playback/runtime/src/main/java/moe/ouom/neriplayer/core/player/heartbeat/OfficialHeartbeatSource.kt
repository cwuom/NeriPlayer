package moe.ouom.neriplayer.core.player.heartbeat

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.queue.heartbeat.DislikeBlockingRule
import moe.ouom.neriplayer.core.player.queue.heartbeat.DislikeTarget
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatNextTrackSelector
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.core.player.queue.heartbeat.effectiveSuppressCount
import moe.ouom.neriplayer.core.player.queue.heartbeat.matchBlockingEntry
import moe.ouom.neriplayer.data.heartbeat.DislikedSongRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.platform.netease.playmode.NeteasePlaymodeIntelligenceRepository

/**
 * 心动模式「下一首」的**官方接口**实现。
 *
 * 分层约束（任务书 §3.2）：
 * - 本类在 `playback/runtime`，负责把 `logic` 层的 [HeartbeatNextTrackSelector] 契约
 *   适配到 `platform` 层的 [NeteasePlaymodeIntelligenceRepository]；
 * - `playback/logic` 不认识 [NeteasePlaymodeIntelligenceRepository]，只认识上面的接口，
 *   因此由本类在边界处做转换，域依赖方向保持为 `runtime → platform`，不会反向。
 *
 * 合规红线（任务书 §1.3 / §3.3）：
 * - 官方返回的歌曲**原样透传**，本类绝不做二次排序、二次过滤；
 * - `NeteasePlaymodeIntelligenceRepository` 已保证任何失败都返回 null（不抛异常），
 *   这里再兜一层 catch，防止实现被替换后违约把播放链路打断。
 *
 * 「不喜欢」名单的处理（用户显式授权，见交付方案）：
 * - 这是对「官方结果不得二次过滤」的**唯一例外**，且性质不同：不是客户端对推荐算法
 *   做加权/重排，而是用户已经明确说过「不要这首」；
 * - 永久拉黑命中即放弃本次候选，不再重试放行；
 * - 抑制策略按条目自身的次数重试，用尽后放行并把该条目的使用次数加一，
 *   与详情面板里「二者命中一个即取消拉黑」的口径一致；
 * - 抑制次数用尽的最后一次放行会通过 [onSuppressExhausted] 通知外部；
 *   回调只观察，不参与选歌，也不改变放行结果；
 * - 名单读取失败按「没有标记」处理：本地数据问题不该影响官方推荐。
 */
class OfficialHeartbeatSource(
    private val repository: NeteasePlaymodeIntelligenceRepository,
    private val dislikedSongRepository: DislikedSongRepository? = null,
    private val onSuppressExhausted: (SongItem) -> Unit = {},
) : HeartbeatNextTrackSelector {

    override suspend fun selectNext(
        currentSong: SongItem,
        currentQueue: List<SongItem>,
    ): SongItem? {
        if (!repository.isLoggedIn()) return null
        // A2：effectiveSuppressCount 从仓库的全局默认值取，null 条目一律按它判定
        val defaultSuppressCount = readDefaultSuppressCount()
        val rules = readDislikeEntries().toBlockingRules()
        var attempt = 0
        while (true) {
            // 第一次走缓存；重试必须绕过缓存，否则拿到的还是刚才那首被标记的歌
            val song = fetchOnce(currentSong, bypassCache = attempt > 0) ?: return null
            val blocked = matchBlockingEntry(rules, song, System.currentTimeMillis(), defaultSuppressCount)
                ?: return song
            if (blocked.permanent) {
                NPLogger.d(TAG, "官方候选命中永久拉黑，跳过: ${song.name}/${song.id}")
                return null
            }
            // 纯日期条目不能被「重试用尽」放行：它不以抑制次数生效，
            // 放行等于让日期拉黑失效，而 isBlockingAt 对纯日期条目不看 suppressUsed，
            // 同一首歌会每次都被拦、每次都被放，日期策略形同虚设。
            if (blocked.isDateOnlyPolicy) {
                NPLogger.d(TAG, "官方候选命中纯日期拉黑且仍在生效，跳过: ${song.name}/${song.id}")
                return null
            }
            val retryLimit = blocked.effectiveSuppressCount(defaultSuppressCount)
                ?: DEFAULT_RETRY_FALLBACK
            if (attempt >= retryLimit) {
                // 抑制策略用尽：放行，并记录一次使用，避免无限重试拖慢切歌
                NPLogger.d(
                    TAG,
                    "官方候选命中「不喜欢」名单且抑制次数已用尽，放行: ${song.name}/${song.id}",
                )
                val reachesLimit = shouldNotifySuppressExhausted(blocked, retryLimit)
                recordSuppressUsed(blocked)
                if (reachesLimit) {
                    onSuppressExhausted(song)
                }
                return song
            }
            attempt++
            NPLogger.d(
                TAG,
                "官方候选命中「不喜欢」名单，重新请求($attempt/$retryLimit): ${song.name}/${song.id}",
            )
        }
    }

    /**
     * 一次取一批官方推荐。官方顺序原样保留，只去掉已在队列里的歌和命中拦截策略的歌，
     * 与单首时「命中名单就重新请求」是同一个口径，只是批量时直接略过不必重试。
     */
    override suspend fun selectBatch(
        currentSong: SongItem,
        currentQueue: List<SongItem>,
        limit: Int,
    ): List<SongItem> {
        if (!repository.isLoggedIn()) return emptyList()
        val entries = readDislikeEntries()
        val rules = entries.toBlockingRules()
        val defaultSuppressCount = readDefaultSuppressCount()
        val nowMs = System.currentTimeMillis()
        val blockedKeys = currentQueue.mapTo(HashSet()) { HeartbeatSongIdentity.identityKey(it) }
        blockedKeys.add(HeartbeatSongIdentity.identityKey(currentSong))
        // B3：批量 predicate 是同步 lambda，不能逐条 suspend 写盘。
        // 先收集被拒绝的 count-limited 命中条目，取完批次后一次性累加。
        // 纯日期条目不计入：它不消费抑制次数，累加只会让统计失真。
        val rejected = HashSet<Pair<String, DislikeKind>>()
        val result = try {
            repository.fetchSongBatch(currentSong.id, limit) { candidate ->
                val identityKey = HeartbeatSongIdentity.identityKey(candidate)
                if (identityKey in blockedKeys) return@fetchSongBatch false
                val blocked = matchBlockingEntry(rules, candidate, nowMs, defaultSuppressCount)
                if (blocked != null && !blocked.permanent && !blocked.isDateOnlyPolicy) {
                    // 判定输入是 BlockingRule，写回仓库需要原始条目：按 key 与类型找回
                    val kind = when (blocked.target) {
                        DislikeTarget.SONG -> DislikeKind.SONG
                        DislikeTarget.ARTIST -> DislikeKind.ARTIST
                    }
                    rejected.add(blocked.key to kind)
                }
                blocked == null
            }
        } catch (error: Throwable) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            emptyList()
        }
        recordSuppressUsedBatch(rejected)
        return result
    }

    /** 单次官方请求，失败一律折算成 null（不打断播放链路）。 */
    private suspend fun fetchOnce(currentSong: SongItem, bypassCache: Boolean): SongItem? = try {
        repository.fetchNextSong(currentSong.id, bypassCache)
    } catch (error: Throwable) {
        // 取消必须继续向上传播，否则旧请求会在切歌后污染新歌状态
        if (error is kotlinx.coroutines.CancellationException) throw error
        null
    }

    /**
     * 读一次名单快照，整个选歌过程复用，避免重试时反复读盘。
     *
     * 永久拉黑排在前面：同一首歌可能同时被歌曲条目与歌手条目命中，
     * 更严格的策略必须先被判定到，否则会被抑制条目抢先放行。
     *
     * 返回值直接是 `DislikeEntry`：判定由 `playback/logic` 的
     * [matchBlockingEntry] 以泛型方式接受任意 [DislikeBlockingRule]，
     * 这里不需要额外包一层映射对象。
     */
    private suspend fun readDislikeEntries(): List<DislikeEntry> {
        val local = dislikedSongRepository ?: return emptyList()
        val entries = runCatching { local.snapshotEntries() }.getOrDefault(emptyList())
        return entries.sortedByDescending { it.permanent }
    }

    /**
     * 把存储层的条目转成 `playback/logic` 认得的判定输入。
     *
     * 为什么不直接让 `DislikeEntry` 实现 `DislikeBlockingRule`：前者在
     * `modules/model`，后者在 `modules/playback/logic`；让 model 反向依赖
     * playback 会破坏模块分层。在 runtime 边界做一次浅拷贝，判定逻辑仍然
     * 只有一份（在 `playback/logic`），两侧口径不会分裂。
     */
    private fun List<DislikeEntry>.toBlockingRules(): List<DislikeBlockingRule> =
        map { entry ->
            BlockingRule(
                key = entry.key,
                target = when (entry.kind) {
                    DislikeKind.SONG -> DislikeTarget.SONG
                    DislikeKind.ARTIST -> DislikeTarget.ARTIST
                },
                suppressCount = entry.suppressCount,
                suppressUsed = entry.suppressUsed,
                blockUntilMs = entry.blockUntilMs,
                permanent = entry.permanent,
            )
        }

    /** `playback/logic` 判定用的不可变实现，字段与 [DislikeEntry] 一一对应。 */
    private data class BlockingRule(
        override val key: String,
        override val target: DislikeTarget,
        override val suppressCount: Int?,
        override val suppressUsed: Int,
        override val blockUntilMs: Long?,
        override val permanent: Boolean,
    ) : DislikeBlockingRule

    /** 全局默认抑制次数；读取失败时退回与改造前一致的固定值。 */
    private suspend fun readDefaultSuppressCount(): Int {
        val local = dislikedSongRepository ?: return DEFAULT_RETRY_FALLBACK
        return runCatching { local.defaultSuppressCount() }.getOrDefault(DEFAULT_RETRY_FALLBACK)
    }

    /** B3：批量拒绝后一次性累加；失败只记日志，统计不准不该影响播放。 */
    private suspend fun recordSuppressUsedBatch(keys: Set<Pair<String, DislikeKind>>) {
        if (keys.isEmpty()) return
        val local = dislikedSongRepository ?: return
        runCatching { local.markSuppressUsedBatch(keys) }
            .onFailure { error -> NPLogger.w(TAG, "批量记录抑制次数失败: ${keys.size} 条", error) }
    }

    /** 放行后记录一次使用；失败只记日志，统计不准不该影响播放。 */
    private suspend fun recordSuppressUsed(entry: DislikeBlockingRule) {
        val local = dislikedSongRepository ?: return
        val kind = when (entry.target) {
            DislikeTarget.SONG -> DislikeKind.SONG
            DislikeTarget.ARTIST -> DislikeKind.ARTIST
        }
        runCatching { local.markSuppressUsed(entry.key, kind) }
            .onFailure { error -> NPLogger.w(TAG, "记录抑制次数失败: ${entry.key}", error) }
    }

    companion object {
        private const val TAG = "OfficialHeartbeat"

        /**
         * 抑制条目缺少配置时的兜底重试次数。
         *
         * 与改造前的 `MAX_DISLIKE_RETRY = 2` 保持一致：老数据迁移后不带次数，
         * 走这条兜底路径，用户感知与此前完全相同。
         */
        internal const val DEFAULT_RETRY_FALLBACK = 2
    }
}

/**
 * 本次放行是否会让条目累计抑制次数达到上限。
 *
 * 只对「靠抑制次数拦截」的条目返回 true：纯日期条目即使 [retryLimit] 恰好等于
 * 全局默认值，也不能提示「抑制次数用尽」。老条目三个策略字段全空时按全局默认
 * 次数生效，仍算抑制策略。
 *
 * 放在类外是为了能直接单测：判定只读 [DislikeBlockingRule] 的字段，不碰仓库与网络。
 */
internal fun shouldNotifySuppressExhausted(entry: DislikeBlockingRule, retryLimit: Int): Boolean {
    val usesSuppressPolicy = entry.suppressCount != null ||
        (entry.suppressCount == null && entry.blockUntilMs == null)
    return usesSuppressPolicy && entry.suppressUsed + 1 >= retryLimit
}

/**
 * 只启用日期拉黑的条目：没有显式抑制次数、但有截止时间。
 *
 * 这类条目在 [isBlockingAt] 里只看 `nowMs < blockUntilMs`，完全不参考
 * `suppressUsed`，所以不能走「重试用尽即放行」那条路：放行一次之后
 * 下次仍会判定为拦截，于是每次切歌都先拦再放，日期拉黑等于没设。
 */
internal val DislikeBlockingRule.isDateOnlyPolicy: Boolean
    get() = suppressCount == null && blockUntilMs != null