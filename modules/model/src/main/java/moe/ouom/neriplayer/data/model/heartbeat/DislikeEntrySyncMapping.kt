package moe.ouom.neriplayer.data.model.heartbeat

import moe.ouom.neriplayer.data.model.sync.DISLIKE_KIND_ARTIST
import moe.ouom.neriplayer.data.model.sync.SyncDislikeEntry

/**
 * 本地条目 ↔ 同步条目 的互相转换。
 *
 * 为什么放在 heartbeat 包而不是 sync 包：转换要引用 [DislikeEntry]，
 * 那是具体业务模型；让 sync 包反过来依赖它，会让「同步协议」与「某功能实现」
 * 互相绑定，以后改任意一边都要同时改另一边。
 *
 * 为什么不直接把 `DislikeEntry` 写进同步协议：本地策略字段会演化，
 * 而协议一旦发出去就要向后兼容，两者演进节奏不同，中间隔一层 DTO 更稳。
 */

/** 本地条目 → 同步条目。 */
fun DislikeEntry.toSyncDislikeEntry(): SyncDislikeEntry = SyncDislikeEntry(
    key = key,
    kind = kind.name,
    suppressCount = suppressCount,
    suppressUsed = suppressUsed,
    blockUntilMs = blockUntilMs,
    permanent = permanent,
    createdAtMs = createdAtMs,
    // 未记录修改时间的老条目退回标记时间，保证合并时仍能比出新旧
    updatedAtMs = effectiveUpdatedAtMs(),
    displayName = displayName,
    displaySubtitle = displaySubtitle,
    coverUrl = coverUrl,
)

/**
 * 同步条目 → 本地条目。
 *
 * 未知 `kind` 一律按歌曲处理：宁可少屏蔽一个歌手，也不要因为一条脏数据
 * 让整份名单解析失败。
 *
 * [exhaustedAtMs] 刻意不接收：失效时刻取决于本机播放次数，
 * 用它方设备的值会导致「刚同步完就立刻被判失效」。
 */
fun SyncDislikeEntry.toDislikeEntry(): DislikeEntry = DislikeEntry(
    key = key,
    kind = if (kind == DISLIKE_KIND_ARTIST) DislikeKind.ARTIST else DislikeKind.SONG,
    suppressCount = suppressCount?.takeIf { it > 0 },
    suppressUsed = suppressUsed.coerceAtLeast(0),
    blockUntilMs = blockUntilMs?.takeIf { it > 0L },
    permanent = permanent,
    createdAtMs = createdAtMs,
    exhaustedAtMs = null,
    updatedAtMs = updatedAtMs,
    displayName = displayName,
    displaySubtitle = displaySubtitle,
    coverUrl = coverUrl,
)