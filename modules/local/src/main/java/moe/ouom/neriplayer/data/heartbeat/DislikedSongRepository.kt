package moe.ouom.neriplayer.data.heartbeat

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.heartbeat.DislikeDisplay
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntryRevision
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.heartbeat.DislikePolicyTemplate
import moe.ouom.neriplayer.data.model.heartbeat.dislikeSongKeys
import moe.ouom.neriplayer.data.model.heartbeat.purgeExpiredEntries
import moe.ouom.neriplayer.data.model.heartbeat.toDislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.toSyncDislikeEntry
import moe.ouom.neriplayer.data.model.sync.SyncDislikeDeletion
import moe.ouom.neriplayer.data.model.sync.SyncDislikeEntry
import moe.ouom.neriplayer.data.model.sync.SyncDislikeMergePolicy
import moe.ouom.neriplayer.data.model.sync.evictionDeletion
import moe.ouom.neriplayer.data.model.sync.pruneDislikeDeletions
import moe.ouom.neriplayer.data.sync.github.GitHubSyncWorker
import moe.ouom.neriplayer.data.sync.webdav.WebDavSyncWorker

private const val TAG = "DislikedSong"
private val DislikedKey = stringPreferencesKey("disliked_v1")
private val DislikedMirrorTime = longPreferencesKey("disliked_v1_mirrored_at")
private val DislikedKeyV2 = stringPreferencesKey("disliked_v2")
private val DislikedDeletionKey = stringPreferencesKey("disliked_deletions_v1")
private val DislikedTemplateKey = stringPreferencesKey("disliked_default_policy_v1")

private val Context.dislikedSongDataStore by preferencesDataStore(
    name = "disliked_songs",
    corruptionHandler = ReplaceFileCorruptionHandler {
        NPLogger.e(TAG, "disliked song DataStore is corrupted", it)
        emptyPreferences()
    },
)

class DislikedSongRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val onLocalChange: suspend () -> Unit = {},
) {
    constructor(context: Context) : this(
        context.applicationContext.dislikedSongDataStore,
        context.applicationContext::scheduleDislikeSync,
    )

    val entriesFlow: Flow<List<DislikeEntry>> = store.data.map { prefs ->
        val entries = prefs.entries()
        prefs.legacyChanges(entries, System.currentTimeMillis())?.entries ?: entries
    }
    val dislikedKeysFlow: Flow<Set<String>> = entriesFlow.map { entries ->
        entries.filter { it.kind == DislikeKind.SONG }.flatMapTo(mutableSetOf()) { dislikeSongKeys(it.key) }
    }
    val defaultTemplateFlow: Flow<DislikePolicyTemplate> = store.data.map { it.template() }

    suspend fun defaultTemplate(): DislikePolicyTemplate = defaultTemplateFlow.first()

    suspend fun setDefaultTemplate(template: DislikePolicyTemplate) {
        editEntries { prefs, _, _ -> prefs[DislikedTemplateKey] = encodeDislikeTemplate(template) }
    }

    suspend fun snapshot(): Set<String> = dislikedKeysFlow.first()

    suspend fun snapshotEntries(): List<DislikeEntry> = entriesFlow.first()

    suspend fun toggle(
        identityKey: String,
        kind: DislikeKind = DislikeKind.SONG,
        display: DislikeDisplay? = null,
    ): Boolean {
        val key = identityKey.trim()
        if (key.isEmpty()) return false
        val ref = key to kind
        var added = false
        editEntries { prefs, current, nowMs ->
            val (removed, kept) = current.partition { it.ref == ref || it.isSong(key, kind) }
            val deletions = prefs.deletions()
            if (removed.isNotEmpty()) {
                added = false
                prefs.writeEntries(kept, nowMs, deletions + tombstonesOf(removed, nowMs))
            } else {
                val deletedAt = deletions.asSequence()
                    .filter { it.key == key && it.kind == kind.name }
                    .maxOfOrNull { it.deletedAt }
                val entry = prefs.template().newEntry(key, kind, nowMs, display)
                // re-marking must supersede a tombstone even when both writes happen in the same millisecond
                val revision = deletedAt?.let { nextRevision(nowMs, it) } ?: nowMs
                added = prefs.writeEntries(kept + entry.touched(revision), nowMs, deletions).any { it.ref == ref }
            }
        }
        NPLogger.i(TAG, "dislike toggled: key=$key, kind=$kind, added=$added")
        return added
    }

    suspend fun upsert(entry: DislikeEntry) {
        val key = entry.key.trim()
        if (key.isEmpty()) return
        editEntries { prefs, current, nowMs ->
            val next = entry.copy(key = key)
            prefs.writeEntries(current.filterNot { it.ref == next.ref } + next, nowMs)
        }
    }

    suspend fun applyPolicy(refs: Collection<Pair<String, DislikeKind>>, template: DislikePolicyTemplate) {
        if (refs.isEmpty()) return
        val targets = refs.toSet()
        val policy = template.normalized()
        editEntries { prefs, current, nowMs ->
            val next = current.map { entry ->
                if (entry.ref !in targets) entry
                else policy.applyTo(entry, nowMs).touched(nextRevision(nowMs, entry.effectiveUpdatedAtMs()))
            }
            if (next != current) prefs.writeEntries(next, nowMs)
        }
    }

    suspend fun removeRefs(refs: Collection<Pair<String, DislikeKind>>) {
        if (refs.isEmpty()) return
        val targets = refs.toSet()
        removeMatching { it.ref in targets }
    }

    suspend fun clear() {
        removeMatching { true }
    }

    private suspend fun removeMatching(matches: (DislikeEntry) -> Boolean) {
        editEntries { prefs, current, nowMs ->
            val (removed, kept) = current.partition(matches)
            if (removed.isEmpty()) return@editEntries
            NPLogger.i(TAG, "dislikes removed: removed=${removed.size}, kept=${kept.size}")
            prefs.writeEntries(kept, nowMs, prefs.deletions() + tombstonesOf(removed, nowMs))
        }
    }

    suspend fun purgeExpired(nowMs: Long = System.currentTimeMillis()): Int {
        var removedCount = 0
        editEntries { prefs, current, _ ->
            val stamped = current.map { it.withExhaustionTime(nowMs) }
            val kept = purgeExpiredEntries(stamped, nowMs)
            val removed = stamped - kept.toSet()
            removedCount = removed.size
            if (kept != current) {
                prefs.writeEntries(kept, nowMs, prefs.deletions() + tombstonesOf(removed, nowMs))
            }
        }
        return removedCount
    }

    suspend fun updateDisplay(updates: Map<Pair<String, DislikeKind>, DislikeDisplay>) {
        if (updates.isEmpty()) return
        editEntries { prefs, current, nowMs ->
            val next = current.map { entry ->
                val display = updates[entry.ref] ?: return@map entry
                entry.copy(
                    title = display.title ?: entry.title,
                    subtitle = display.subtitle ?: entry.subtitle,
                    coverUrl = display.coverUrl ?: entry.coverUrl,
                )
            }
            if (next != current) prefs.writeEntries(next, nowMs)
        }
    }

    suspend fun recordBatchOutcome(
        rejected: Set<DislikeEntryRevision>,
        released: Set<DislikeEntryRevision>,
        nowMs: Long = System.currentTimeMillis(),
    ): List<DislikeEntry> {
        if (rejected.isEmpty() && released.isEmpty()) return emptyList()
        var announced = emptyList<DislikeEntry>()
        editEntries { prefs, current, _ ->
            val notices = mutableListOf<DislikeEntry>()
            val next = current.map { entry ->
                val count = entry.suppressCount ?: return@map entry
                when {
                    entry.revision in rejected && entry.isBlockingAt(nowMs) ->
                        entry.copy(suppressUsed = entry.suppressUsed + 1).withExhaustionTime(nowMs)
                    entry.revision in released && entry.suppressUsed == count ->
                        entry.copy(suppressUsed = count + 1).withExhaustionTime(nowMs).also(notices::add)
                    else -> entry
                }
            }
            if (next != current) prefs.writeEntries(next, nowMs)
            announced = notices
        }
        return announced
    }

    suspend fun syncSnapshot(): HeartbeatDislikeSyncSnapshot {
        val prefs = store.data.first()
        val nowMs = System.currentTimeMillis()
        val entries = prefs.entries()
        val legacy = prefs.legacyChanges(entries, nowMs)
        return HeartbeatDislikeSyncSnapshot(
            (legacy?.entries ?: entries).map { it.toSyncDislikeEntry() },
            prefs.deletions() + tombstonesOf(legacy?.removed.orEmpty(), nowMs),
        )
    }

    suspend fun applySyncedEntries(
        entries: List<SyncDislikeEntry>,
        deletions: List<SyncDislikeDeletion>,
        fromBackup: Boolean = false,
    ) {
        editEntries(notifySync = fromBackup) { prefs, local, nowMs ->
            val merged = SyncDislikeMergePolicy.mergeSections(
                local.map { it.toSyncDislikeEntry() }, entries, prefs.deletions(), deletions,
            )
            val localByRef = local.associateBy { it.ref }
            val restored = merged.entries.map { synced ->
                restoreLocalFields(synced, localByRef, nowMs)
            }
            NPLogger.d(TAG, "dislikes merged: local=${local.size}, incoming=${entries.size}, deletions=${deletions.size}, merged=${restored.size}, backup=$fromBackup")
            prefs.writeEntries(restored, nowMs, merged.deletions)
        }
    }

    private suspend fun editEntries(
        notifySync: Boolean = true,
        edit: (MutablePreferences, List<DislikeEntry>, Long) -> Unit,
    ) {
        var changed = false
        store.edit { prefs ->
            val oldEntries = prefs[DislikedKeyV2]
            val oldDeletions = prefs[DislikedDeletionKey]
            val nowMs = System.currentTimeMillis()
            val entries = prefs.entries()
            val legacy = prefs.legacyChanges(entries, nowMs)
            val current = if (legacy == null) entries else prefs.writeEntries(
                legacy.entries, nowMs, prefs.deletions() + tombstonesOf(legacy.removed, nowMs),
            )
            edit(prefs, current, nowMs)
            changed = oldEntries != prefs[DislikedKeyV2] || oldDeletions != prefs[DislikedDeletionKey]
        }
        // 模板只在本机使用，远端合并落地也不能再次触发同步
        if (notifySync && changed) onLocalChange()
    }

    private fun MutablePreferences.writeEntries(
        entries: List<DislikeEntry>,
        nowMs: Long,
        deletions: List<SyncDislikeDeletion> = deletions(),
    ): List<DislikeEntry> {
        val (kept, evicted) = evictionOf(entries)
        this[DislikedKeyV2] = encodeDislikeEntries(kept)
        this[DislikedDeletionKey] = encodeDislikeDeletions(
            pruneDislikeDeletions(
                deletions + evicted.map { it.toSyncDislikeEntry().evictionDeletion() },
                kept.map { it.toSyncDislikeEntry() },
            ),
        )
        this[DislikedMirrorTime] = nowMs
        this[DislikedKey] = encodeDislikedKeys(
            kept.filter { it.kind == DislikeKind.SONG && it.isBlockingAt(nowMs) }.map { it.key },
        )
        return kept
    }
}

