package moe.ouom.neriplayer.data.local.playlist

import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryHint
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository.PlaylistLoadResult
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository.ParsedPlaylistCandidate
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.audioimport.localSongNewestFirstComparator
import moe.ouom.neriplayer.data.local.audioimport.localSongSourceModificationComparator
import moe.ouom.neriplayer.data.local.database.store.LocalPlaylistRoomShadowImportStatus
import moe.ouom.neriplayer.data.local.database.store.LocalPlaylistRoomStore
import moe.ouom.neriplayer.data.local.database.maintenance.LegacyJsonCleanupRequests
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.identity.toSyncableRemoteSongOrNull
import moe.ouom.neriplayer.data.sync.github.GitHubSyncWorker
import moe.ouom.neriplayer.data.model.sync.normalizedSyncCausalTokens
import moe.ouom.neriplayer.data.sync.webdav.WebDavSyncWorker
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.IOException
import java.io.StringReader
import java.security.MessageDigest

internal fun LocalPlaylistRepository.completeInitialLoad() {
    try {
        runBlocking {
            playlistCommitMutex.withLock {
                loadFromDisk()
                initialLoadFailure = null
                _initializationReadyFlow.value = true
                initialLoad.complete(Unit)
            }
        }
    } catch (error: Exception) {
        NPLogger.e("LocalPlaylistRepo", "Failed to load playlists", error)
        initialLoadFailure = error
        _initializationReadyFlow.value = false
        initialLoad.complete(Unit)
        if (error is CancellationException) throw error
    }
}

internal fun LocalPlaylistRepository.loadFromDisk() {
    val roomPrimary = readRoomPrimary()
    if (roomPrimary != null) {
        LegacyJsonCleanupRequests.schedule(context, "local-playlist-room-load")
        recoverPendingSyncMutation(
            committedDomainDigest = LocalPlaylistRoomStore.domainDigest(roomPrimary)
        )
        val normalizedRoomPrimary = normalizeRoomPrimaryPlaylists(roomPrimary)
        if (normalizedRoomPrimary != roomPrimary) {
            runCatching {
                runBlocking {
                    roomStore?.writeIncremental(
                        previous = roomPrimary,
                        next = normalizedRoomPrimary,
                        sourceDigest = LocalPlaylistRoomStore.domainDigest(normalizedRoomPrimary)
                    )
                }
            }.onFailure { error ->
                NPLogger.w(
                    "LocalPlaylistRepo",
                    "Failed to persist normalized Room playlists",
                    error
                )
            }
        }
        _playlists.value = normalizedRoomPrimary
        _playlistCount.value = normalizedRoomPrimary.size
        return
    }

    val loadResult = readStoredPlaylists()
    if (roomStorageEnabled && roomStore != null && !loadResult.allowRoomPromotion) {
        throw IOException("Legacy playlist storage could not be verified for Room migration")
    }
    val committedPlaylists = loadResult.playlists
    val committedDomainDigest = LocalPlaylistRoomStore.domainDigest(committedPlaylists)
    recoverPendingSyncMutation(committedDomainDigest)

    var roomPromotedDuringLoad = false
    if (roomStorageEnabled && roomStore != null) {
        val activeRoomStore = roomStore
        val imported = runCatching {
            runBlocking {
                activeRoomStore.importLegacyAndPromote(
                    playlists = committedPlaylists,
                    sourceDigest = committedDomainDigest
                )
            }
        }.onFailure { error ->
            roomStorageEnabled = false
            NPLogger.e(
                "LocalPlaylistRepo",
                "Failed to promote legacy playlists to Room; JSON remains authoritative",
                error
            )
        }.getOrNull()
        if (imported?.status == LocalPlaylistRoomShadowImportStatus.SKIPPED_NOT_EQUIVALENT) {
            roomStorageEnabled = false
            NPLogger.w(
                "LocalPlaylistRepo",
                "Room mapper is not equivalent; keep legacy playlist storage"
            )
        } else if (imported?.status == LocalPlaylistRoomShadowImportStatus.IMPORTED) {
            roomPromotedDuringLoad = true
            LegacyJsonCleanupRequests.schedule(context, "local-playlist-import")
        }
    }

    if (
        shouldRewriteLegacyPlaylistsAfterInitialLoad(
            migrationRequired = loadResult.migrationRequired,
            allowMigrationWrite = loadResult.allowMigrationWrite,
            roomPromotedDuringLoad = roomPromotedDuringLoad
        )
    ) {
        runCatching {
            persistToDisk(loadResult.playlists)
        }.onFailure { error ->
            NPLogger.e("LocalPlaylistRepo", "Failed to persist normalized playlists", error)
        }
    }
    _playlists.value = loadResult.playlists
    _playlistCount.value = loadResult.playlists.size
}

