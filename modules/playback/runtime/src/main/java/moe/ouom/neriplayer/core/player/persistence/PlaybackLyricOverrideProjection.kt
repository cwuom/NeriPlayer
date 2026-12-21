package moe.ouom.neriplayer.core.player.persistence

import java.lang.ref.WeakReference
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.data.identity.remoteSourceIdentityOrNull
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.identity.identity
import moe.ouom.neriplayer.data.sync.mapping.toSongItem
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongLyricMergePolicy

internal class PlaybackLyricOverrideProjection(overrides: List<SyncSong>) {
    private val legacyByIdentity = overrides.asSequence().filter { it.lyricSyncEdited == null }
        .associateBy { it.identity().stableKey() }
    private val byIdentity = buildMap {
        for (song in overrides) {
            val normalized = SyncSongLyricMergePolicy.normalize(song)
            if (normalized.lyricSyncRevision <= 0L) continue
            val key = normalized.identity().stableKey()
            val previous = get(key)
            put(key, if (previous == null) normalized else
                SyncSongLyricMergePolicy.merge(previous, listOf(previous, normalized)))
        }
    }

    fun song(existing: SongItem): SongItem {
        if (byIdentity.isEmpty() && legacyByIdentity.isEmpty()) return existing
        val key = playbackLyricIdentityKey(existing)
        val remote = byIdentity[key] ?: return recoverLegacyLyrics(existing, key)
        val local = SyncSongLyricMergePolicy.normalize(localLyricState(existing, remote))
        if (local.lyricSyncRevision > remote.lyricSyncRevision) return existing
        val latest = if (remote.lyricSyncRevision > maxOf(local.lyricSyncRevision, 1L)) remote else {
            SyncSongLyricMergePolicy.merge(remote, listOf(remote, local))
        }
        val restored = latest.toSongItem(existing)
        val projected = existing.copy(
            matchedLyric = restored.matchedLyric,
            matchedTranslatedLyric = restored.matchedTranslatedLyric,
            matchedRomanizedLyric = restored.matchedRomanizedLyric,
            originalLyric = restored.originalLyric,
            originalTranslatedLyric = restored.originalTranslatedLyric,
            originalRomanizedLyric = restored.originalRomanizedLyric,
            matchedLyricSource = restored.matchedLyricSource,
            matchedSongId = restored.matchedSongId,
            lyricSyncEdited = restored.lyricSyncEdited,
            lyricSyncRevision = restored.lyricSyncRevision
        )
        return if (projected == existing) existing else projected
    }

    private fun recoverLegacyLyrics(existing: SongItem, key: String): SongItem {
        if (existing.lyricSyncRevision > 0L || existing.lyricSyncEdited == true ||
            existing.matchedLyric != null || existing.matchedTranslatedLyric != null || existing.matchedRomanizedLyric != null
        ) return existing
        val legacy = legacyByIdentity[key] ?: return existing
        val restored = legacy.copy(lyricSyncRevision = 0L).toSongItem()
        return existing.copy(
            matchedLyric = restored.matchedLyric,
            matchedTranslatedLyric = restored.matchedTranslatedLyric,
            matchedRomanizedLyric = restored.matchedRomanizedLyric,
            matchedLyricSource = restored.matchedLyricSource,
            matchedSongId = restored.matchedSongId,
            originalLyric = restored.originalLyric,
            originalTranslatedLyric = restored.originalTranslatedLyric,
            originalRomanizedLyric = restored.originalRomanizedLyric,
            lyricSyncEdited = null,
            lyricSyncRevision = 0L
        )
    }

    private fun localLyricState(song: SongItem, identity: SyncSong): SyncSong {
        return identity.copy(
            matchedLyric = song.matchedLyric,
            matchedTranslatedLyric = song.matchedTranslatedLyric,
            matchedRomanizedLyric = song.matchedRomanizedLyric,
            originalLyric = song.originalLyric,
            originalTranslatedLyric = song.originalTranslatedLyric,
            originalRomanizedLyric = song.originalRomanizedLyric,
            matchedLyricSource = song.matchedLyricSource?.name,
            matchedSongId = song.matchedSongId,
            lyricSyncEdited = song.lyricSyncEdited,
            lyricSyncRevision = song.lyricSyncRevision
        )
    }

    fun playlist(songs: List<SongItem>): List<SongItem> {
        if (byIdentity.isEmpty() && legacyByIdentity.isEmpty()) return songs
        var changed: MutableList<SongItem>? = null
        songs.forEachIndexed { index, existing ->
            val restored = song(existing)
            if (restored !== existing) {
                val result = changed ?: songs.toMutableList().also { changed = it }
                result[index] = restored
            }
        }
        return changed ?: songs
    }

