package moe.ouom.neriplayer.core.player.queue.heartbeat

import moe.ouom.neriplayer.data.model.SongItem

/**
 * 「不喜欢」名单里的一条记录，供播放链路判定使用。
 *
 * 为什么不直接用 `data.model.heartbeat.DislikeEntry`：`playback-queue` 是
 * 独立的受管域，域依赖规则只放行 `data.model.SongItem` 与队列相关类型，
 * 直接引用 `data.model.heartbeat.*` 会被 `:app:verifyDomainDependencies` 拦下。
 * 本接口只保留判定所需的五个字段，属于该域自己的输入契约；
 * 存储层在调用点做一次映射，两侧口径仍由同一份数据决定。
 *
 * 字段语义与 `DislikeEntry` 保持一致：
 * - [suppressCount] 为 null 表示跟随全局默认次数，而不是「不启用抑制」
 * - [suppressUsed] 是已经跳过该条目的累计次数
 * - [blockUntilMs] 为 null 表示不启用日期拉黑
 * - [permanent] 一旦为 true 则永不参与推荐
 */
interface DislikeBlockingRule {
    /** 身份键：歌曲为平台曲目键，歌手为歌手身份键。 */
    val key: String

    /** 该记录针对歌曲还是歌手。 */
    val target: DislikeTarget

    /** 抑制次数上限；null 表示跟随全局默认。 */
    val suppressCount: Int?

    /** 已经跳过该条目的累计次数。 */
    val suppressUsed: Int

    /** 日期拉黑的截止时间戳（毫秒）；null 表示不启用。 */
    val blockUntilMs: Long?

    /** 永久拉黑。 */
    val permanent: Boolean
}

/** 记录针对的目标类型。 */
enum class DislikeTarget {
    SONG,
    ARTIST,
}

/**
 * 在给定时刻是否仍然拦截。
 *
 * 与 `DislikeEntry.isBlockingAt` 同一套语义：永久拉黑最优先；
 * 抑制次数与日期拉黑同时启用时取「与」，任一失效即放行；
 * 三个策略字段全空时按全局默认次数判定。
 *
 * @param defaultSuppressCount 条目未显式设置次数时的兜底值，0 表示不启用兜底
 */
fun DislikeBlockingRule.isBlockingAt(
    nowMs: Long,
    defaultSuppressCount: Int,
): Boolean {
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

/** 生效的抑制次数：记录显式设置的优先，未设置时用全局默认。 */
fun DislikeBlockingRule.effectiveSuppressCount(defaultSuppressCount: Int): Int? =
    suppressCount ?: defaultSuppressCount.takeIf { it > 0 }

/**
 * 只启用日期拉黑的记录：没有显式抑制次数、但有截止时间。
 *
 * 这类记录在 [isBlockingAt] 里只看 `nowMs < blockUntilMs`，完全不参考
 * `suppressUsed`，因此不能套用「重试用尽即放行」：放行一次之后下次仍会
 * 判定为拦截，于是每次选歌都先拦再放，日期拉黑等于没设。
 *
 * 定义在本模块而不是 runtime：判定语义属于这一层，runtime 只做映射与调度。
 */
val DislikeBlockingRule.isDateOnlyPolicy: Boolean
    get() = suppressCount == null && blockUntilMs != null

/**
 * 找出当前拦截 [song] 的第一条记录；没有则返回 null。
 *
 * 放在 `playback/logic` 而不是 `playback/runtime`：本模块不依赖网络与平台类型，
 * 判定可以直接单测；runtime 只负责读快照并调用，两侧口径不会分裂。
 *
 * 为什么返回记录而不是布尔：调用方需要知道命中的是哪一条，
 * 才能读它的抑制次数、并在放行时把该条目的使用次数加一。
 *
 * 顺序按传入列表，不做优先级重排：调用方保证把更严格的条目排在前面
 * （永久拉黑优先），避免此处隐式改变用户意图。
 *
 * 可见性为 public：`:playback:runtime` 是独立模块，`OfficialHeartbeatSource`
 * 两处调用都在模块外，`internal` 会让生产代码编译失败。真正需要隐藏的是
 * 单条判定的 [matchesBlockingRule]，它保持 `internal`。
 */
fun <T : DislikeBlockingRule> matchBlockingEntry(
    entries: List<T>,
    song: SongItem,
    nowMs: Long,
    defaultSuppressCount: Int,
): T? {
    if (entries.isEmpty()) return null
    return entries.firstOrNull { entry ->
        matchesBlockingRule(entry, song, nowMs, defaultSuppressCount)
    }
}

/**
 * 单条记录是否对这首歌生效：策略尚未失效，且身份键指向同一目标。
 *
 * A2：effectiveSuppressCount 必须由调用方显式传入——记录里的 null 表示
 * 「跟随全局默认」，而不是「不启用抑制」。内部再取默认 0 会让迁移来的
 * 老条目永不命中，故这里不再依赖那个默认值。
 */
internal fun matchesBlockingRule(
    entry: DislikeBlockingRule,
    song: SongItem,
    nowMs: Long,
    defaultSuppressCount: Int,
): Boolean {
    if (!entry.isBlockingAt(nowMs, defaultSuppressCount)) return false
    return when (entry.target) {
        DislikeTarget.SONG -> entry.key == HeartbeatSongIdentity.identityKey(song)
        DislikeTarget.ARTIST -> entry.key == song.artistIdentityKey()
    }
}