internal fun LocalPlaylistRepository.readRoomPrimary(): List<LocalPlaylist>? {
    if (!roomStorageEnabled || roomStore == null) {
        return null
    }
    val activeRoomStore = roomStore
    return runBlocking {
        activeRoomStore.readIfRoomPrimary()
    }
}

internal fun LocalPlaylistRepository.readStoredPlaylists(): PlaylistLoadResult {
    val primaryText = runCatching(storage::readPrimary).getOrElse { error ->
        NPLogger.e("LocalPlaylistRepo", "Failed to read primary playlist storage", error)
        preserveBackupOnNextWrite = true
        throw IOException("Legacy playlist primary storage is unreadable", error)
    }
    if (primaryText == null) {
        return recoverFromBackupOrEmpty(primaryWasCorrupt = false, allowEmptyMigrationWrite = true)
    }
    val primaryParsed = parsePlaylists(primaryText, "primary")
        ?: return recoverFromBackupOrEmpty(primaryWasCorrupt = true, allowEmptyMigrationWrite = false)
    return primaryParsed.toLoadResult(allowMigrationWrite = true)
}

private fun LocalPlaylistRepository.recoverFromBackupOrEmpty(
    primaryWasCorrupt: Boolean,
    allowEmptyMigrationWrite: Boolean
): PlaylistLoadResult {
    val recovered = recoverFromBackup(primaryWasCorrupt)
    if (recovered != null) return recovered
    val corruptPrimaryPreserved = primaryWasCorrupt && !corruptPrimaryNeedsQuarantine
    return emptyPlaylistLoadResult(allowEmptyMigrationWrite).copy(
        allowRoomPromotion = allowEmptyMigrationWrite || corruptPrimaryPreserved
    )
}

private fun LocalPlaylistRepository.ParsedPlaylistCandidate.toLoadResult(
    allowMigrationWrite: Boolean
): PlaylistLoadResult {
    return PlaylistLoadResult(
        playlists = normalized,
        migrationRequired = normalized != decoded,
        allowMigrationWrite = allowMigrationWrite
    )
}

internal fun LocalPlaylistRepository.emptyPlaylistLoadResult(allowMigrationWrite: Boolean): PlaylistLoadResult {
    val normalized = normalizePlaylistOrder(emptyList())
    return PlaylistLoadResult(
        playlists = normalized,
        migrationRequired = normalized.isNotEmpty(),
        allowMigrationWrite = allowMigrationWrite
    )
}

internal fun LocalPlaylistRepository.recoverFromBackup(primaryWasCorrupt: Boolean): PlaylistLoadResult? {
    val backupText = readPlaylistBackupText()
    val backupParsed = backupText?.let { parsePlaylists(it, "backup") }
    if (backupText != null && backupParsed == null) {
        replaceBackupOnNextWrite = true
    }
    val primaryReadyForRestore = !primaryWasCorrupt || quarantineCorruptPrimaryForRestore()
    if (backupParsed == null) {
        return null
    }
    val repairSucceeded = primaryReadyForRestore && restorePlaylistBackup(backupText)
    return backupParsed.toLoadResult(allowMigrationWrite = repairSucceeded)
}

private fun LocalPlaylistRepository.readPlaylistBackupText(): String? {
    return runCatching(storage::readBackup)
        .onFailure { error -> NPLogger.e("LocalPlaylistRepo", "Failed to read playlist backup", error) }
        .getOrThrow()
}

private fun LocalPlaylistRepository.quarantineCorruptPrimaryForRestore(): Boolean {
    corruptPrimaryNeedsQuarantine = true
    return quarantineCorruptPrimary()
}