    // 合并歌词可能遍历整张歌单，在进入主线程和队列锁之前完成
    fun preparePlaylists(
        active: List<SongItem>,
        shuffle: List<SongItem>?
    ): (List<SongItem>) -> List<SongItem> {
        val projected = playlist(active)
        val restore = shuffle?.let(::playlist)
        return { songs ->
            when {
                songs === active -> projected
                songs === shuffle && restore != null -> restore
                else -> playlist(songs)
            }
        }
    }

    fun restoredSnapshot(snapshot: RestoredPlayerStateSnapshot): RestoredPlayerStateSnapshot {
        val playlist = playlist(snapshot.playlist)
        val shuffleRestore = snapshot.shuffleRestorePlaylist?.let(::playlist)
        if (playlist === snapshot.playlist && shuffleRestore === snapshot.shuffleRestorePlaylist) return snapshot
        return snapshot.copy(playlist = playlist, shuffleRestorePlaylist = shuffleRestore)
    }
}

private fun playbackLyricIdentityKey(song: SongItem): String =
    song.remoteSourceIdentityOrNull()?.stableKey() ?: song.stableKey()

internal inline fun forEachPlaybackLyricTarget(
    current: SongItem?, active: List<SongItem>, shuffle: List<SongItem>?,
    visit: (SongItem) -> Unit
) {
    current?.let(visit)
    active.forEach(visit)
    shuffle?.forEach(visit)
}

internal fun playbackLyricIdentityKeys(
    current: SongItem?, active: List<SongItem>, shuffle: List<SongItem>?
): Set<String> = buildSet(active.size) {
    forEachPlaybackLyricTarget(current, active, shuffle) { add(playbackLyricIdentityKey(it)) }
}

internal class PlaybackLyricTargets(
    val current: SongItem?, val active: List<SongItem>, val shuffle: List<SongItem>?
) {
    fun hasSameReferences(other: PlaybackLyricTargets): Boolean =
        current === other.current && active === other.active && shuffle === other.shuffle
}

internal class PlaybackLyricRefresh {
    // 队列由播放层持有，这里只记住上次成功处理的快照，不能延长旧歌词的生命周期
    private class AppliedQueue(
        val versions: StateFlow<Long>,
        val version: Long,
        targets: PlaybackLyricTargets
    ) {
        private val active = WeakReference(targets.active)
        private val shuffle = targets.shuffle?.let { WeakReference(it) }

        fun covers(targets: PlaybackLyricTargets): Boolean {
            if (active.get() !== targets.active) return false
            if (targets.shuffle == null && shuffle != null) return false
            if (shuffle?.get() !== targets.shuffle) return false
            val current = targets.current ?: return true
            return targets.active.any { it === current }
        }
    }

    private var applied: AppliedQueue? = null

    suspend fun apply(
        versions: StateFlow<Long>,
        readTargets: suspend () -> PlaybackLyricTargets,
        readOverrides: suspend (Set<String>) -> List<SyncSong>,
        applyIfCurrent: suspend (PlaybackLyricTargets, PlaybackLyricOverrideProjection) -> Boolean
    ) {
        coroutineContext.ensureActive()
        val previous = applied
        val version = versions.value
        if (previous != null && previous.versions === versions && previous.version == version &&
            previous.covers(readTargets())
        ) return
        applied = null
        val targets = applyFilteredPlaybackLyricOverrides(
            readTargets = readTargets,
            identityKeys = { playbackLyricIdentityKeys(it.current, it.active, it.shuffle) },
            readOverrides = readOverrides,
            sameTargets = PlaybackLyricTargets::hasSameReferences,
            applyIfCurrent = applyIfCurrent
        )
        if (version == versions.value) applied = AppliedQueue(versions, version, targets)
    }
}

internal suspend fun <T> applyFilteredPlaybackLyricOverrides(
    readTargets: suspend () -> T,
    identityKeys: (T) -> Set<String>,
    readOverrides: suspend (Set<String>) -> List<SyncSong>,
    sameTargets: (T, T) -> Boolean = { first, second -> first === second },
    applyIfCurrent: suspend (T, PlaybackLyricOverrideProjection) -> Boolean
): T {
    while (true) {
        coroutineContext.ensureActive()
        val initial = readTargets()
        val requested = identityKeys(initial)
        val projection = PlaybackLyricOverrideProjection(readOverrides(requested))
        while (true) {
            coroutineContext.ensureActive()
            val current = readTargets()
            // 队列增加歌曲时重新读取，重排同一组歌曲只需重新确认目标快照
            if (!sameTargets(initial, current) && !requested.containsAll(identityKeys(current))) break
            if (applyIfCurrent(current, projection)) return current
        }
    }
}
