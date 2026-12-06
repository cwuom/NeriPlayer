package moe.ouom.neriplayer.data.model.sync

import kotlinx.serialization.Serializable

/** 「不喜欢」条目的类型名，跨协议边界只认这两个字面量。 */
const val DISLIKE_KIND_SONG = "SONG"
const val DISLIKE_KIND_ARTIST = "ARTIST"

/**
 * 「不喜欢」条目在同步协议里的形态。
 *
 * 为什么不让 `SyncData` 直接引用本地存储层的 `DislikeEntry`：那个类型随本地
 * 策略演化，而同步协议一旦发出去就要求向后兼容，两者演进节奏不同。
 * 中间加一层 DTO，本地怎么改都不会破坏在野客户端。
 *
 * 字段取舍：
 * - 存 `kind` 的字符串名而不是枚举序数：枚举增序数会漂移，字符串不会
 * - 不存失效时刻：它随各设备的播放次数变化，传过去只会互相打架，
 *   由每台设备按自己的 `suppressUsed` 推算
 */
@Serializable
data class SyncDislikeEntry(
    val key: String = "",
    val kind: String = DISLIKE_KIND_SONG,
    val suppressCount: Int? = null,
    val suppressUsed: Int = 0,
    val blockUntilMs: Long? = null,
    val permanent: Boolean = false,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    // D1：展示元数据随同步传播，平板端离线也能显示歌名/歌手/封面。
    // 追加在末尾且带默认值，老客户端解析时忽略新字段，不影响兼容性。
    val displayName: String? = null,
    val displaySubtitle: String? = null,
    val coverUrl: String? = null,
)

/**
 * 删除墓碑。
 *
 * 为什么需要它：同步是「合并」而不是「覆盖」。本地删掉一条之后，
 * 另一台设备的旧快照里可能还留着这条，合并时会被重新并回来。
 * 记录删除时刻，合并时只要墓碑比对方的修改时间新，就不复活。
 */
@Serializable
data class SyncDislikeDeletion(
    val key: String = "",
    val kind: String = DISLIKE_KIND_SONG,
    val deletedAt: Long = 0L,
)