private fun LocalPlaylistRepository.restorePlaylistBackup(backupText: String): Boolean {
    return runCatching {
        storage.commit(backupText, rotateBackup = false)
    }.onFailure { error ->
        preserveBackupOnNextWrite = true
        NPLogger.e("LocalPlaylistRepo", "Failed to restore playlist backup", error)
    }.isSuccess
}

internal fun LocalPlaylistRepository.quarantineCorruptPrimary(): Boolean {
    return runCatching(storage::quarantinePrimary)
        .onSuccess { quarantine ->
            corruptPrimaryNeedsQuarantine = false
            if (quarantine != null) {
                NPLogger.w(
                    "LocalPlaylistRepo",
                    "Quarantined corrupt playlist storage: ${quarantine.name}"
                )
            }
        }
        .onFailure { error ->
            preserveBackupOnNextWrite = true
            NPLogger.e("LocalPlaylistRepo", "Failed to quarantine corrupt playlists", error)
        }
        .isSuccess
}

internal fun LocalPlaylistRepository.parsePlaylists(text: String, source: String): ParsedPlaylistCandidate? {
    return runCatching {
        validateLocalPlaylistJson(text, source)
        val type = object : TypeToken<List<LocalPlaylist>>() {}.type
        val decoded = requireNotNull(gson.fromJson<List<LocalPlaylist>>(text, type)) {
            "Playlist $source contains JSON null"
        }
        ParsedPlaylistCandidate(
            decoded = decoded,
            normalized = normalizePlaylistOrder(decoded)
        )
    }.onFailure { error ->
        NPLogger.e("LocalPlaylistRepo", "Failed to parse $source playlists", error)
    }.getOrNull()
}

internal fun LocalPlaylistRepository.parseFastPlaylistPreview(text: String, playlistId: Long): LocalPlaylist? {
    return runCatching {
        JsonReader(StringReader(text)).use { reader ->
            reader.beginArray()
            while (reader.hasNext()) {
                if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                    reader.skipValue()
                    continue
                }
                reader.beginObject()
                var candidateId: Long? = null
                var targetObject: JsonObject? = null
                val fieldsBeforeId = LinkedHashMap<String, com.google.gson.JsonElement>()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (name == "id" && reader.peek() == JsonToken.NUMBER) {
                        candidateId = reader.nextLong()
                        if (candidateId == playlistId) {
                            targetObject = JsonObject().apply {
                                addProperty("id", candidateId)
                                fieldsBeforeId.forEach { (key, value) -> add(key, value) }
                            }
                        } else {
                            fieldsBeforeId.clear()
                        }
                        continue
                    }
                    if (candidateId == playlistId) {
                        targetObject?.add(name, JsonParser.parseReader(reader))
                    } else if (candidateId == null) {
                        fieldsBeforeId[name] = JsonParser.parseReader(reader)
                    } else {
                        reader.skipValue()
                    }
                }
                reader.endObject()
                if (candidateId == playlistId && targetObject != null) {
                    val playlist = gson.fromJson(targetObject, LocalPlaylist::class.java)
                    return@use playlist.copy(
                    songs = playlist.songs
                        .filterNotNull()
                        .toMutableList()
                    )
                }
            }
            reader.endArray()
            null
        }
    }.onFailure { error ->
        NPLogger.w(
            "LocalPlaylistRepo",
            "Failed to parse fast playlist preview: ${error.message}"
        )
    }.getOrNull()
}

internal fun LocalPlaylistRepository.migratePlaylistSongOrder(playlists: List<LocalPlaylist>): List<LocalPlaylist> {
    if (playlists.isEmpty()) return playlists

    var changed = false
    val migrated = playlists.map { playlist ->
        if (playlist.songOrderVersion >= DISPLAY_ORDER_SONG_ORDER_VERSION) {
            val displaySongs = sortSongsForDisplay(playlist, playlist.songs)
            if (displaySongs == playlist.songs) {
                playlist
            } else {
                changed = true
                playlist.copy(songs = displaySongs)
            }
        } else {
            changed = true
            playlist.copy(
                songs = migrateLegacySongsToDisplayOrder(
                    playlist.songs,
                    playlist.modifiedAt,
                    preserveLogicalCreatedAt = isLocalFilesPlaylist(
                        playlist.id,
                        playlist.name
                    )
                ),
                songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
            )
        }
    }
    return if (changed) migrated else playlists
}

