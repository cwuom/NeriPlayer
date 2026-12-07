package moe.ouom.neriplayer.core.player.queue.heartbeat

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind

/**
 * 找出当前拦截 [song] 的第一条「不喜欢」条目；没有则返回 null。
 *
 * 放在 `playback/logic` 而不是 `playback/runtime`：本模块不依赖网络与平台类型，
 * 判定可以直接单测；runtime 只负责读快照并调用，两侧口径不会分裂。
 *
 * 为什么返回条目而不是布尔：调用方需要知道命中的是哪一条，
 * 才能读它的抑制次数、并在放行时把该条目的使用次数加一。
 *
 * 顺序按传入列表，不做优先级重排：调用方保证把更严格的条目排在前面
 * （永久拉黑优先），避免此处隐式改变用户意图。
 *
 * 可见性为 public：`:playback:runtime` 是独立模块，`OfficialHeartbeatSource`
 * 两处调用都在模块外，`internal` 会让生产代码编译失败。真正需要隐藏的是
 * 单条判定的 [matchesBlockingEntry]，它保持 `internal`。
 */
fun matchBlockingEntry(
    entries: List<DislikeEntry>,
    song: SongItem,
    nowMs: Long,
    defaultSuppressCount: Int,
): DislikeEntry? {
    if (entries.isEmpty()) return null
    return entries.firstOrNull { entry ->
        matchesBlockingEntry(entry, song, nowMs, defaultSuppressCount)
    }
}

/**
 * 单条条目是否对这首歌生效：策略尚未失效，且身份键指向同一目标。
 *
 * A2：effectiveSuppressCount 必须由调用方显式传入——条目里的 null 表示
 * 「跟随全局默认」，而不是「不启用抑制」。内部再取 isBlockingAt() 的默认 0
 * 会让迁移来的老条目永不命中，故这里不再依赖那个默认值。
 */
internal fun matchesBlockingEntry(
    entry: DislikeEntry,
    song: SongItem,
    nowMs: Long,
    defaultSuppressCount: Int,
): Boolean {
    if (!entry.isBlockingAt(nowMs, defaultSuppressCount)) return false
    return when (entry.kind) {
        DislikeKind.SONG -> entry.key == HeartbeatSongIdentity.identityKey(song)
        DislikeKind.ARTIST -> entry.key == song.artistIdentityKey()
    }
}