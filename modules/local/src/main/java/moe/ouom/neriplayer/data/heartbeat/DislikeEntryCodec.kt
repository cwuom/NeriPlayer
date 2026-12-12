package moe.ouom.neriplayer.data.heartbeat

import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind

private const val TAG = "DislikeCodec"

private val dislikeJson = Json { ignoreUnknownKeys = true }
internal val dislikeJsonShared = dislikeJson

/**
 * 「不喜欢」名单的编解码。
 *
 * 拆成独立的纯函数而不是塞进 [DislikedSongRepository]，原因有二：
 * 1. 迁移与脏数据兜底是这套功能里最容易出错的部分，独立成纯函数才能直接单测；
 * 2. 仓库类需要 Android Context，纯函数不需要，测试不必引入 Robolectric。
 *
 * 版本关系：v1 是 `List<String>`，只记录歌曲身份键；v2 是 [DislikeEntry] 数组，
 * 每条自带策略。读取时优先 v2，v2 不存在或损坏才回退 v1，避免用户已有的标记丢失。
 */
internal fun encodeDislikeEntries(entries: List<DislikeEntry>): String =
    dislikeJson.encodeToString(entries)

/**
 * 解码名单。
 *
 * @param rawV2 `disliked_v2` 的原始内容
 * @param rawV1 `disliked_v1` 的原始内容，仅在 v2 不可用时使用
 */
internal fun decodeDislikeEntries(rawV2: String?, rawV1: String?): List<DislikeEntry> {
    decodeV2(rawV2)?.let { return it }
    return migrateV1(rawV1)
}

/**
 * v2 解码；返回 null 表示该 key 缺失或内容不可解析，由调用方回退 v1。
 *
 * 空数组是合法结果，不当作失败：用户可能刚把名单清空，
 * 此时不应回填 v1 的旧数据。
 */
private fun decodeV2(raw: String?): List<DislikeEntry>? {
    if (raw.isNullOrBlank()) return null
    return runCatching { dislikeJson.decodeFromString<List<DislikeEntry>>(raw) }
        .getOrElse { error ->
            if (error is SerializationException) {
                NPLogger.w(TAG, "decode disliked_v2 failed: ${error.message}")
            } else {
                NPLogger.w(TAG, "decode disliked_v2 failed", error)
            }
            null
        }
}

/**
 * v1 迁移：纯字符串数组转换为默认策略的条目。
 *
 * 迁移结果不带抑制次数与日期，交由全局默认值决定行为，
 * 与改造前的「命中就重试固定次数」保持一致。
 */
private fun migrateV1(raw: String?): List<DislikeEntry> {
    val keys = decodeDislikedKeys(raw)
    if (keys.isEmpty()) return emptyList()
    return keys.map { key ->
        DislikeEntry(key = key, kind = DislikeKind.SONG)
    }
}

/**
 * 上限裁剪：歌曲与歌手分别按各自上限淘汰最旧的条目。
 *
 * 为什么分开设上限：歌手条目的匹配面比歌曲宽得多，一条歌手条目会连带
 * 屏蔽该歌手的全部作品；若无独立配额，歌手条目会挤占歌曲条目的空间，
 * 反过来也一样。分开配额后两类互不影响。
 *
 * 保留最新的而非任意的，是因为用户刚点的那条最需要生效。
 */
internal fun trimDislikeEntries(entries: List<DislikeEntry>): List<DislikeEntry> = evictionOf(entries).kept

/**
 * 裁剪的同时报告被淘汰的条目。
 *
 * 淘汰是隐式删除：被挤出上限的条目用户没有主动删，但对另一台设备而言
 * 效果等同删除——同步层必须拿到这份「被淘汰名单」去写墓碑，
 * 否则那些条目会在下次合并时从对端快照里复活。
 */
internal fun evictionOf(entries: List<DislikeEntry>): DislikeEviction {
    val songs = entries.filter { it.kind == DislikeKind.SONG }
    val artists = entries.filter { it.kind == DislikeKind.ARTIST }
    val (keptSongs, evictedSongs) = evictByKind(songs, MAX_SONG_ENTRIES)
    val (keptArtists, evictedArtists) = evictByKind(artists, MAX_ARTIST_ENTRIES)
    return DislikeEviction(
        kept = keptSongs + keptArtists,
        evicted = evictedSongs + evictedArtists,
    )
}

/** 单一类型的裁剪：按标记时间保留最新的 [limit] 条，其余视为淘汰。 */
private fun evictByKind(entries: List<DislikeEntry>, limit: Int): Pair<List<DislikeEntry>, List<DislikeEntry>> {
    if (entries.size <= limit) return entries to emptyList()
    val ordered = entries.sortedBy { it.createdAtMs }
    return ordered.takeLast(limit) to ordered.take(entries.size - limit)
}

internal data class DislikeEviction(
    val kept: List<DislikeEntry>,
    val evicted: List<DislikeEntry>,
)