internal fun LocalPlaylistRepository.normalizePlaylistOrder(playlists: List<LocalPlaylist>): List<LocalPlaylist> {
    val normalizedRemoteSources = normalizeRemoteSourcePlaylistEntries(playlists)
    val normalizedMemberships = normalizeSongMembershipTokens(normalizedRemoteSources)
    val migrated = migratePlaylistSongOrder(normalizedMemberships)
    return migratePlaylistSongOrder(
        normalizeSongMembershipTokens(normalizePlaylists(migrated))
    )
}

internal fun LocalPlaylistRepository.normalizeRoomPrimaryPlaylists(
    playlists: List<LocalPlaylist>
): List<LocalPlaylist> {
    var changed = false
    val normalized = playlists.map { playlist ->
        if (FavoritesPlaylist.isSystemPlaylist(playlist, context)) {
            val songs = FavoritesPlaylist.mergedSongs(listOf(playlist))
            if (songs == playlist.songs) {
                playlist
            } else {
                changed = true
                playlist.copy(songs = songs)
            }
        } else if (isLocalFilesPlaylist(playlist.id, playlist.name) &&
            playlist.customCoverUrl != null
        ) {
            changed = true
            playlist.copy(customCoverUrl = null)
        } else {
            playlist
        }
    }
    return if (changed) normalized else playlists
}

internal fun LocalPlaylistRepository.normalizeRemoteSourcePlaylistEntries(
    playlists: List<LocalPlaylist>
): List<LocalPlaylist> {
    var changed = false
    val normalized = playlists.map { playlist ->
        if (isLocalFilesPlaylist(playlist.id, playlist.name)) {
            playlist
        } else {
            val projectedSongs = projectRemoteSourcePlaylistEntries(playlist.songs)
            if (projectedSongs == playlist.songs) {
                playlist
            } else {
                changed = true
                playlist.copy(songs = projectedSongs)
            }
        }
    }
    return if (changed) normalized else playlists
}

internal fun LocalPlaylistRepository.normalizeSongMembershipTokens(
    playlists: List<LocalPlaylist>
): List<LocalPlaylist> {
    var changed = false
    val normalized = playlists.map { playlist ->
        var playlistChanged = false
        val songs = playlist.songs.mapTo(mutableListOf()) { song ->
            val normalizedTokens = song.syncMembershipTokens.normalizedSyncCausalTokens()
            if (normalizedTokens == song.syncMembershipTokens) {
                song
            } else {
                changed = true
                playlistChanged = true
                song.copy(syncMembershipTokens = normalizedTokens)
            }
        }
        if (playlistChanged) playlist.copy(songs = songs) else playlist
    }
    return if (changed) normalized else playlists
}

internal fun LocalPlaylistRepository.migrateLegacySongsToDisplayOrder(
    songs: List<SongItem>,
    playlistModifiedAt: Long,
    preserveLogicalCreatedAt: Boolean = false
): MutableList<SongItem> {
    if (songs.isEmpty()) return mutableListOf()

    if (preserveLogicalCreatedAt && songs.any { it.logicalCreatedAtMs != null }) {
        return songs.sortedWith(localSongNewestFirstComparator())
            .toMutableList()
    }

    val newestAddedAt = maxOf(
        System.currentTimeMillis(),
        playlistModifiedAt,
        songs.maxOfOrNull { it.addedAt } ?: 0L
    )
    return songs
        .asReversed()
        .mapIndexed { index, song ->
            val displayAddedAt = (newestAddedAt - index).coerceAtLeast(1L)
            song.copy(addedAt = displayAddedAt)
        }
        .toMutableList()
}

internal fun LocalPlaylistRepository.sortSongsByAddedAtForDisplay(songs: List<SongItem>): MutableList<SongItem> {
    if (songs.size < 2) return songs.toMutableList()
    return songs
        .withIndex()
        .sortedWith(
            compareByDescending<IndexedValue<SongItem>> { it.value.addedAt }
                .thenBy { it.index }
        )
        .mapTo(mutableListOf()) { it.value }
}