data class HeartbeatDislikeSyncSnapshot(
    val entries: List<SyncDislikeEntry> = emptyList(),
    val deletions: List<SyncDislikeDeletion> = emptyList(),
)

private suspend fun Context.scheduleDislikeSync() = withContext(Dispatchers.IO) {
    // 两个后端共用变更版本，每次提交只递增一次
    runCatching { GitHubSyncWorker.scheduleDelayedSync(this@scheduleDislikeSync, markMutation = true) }
        .onFailure { NPLogger.w(TAG, "Unable to schedule GitHub sync", it) }
    runCatching { WebDavSyncWorker.scheduleDelayedSync(this@scheduleDislikeSync) }
        .onFailure { NPLogger.w(TAG, "Unable to schedule WebDAV sync", it) }
    Unit
}

private fun Preferences.entries(): List<DislikeEntry> = decodeDislikeEntries(this[DislikedKeyV2], this[DislikedKey])

private fun Preferences.legacyChanges(entries: List<DislikeEntry>, nowMs: Long) =
    reconcileLegacyDislikes(entries, this[DislikedKey], nowMs, this[DislikedMirrorTime] ?: nowMs)

private fun Preferences.deletions(): List<SyncDislikeDeletion> = decodeDislikeDeletions(this[DislikedDeletionKey])

private fun Preferences.template(): DislikePolicyTemplate = decodeDislikeTemplate(this[DislikedTemplateKey])

private val DislikeEntry.ref get() = key to kind

/** 老版本记的同一首歌写法不同，取消时也要认得 */
private fun DislikeEntry.isSong(songKey: String, wanted: DislikeKind): Boolean =
    kind == DislikeKind.SONG && wanted == DislikeKind.SONG && songKey in dislikeSongKeys(key)

private fun nextRevision(nowMs: Long, previous: Long): Long =
    maxOf(nowMs, previous.coerceAtMost(Long.MAX_VALUE - 1) + 1)

private fun tombstonesOf(entries: List<DislikeEntry>, nowMs: Long): List<SyncDislikeDeletion> = entries.map {
    SyncDislikeDeletion(it.key, it.kind.name, nextRevision(nowMs, it.effectiveUpdatedAtMs()))
}

private fun DislikeEntry.withExhaustionTime(nowMs: Long): DislikeEntry =
    if (countExhausted && exhaustedAtMs == null) copy(exhaustedAtMs = nowMs) else this

private fun restoreLocalFields(
    synced: SyncDislikeEntry,
    localByRef: Map<Pair<String, DislikeKind>, DislikeEntry>,
    nowMs: Long,
): DislikeEntry {
    val entry = synced.toDislikeEntry()
    val local = localByRef[entry.ref]
    return entry.copy(
        exhaustedAtMs = local?.takeIf { it.revision == entry.revision }?.exhaustedAtMs,
        coverUrl = local?.coverUrl,
    ).withExhaustionTime(nowMs)
}
