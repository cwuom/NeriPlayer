package moe.ouom.neriplayer.data.heartbeat

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.heartbeat.DislikePolicyTemplate
import moe.ouom.neriplayer.data.model.sync.SyncDislikeDeletion
import moe.ouom.neriplayer.data.model.sync.partitionDislikeEntries

private const val TAG = "DislikeCodec"
private const val LEGACY_SONG_LIMIT = 500
private val dislikeJson = Json { ignoreUnknownKeys = true }

internal fun encodeDislikeEntries(entries: List<DislikeEntry>): String = dislikeJson.encodeToString(entries)

internal fun encodeDislikedKeys(keys: List<String>): String = dislikeJson.encodeToString(keys)

internal fun decodeDislikeEntries(rawV2: String?, rawV1: String?): List<DislikeEntry> =
    decodePreference<List<DislikeEntry>>(rawV2, "disliked_v2") ?: migrateV1(rawV1)

private fun migrateV1(raw: String?): List<DislikeEntry> =
    readV1Keys(raw).orEmpty().asSequence()
        .mapIndexed { index, key -> IndexedValue(index, key.trim()) }
        .filter { it.value.isNotEmpty() }
        .distinctBy { it.value }
        .map { (index, key) ->
            DislikeEntry(
                key,
                DislikeKind.SONG,
                permanent = true,
                createdAtMs = index.toLong(),
                updatedAtMs = index.toLong(),
            )
        }
        .toList()

internal data class LegacyDislikeChanges(val entries: List<DislikeEntry>, val removed: List<DislikeEntry>)

internal fun reconcileLegacyDislikes(
    entries: List<DislikeEntry>,
    rawV1: String?,
    nowMs: Long,
    mirroredAtMs: Long = nowMs,
): LegacyDislikeChanges? {
    // 早期 v2 写入会移除 v1，只有可解析的镜像才提供旧版改动的证据
    val legacyKeys = readV1Keys(rawV1)?.mapNotNullTo(LinkedHashSet()) { it.trim().takeIf(String::isNotEmpty) }
        ?: return null
    val songs = entries.filter { it.kind == DislikeKind.SONG }
    // 旧版只读前 500 首，按写镜像时的状态还原可见范围，避免中途过期让后面的歌曲被误删
    val visibleKeys = songs.asSequence().filter { it.isBlockingAt(mirroredAtMs) }
        .take(LEGACY_SONG_LIMIT).map { it.key }.toSet()
    val (removed, kept) = entries.partition {
        it.kind == DislikeKind.SONG && it.key in visibleKeys && it.key !in legacyKeys && it.isBlockingAt(nowMs)
    }
    val added = legacyKeys - songs.map { it.key }.toSet()
    if (removed.isEmpty() && added.isEmpty()) return null
    return LegacyDislikeChanges(
        kept + added.map { DislikeEntry(it, DislikeKind.SONG, permanent = true, createdAtMs = nowMs, updatedAtMs = nowMs) },
        removed,
    )
}

private fun readV1Keys(raw: String?): List<String>? = decodePreference(raw, "disliked_v1")

internal fun encodeDislikeDeletions(deletions: List<SyncDislikeDeletion>): String =
    dislikeJson.encodeToString(deletions)

internal fun decodeDislikeDeletions(raw: String?): List<SyncDislikeDeletion> =
    decodePreference<List<SyncDislikeDeletion>>(raw, "disliked_deletions_v1").orEmpty()

internal fun encodeDislikeTemplate(template: DislikePolicyTemplate): String =
    dislikeJson.encodeToString(template.normalized())

internal fun decodeDislikeTemplate(raw: String?): DislikePolicyTemplate =
    decodePreference<DislikePolicyTemplate>(raw, "disliked_default_policy_v1")?.normalized()
        ?: DislikePolicyTemplate.DEFAULT

internal fun evictionOf(entries: List<DislikeEntry>): Pair<List<DislikeEntry>, List<DislikeEntry>> =
    partitionDislikeEntries(entries, { it.kind.name }, DislikeEntry::createdAtMs, DislikeEntry::key)

private inline fun <reified T> decodePreference(raw: String?, key: String): T? {
    if (raw.isNullOrBlank()) return null
    return runCatching { dislikeJson.decodeFromString<T>(raw) }.getOrElse { error ->
        NPLogger.w(TAG, "decode $key failed, stored entries are ignored", error)
        null
    }
}