internal fun LocalPlaylistRepository.sortSongsForDisplay(
    playlist: LocalPlaylist,
    songs: List<SongItem>
): MutableList<SongItem> {
    return if (isLocalFilesPlaylist(playlist.id, playlist.name)) {
        // 当前版本的列表顺序就是用户可见顺序，创建时间只用于首次
        // 导入和旧数据迁移，加载时再次排序会覆盖用户手动拖动
        songs.toMutableList()
    } else {
        sortSongsByAddedAtForDisplay(songs)
    }
}

internal fun LocalPlaylistRepository.persistToDisk(playlists: List<LocalPlaylist>, serialized: String = gson.toJson(playlists)) {
    if (corruptPrimaryNeedsQuarantine && !quarantineCorruptPrimary()) {
        throw IOException("Corrupt playlist storage could not be quarantined")
    }
    storage.commit(
        text = serialized,
        rotateBackup = !preserveBackupOnNextWrite,
        replaceBackupWithCommittedPrimary = replaceBackupOnNextWrite
    )
    preserveBackupOnNextWrite = false
    replaceBackupOnNextWrite = false
}

internal suspend fun <T> LocalPlaylistRepository.commitPlaylistMutation(block: suspend () -> T): T {
    return withContext(Dispatchers.IO) {
        requireInitialized()
        playlistCommitMutex.lock()
        try {
            initialLoadFailure?.let { throw it }
            block()
        } finally {
            playlistCommitMutex.unlock()
        }
    }
}

internal suspend fun LocalPlaylistRepository.publishLocked(
    playlists: List<LocalPlaylist>,
    triggerSync: Boolean = true,
    syncMutation: LocalPlaylistSyncMutation = LocalPlaylistSyncMutation(),
    markLocalMutation: Boolean = triggerSync
) {
    val normalized = normalizePlaylistOrder(playlists)
    val stateChanged = normalized != _playlists.value
    if (markLocalMutation) {
        // 先确认用户意图，让已经捕获的同步结果在墓碑确认失败时也失效
        syncMutationStore.markSyncMutation()
    }
    if (!stateChanged && syncMutation.isEmpty) {
        if (triggerSync && autoSyncEnabled) {
            scheduleAutoSync()
        }
        return
    }

    val currentDomainDigest = LocalPlaylistRoomStore.domainDigest(_playlists.value)
    val nextDomainDigest = LocalPlaylistRoomStore.domainDigest(normalized)
    val legacyPrimaryText = if (!roomStorageEnabled) {
        storage.readPrimary()
    } else {
        null
    }
    val roomWasEnabledBeforeOutbox = roomStorageEnabled
    val pendingOutbox = try {
        val prepared = preparePendingSyncMutationUpdate(
            currentDomainDigest = currentDomainDigest,
            legacyPrimaryText = legacyPrimaryText,
            nextDomainDigest = nextDomainDigest,
            syncMutation = syncMutation
        )
        if (prepared != null || !syncMutation.isEmpty) {
            writePendingSyncMutation(prepared)
        }
        prepared
    } catch (error: Exception) {
        if (roomWasEnabledBeforeOutbox) roomStorageEnabled = true
        throw error
    }
    var committedToRoom = false
    var roomFallbackRequired = roomWasEnabledBeforeOutbox && !roomStorageEnabled
    if (stateChanged && roomStorageEnabled && roomStore != null) {
        val activeRoomStore = roomStore
        runCatching {
            activeRoomStore.writeIncremental(
                previous = _playlists.value,
                next = normalized,
                sourceDigest = nextDomainDigest
            )
        }.onSuccess {
            committedToRoom = true
        }.onFailure { error ->
            if (error is CancellationException) {
                invalidatePendingSyncMutationBaseline(error)
                throw error
            }
            roomFallbackRequired = true
            roomStorageEnabled = false
            NPLogger.e(
                "LocalPlaylistRepo",
                "Room playlist commit failed; falling back to legacy JSON",
                error
            )
        }
    }
    if (stateChanged && !committedToRoom) {
        persistLegacyPlaylistFallback(normalized, nextDomainDigest, roomFallbackRequired)
    }
    if (stateChanged) {
        val previous = _playlists.value
        _playlists.value = normalized
        _playlistCount.value = normalized.size
        // 记录本机操作和云同步合并；元数据自动补全这类后台整理不进记录
        val hint = currentCoroutineContext()[LocalPlaylistHistoryHint]
        if (markLocalMutation || hint?.fromSync == true) {
            history?.record(
                before = previous,
                after = normalized,
                hint = hint,
                displayName = ::historyDisplayName
            )
        }
    }
    if (pendingOutbox != null) {
        val settled = runCatching {
            settlePendingSyncMutation(pendingOutbox, triggerSync)
        }.onFailure { error ->
            if (error is CancellationException) throw error
            _syncMutationPending.value = true
            NPLogger.e(
                "LocalPlaylistRepo",
                "Playlist saved; sync mutation will be retried",
                error
            )
        }.isSuccess
        if (!settled) return
    } else if (triggerSync && autoSyncEnabled) {
        scheduleAutoSync()
    }
}

