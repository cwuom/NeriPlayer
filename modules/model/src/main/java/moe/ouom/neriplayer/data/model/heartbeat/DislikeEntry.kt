package moe.ouom.neriplayer.data.model.heartbeat

import kotlinx.serialization.Serializable

/**
 * 「不喜欢」条目的类型。
 *
 * 歌曲条目按歌曲身份键匹配，歌手条目按歌手身份键匹配；
 * 两者共用同一套策略语义，只在匹配阶段区分。
 */
@Serializable
enum class DislikeKind {
    SONG,
    ARTIST,
}
/**
 * 心动模式「不喜欢」名单中的一个条目。
 *
 * 为什么把策略放在条目上而不是单独一张表：名单量级在千条以内，
 * 每条策略字段都很轻，放一起读写一次即可，避免两处存储不同步。
 *
 * 字段语义：
 * - [suppressCount]：抑制次数上限，为 null 表示不启用抑制策略
 * - [suppressUsed]：已经跳过该条目的累计次数，由选歌链路写回
 * - [blockUntilMs]：日期拉黑的截止时间戳（毫秒），为 null 表示不启用
 * - [permanent]：永久拉黑，一旦为 true 则永不参与推荐
 * - [createdAtMs]：标记时间，用于排序与超上限时的淘汰
 *
 * 互斥规则：抑制次数与日期拉黑可以同时启用，命中其一即放行；
 * 永久拉黑与二者互斥，由 UI 保证不会同时写入。
 *
 * 该类型位于 `modules/model`，不依赖任何播放或平台模块，
 * 因此选歌链路与 UI 层都能引用同一份判定逻辑，不会出现口径分裂。
 */
@Serializable
data class DislikeEntry(
    val key: String,
    val kind: DislikeKind,
    val suppressCount: Int? = null,
    val suppressUsed: Int = 0,
    val blockUntilMs: Long? = null,
    val permanent: Boolean = false,
    val createdAtMs: Long = 0L,
    /**
     * 条目进入失效状态的时刻。
     *
     * 抑制次数由选歌链路写回，用尽的那一刻无法从其他字段反推，
     * 只能记下来；日期到期则直接用 [blockUntilMs]。自动清理依赖这个时间。
     */
    val exhaustedAtMs: Long? = null,
    /**
     * 最后一次修改时刻，同步合并时用于判定谁更新。
     *
     * 与 [createdAtMs] 的分工：后者是首次标记时间，排序与淘汰用它；
     * 本字段在策略变更时刷新，两台设备改同一首歌时以本字段较新者为准。
     * 默认取 0 表示未记录，合并时视作与 [createdAtMs] 同值。
     */
    val updatedAtMs: Long = 0L,
    /**
     * D1：标记时从真实 [moe.ouom.neriplayer.data.model.SongItem] 记录的展示元数据。
     *
     * 为什么存下来而不是每次打开页面再查曲库：条目只存身份键，曲库/缓存可能被清空，
     * 离线时列表会整片空白；标记那一刻的歌名、歌手与封面是当时确定的事实，
     * 持久化后离线也能认出是哪首歌。字段都有默认值，老条目解码后为空，由 UI 回退解析。
     */
    val displayName: String? = null,
    val displaySubtitle: String? = null,
    val coverUrl: String? = null,
) {

    /**
     * 在给定时刻是否仍然拦截该条目对应的歌曲。
     *
     * 永久拉黑最优先；抑制次数与日期拉黑同时启用时取「与」：
     * 两者都还在生效才拦截，任一失效即放行，与详情面板里
     * 「二者命中一个即取消拉黑」的说明一致。
     *
     * @param defaultSuppressCount 条目未显式设置抑制次数时的兜底值，
     *   由全局默认次数提供；传 0 表示不启用抑制兜底。
     */
    fun isBlockingAt(nowMs: Long, defaultSuppressCount: Int = 0): Boolean {
        if (permanent) return true
        val suppressBlocking = effectiveSuppressCount(defaultSuppressCount)
            ?.let { suppressUsed < it } ?: false
        val dateBlocking = blockUntilMs?.let { nowMs < it } ?: false
        return when {
            suppressCount != null && blockUntilMs != null -> suppressBlocking && dateBlocking
            suppressCount != null -> suppressBlocking
            blockUntilMs != null -> dateBlocking
            // 三个策略字段全空：视为跟随全局默认次数
            else -> suppressBlocking
        }
    }

    /**
     * 条目是否已经失效：用户看不到任何拦截效果了。
     *
     * 与 [isBlockingAt] 互为反面。之所以额外接受全局默认次数，
     * 是因为从 v1 迁移来的老条目三个策略字段都是空的，
     * 它们仍然按全局默认次数生效，不能当成失效清掉。
     */
    fun isExhaustedAt(nowMs: Long, defaultSuppressCount: Int): Boolean {
        if (permanent) return false
        return !isBlockingAt(nowMs, defaultSuppressCount)
    }

    /**
     * 失效时刻；未失效返回 null。
     *
     * 优先用记录下来的 [exhaustedAtMs]；日期策略到期时以 [blockUntilMs] 为准，
     * 它本身就是失效瞬间，不需要额外记录。
     */
    fun expiredSinceMs(nowMs: Long, defaultSuppressCount: Int): Long? {
        if (!isExhaustedAt(nowMs, defaultSuppressCount)) return null
        exhaustedAtMs?.let { return it }
        return blockUntilMs
    }

    /** 生效的抑制次数：条目显式设置的优先，未设置时用全局默认。 */
    fun effectiveSuppressCount(defaultSuppressCount: Int): Int? =
        suppressCount ?: defaultSuppressCount.takeIf { it > 0 }

    /**
     * 合并时使用的修改时刻。
     *
     * 老数据没有 [updatedAtMs]，退回 [createdAtMs]：
     * 两个字段都为 0 的极端情况返回 0，由合并逻辑保证不会因此误删。
     */
    fun effectiveUpdatedAtMs(): Long = updatedAtMs.takeIf { it > 0L } ?: createdAtMs

    /**
     * 刷新修改时刻，供策略变更时产生新条目。
     *
     * 集中此处而不是让每个调用方自己写时间戳：漏掉一次就会导致
     * 同步时旧策略压过新策略，且这种错误在单机上完全看不出来。
     */
    fun touched(nowMs: Long = System.currentTimeMillis()): DislikeEntry =
        copy(updatedAtMs = nowMs)
}

/** 自动清理的宽限期：失效满 2 天后才移除，期间在「失效」分类里可见。 */
const val DISLIKE_PURGE_GRACE_MS: Long = 2L * 24L * 60L * 60L * 1000L

/**
 * 去掉失效超过宽限期的条目，返回应当保留的部分。
 *
 * 宽限期存在的意义：失效不该等于立刻消失。用户在「失效」页还能看到它，
 * 也能手动清理；给两天缓冲，避免「刚过期就没了」带来的困惑。
 */
fun purgeExpiredEntries(
    entries: List<DislikeEntry>,
    nowMs: Long,
    defaultSuppressCount: Int,
): List<DislikeEntry> = entries.filterNot { entry ->
    val expiredSince = entry.expiredSinceMs(nowMs, defaultSuppressCount) ?: return@filterNot false
    nowMs - expiredSince >= DISLIKE_PURGE_GRACE_MS
}