private suspend fun LocalPlaylistRepository.persistLegacyPlaylistFallback(
    playlists: List<LocalPlaylist>,
    domainDigest: String,
    roomFallbackRequired: Boolean
) {
    try {
        if (roomFallbackRequired) {
            requireNotNull(roomStore).commitLegacyFallback(domainDigest) { persistToDisk(playlists) }
        } else {
            persistToDisk(playlists)
        }
    } catch (error: Exception) {
        // 主存切换未提交时 Room 仍是权威来源，重试必须再次确认切换
        if (roomFallbackRequired) roomStorageEnabled = true
        invalidatePendingSyncMutationBaseline(error)
        throw error
    }
}

internal fun LocalPlaylistRepository.recoverPendingSyncMutation(committedDomainDigest: String): Boolean {
    try {
        runBlocking {
            flushPendingSyncMutation(committedDomainDigest)
        }
        return true
    } catch (error: Exception) {
        _syncMutationPending.value = true
        NPLogger.e("LocalPlaylistRepo", "Failed to replay playlist sync mutation", error)
        throw error
    }
}

internal suspend fun LocalPlaylistRepository.flushPendingSyncMutation(committedDomainDigest: String): Boolean {
    _syncMutationPending.value = true
    val committedOutbox = readPendingSyncMutationOutbox(
        committedDomainDigest = committedDomainDigest,
        legacyPrimaryText = storage.readPrimary()
    )
    currentCoroutineContext().ensureActive()
    if (committedOutbox == null) {
        clearPendingSyncMutation()
        _syncMutationPending.value = false
        return false
    }
    return settlePendingSyncMutation(committedOutbox, triggerSync = false)
}

internal suspend fun LocalPlaylistRepository.preparePendingSyncMutationUpdate(
    currentDomainDigest: String,
    legacyPrimaryText: String?,
    nextDomainDigest: String,
    syncMutation: LocalPlaylistSyncMutation
): LocalPlaylistSyncMutationOutbox? {
    val committedMutations = readPendingSyncMutationOutbox(
        committedDomainDigest = currentDomainDigest,
        legacyPrimaryText = legacyPrimaryText
    )
        ?.mutations
        .orEmpty()
    if (committedMutations.isEmpty() && syncMutation.isEmpty) {
        return null
    }

    val nextMutation = syncMutation.withExpectedPrimaryDigest(nextDomainDigest)
    return LocalPlaylistSyncMutationOutbox(committedMutations + nextMutation)
}

internal fun LocalPlaylistRepository.decodeCommittedSyncMutationOutbox(
    text: String,
    committedDomainDigest: String,
    legacyPrimaryText: String?
): LocalPlaylistSyncMutationOutbox? {
    val outbox = decodeLocalPlaylistSyncMutationOutbox(text)
    return trimCommittedSyncMutationOutbox(
        outbox = outbox,
        committedDomainDigest = committedDomainDigest,
        legacyPrimaryText = legacyPrimaryText
    )
}

internal fun LocalPlaylistRepository.trimCommittedSyncMutationOutbox(
    outbox: LocalPlaylistSyncMutationOutbox,
    committedDomainDigest: String,
    legacyPrimaryText: String?
): LocalPlaylistSyncMutationOutbox? {
    if (outbox.mutations.isEmpty()) return null
    val legacyDigest = legacyPrimaryText?.let(::primaryDigest)
    val committedIndex = outbox.mutations.indexOfLast { mutation ->
        mutation.expectedPrimaryDigest == committedDomainDigest ||
            (legacyDigest != null && mutation.expectedPrimaryDigest == legacyDigest)
    }
    if (committedIndex < 0) return null
    return LocalPlaylistSyncMutationOutbox(
        mutations = outbox.mutations.take(committedIndex + 1)
    )
}

internal suspend fun LocalPlaylistRepository.readPendingSyncMutationOutbox(
    committedDomainDigest: String,
    legacyPrimaryText: String?
): LocalPlaylistSyncMutationOutbox? {
    try {
        currentCoroutineContext().ensureActive()
        // 歌单主存切回 JSON 后，先前写入 Room 的待确认操作仍由 Room 持有
        val roomOutbox = roomStore?.readPendingSyncMutationOutbox()
        if (roomOutbox != null) {
            return trimCommittedSyncMutationOutbox(
                outbox = roomOutbox,
                committedDomainDigest = committedDomainDigest,
                legacyPrimaryText = legacyPrimaryText
            )
        }
        val pendingText = storage.readPendingSyncMutation() ?: return null
        return decodeCommittedSyncMutationOutbox(
            text = pendingText,
            committedDomainDigest = committedDomainDigest,
            legacyPrimaryText = legacyPrimaryText
        )
    } catch (error: Exception) {
        invalidatePendingSyncMutationBaseline(error)
        throw error
    }
}

private fun LocalPlaylistRepository.invalidatePendingSyncMutationBaseline(error: Exception) {
    _syncMutationPending.value = true
    initialLoadFailure = error
    _initializationReadyFlow.value = false
}

internal suspend fun LocalPlaylistRepository.writePendingSyncMutation(outbox: LocalPlaylistSyncMutationOutbox?) {
    try {
        currentCoroutineContext().ensureActive()
        val activeRoomStore = roomStore
        when {
            outbox == null -> clearPendingSyncMutation()
            activeRoomStore != null -> {
                activeRoomStore.writePendingSyncMutationOutbox(outbox)
            }
            else -> storage.writePendingSyncMutation(gson.toJson(outbox))
        }
        currentCoroutineContext().ensureActive()
    } catch (error: Exception) {
        _syncMutationPending.value = true
        throw error
    }
}

internal suspend fun LocalPlaylistRepository.clearPendingSyncMutation() {
    try {
        currentCoroutineContext().ensureActive()
        roomStore?.clearPendingSyncMutationOutbox()
        currentCoroutineContext().ensureActive()
        storage.clearPendingSyncMutation()
        currentCoroutineContext().ensureActive()
    } catch (error: Exception) {
        _syncMutationPending.value = true
        throw error
    }
}

internal suspend fun LocalPlaylistRepository.settlePendingSyncMutation(
    outbox: LocalPlaylistSyncMutationOutbox,
    triggerSync: Boolean
): Boolean {
    _syncMutationPending.value = true
    val hasSyncMutation = outbox.mutations.any { mutation -> !mutation.isEmpty }
    try {
        outbox.mutations.forEach { mutation ->
            currentCoroutineContext().ensureActive()
            if (!mutation.isEmpty) {
                syncMutationStore.applyAndMarkMutation(mutation)
            }
        }
        currentCoroutineContext().ensureActive()
        if ((triggerSync || hasSyncMutation) && autoSyncEnabled && !scheduleAutoSync()) {
            throw IOException("Failed to schedule playlist sync mutation")
        }
        clearPendingSyncMutation()
        _syncMutationPending.value = false
        return hasSyncMutation
    } catch (error: Exception) {
        _syncMutationPending.value = true
        if (error is CancellationException) throw error
        throw IOException("Playlist saved but sync mutation is pending", error)
    }
}

internal fun LocalPlaylistRepository.primaryDigest(text: String): String {
    return MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

internal fun LocalPlaylistRepository.scheduleAutoSync(): Boolean {
    return try {
        val autoSyncTrigger = providedAutoSyncTrigger
        if (autoSyncTrigger != null) {
            autoSyncTrigger()
        } else {
            if (!syncStorage.isAutoSyncEnabled()) {
                NPLogger.d("LocalPlaylistRepo", "Auto sync disabled, skip")
            }
            GitHubSyncWorker.scheduleDelayedSync(context, triggerByUserAction = false)
            WebDavSyncWorker.scheduleDelayedSync(context, triggerByUserAction = false)
        }
        true
    } catch (e: Exception) {
        NPLogger.e("LocalPlaylistRepo", "Failed to schedule sync", e)
        false
    }
}

/** [reservedNames] 是同一批次里已经分配出去、还没写入的名字（小写），批量恢复时避免彼此重名 */
internal fun LocalPlaylistRepository.sanitizePlaylistName(
    name: String,
    excludedPlaylistId: Long? = null,
    reservedNames: Set<String> = emptySet()
): String {
    val defaultName = context.getString(CoreCommonR.string.playlist_create)
    // 限制歌单名长度，保证重名处理时也不会超出最大字数
    val base = name.trim().ifBlank { defaultName }.take(LocalPlaylistRepository.MAX_PLAYLIST_NAME_LENGTH)
    val occupiedNames = _playlists.value
        .asSequence()
        .filter { playlist -> excludedPlaylistId == null || playlist.id != excludedPlaylistId }
        .map { it.name.lowercase() }
        .toSet() + reservedNames

    var candidate = base
    var index = 2
    while (
        SystemLocalPlaylists.matchesReservedName(candidate, context) ||
        candidate.lowercase() in occupiedNames
    ) {
        val suffix = "_$index"
        val allowed = (LocalPlaylistRepository.MAX_PLAYLIST_NAME_LENGTH - suffix.length).coerceAtLeast(0)
        candidate = (base.take(allowed) + suffix).take(LocalPlaylistRepository.MAX_PLAYLIST_NAME_LENGTH)
        index++
    }
    return candidate
}

internal fun LocalPlaylistRepository.projectRemoteSourcePlaylistEntries(
    songs: List<SongItem>
): MutableList<SongItem> {
    return songs.mapTo(mutableListOf()) { song ->
        if (song.validExplicitLocalSourceReference() != null) song
        else song.toSyncableRemoteSongOrNull(context) ?: song
    }
}

internal fun LocalPlaylistRepository.stampSongsForPlaylistInsert(
    songs: List<SongItem>,
    addedAt: Long,
    preserveScannedSourceAddedAt: Boolean = false
): List<SongItem> {
    if (songs.isEmpty()) return emptyList()

    // 新批次排在旧批次前，批次内部保留来源文件修改时间顺序
    val songsForInsert = if (
        songs.size > 1 && songs.any { LocalSongSupport.isLocalSong(it, context) }
    ) {
        songs.sortedWith(localSongSourceModificationComparator())
    } else {
        songs
    }

    val membershipTokens = syncMutationStore.nextSyncCausalTokens(songsForInsert.size)
    check(membershipTokens.size == songsForInsert.size) {
        "Expected ${songsForInsert.size} sync membership tokens, got ${membershipTokens.size}"
    }
    return songsForInsert.mapIndexed { index, song ->
        val membershipAddedAt = (addedAt - index).coerceAtLeast(1L)
        song.copy(
            // membership 时间记录 NeriPlayer 导入歌曲的时刻
            addedAt = resolvePlaylistSongAddedAt(
                song = song,
                membershipAddedAt = addedAt,
                index = index,
                preserveScannedSourceAddedAt = preserveScannedSourceAddedAt
            ),
            membershipAddedAtMs = membershipAddedAt,
            syncMembershipTokens = listOf(membershipTokens[index])
        )
    }
}

/** 系统歌单在记录里用当前语言的名字，切换语言后旧记录仍显示存储时的名字 */
internal fun LocalPlaylistRepository.historyDisplayName(playlist: LocalPlaylist): String = when {
    FavoritesPlaylist.isSystemPlaylist(playlist, context) -> context.getString(CoreCommonR.string.favorite_my_music)
    LocalFilesPlaylist.isSystemPlaylist(playlist, context) -> context.getString(CoreCommonR.string.local_files)
    else -> playlist.name
}
