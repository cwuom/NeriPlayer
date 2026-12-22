package moe.ouom.neriplayer.data.local.playlist.persistence

import android.content.Context
import androidx.annotation.VisibleForTesting
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.database.maintenance.LegacyJsonCleanupRequests
import moe.ouom.neriplayer.data.local.database.store.LocalPlaylistPreviewAuthority
import moe.ouom.neriplayer.data.local.database.store.LocalPlaylistRoomShadowImportStatus
import moe.ouom.neriplayer.data.local.database.store.LocalPlaylistRoomStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistStateStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistStorage
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

internal class LocalPlaylistBootstrap(
    private val context: Context,
    private val state: LocalPlaylistStateStore,
    private val writePolicy: LocalPlaylistWritePolicy,
    private val storage: LocalPlaylistStorage,
    private val legacyStorage: LocalPlaylistLegacyStorage,
    private val roomStore: LocalPlaylistRoomStore?,
    private val outbox: LocalPlaylistOutbox
) {
    private val playlistCommitMutex = Mutex()
    private val initializationRetryMutex = Mutex()
    private val initialLoad = CompletableDeferred<Unit>()
    private val initializationScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    fun start(loadSynchronously: Boolean) {
        if (loadSynchronously) {
            completeInitialLoad()
        } else {
            initializationScope.launch {
                completeInitialLoad()
            }
        }
    }

    private fun completeInitialLoad() {
        try {
            runBlocking {
                playlistCommitMutex.withLock {
                    val started = System.nanoTime()
                    loadFromDisk()
                    logLoadedPlaylists(started)
                    writePolicy.clearInitialLoadFailure()
                    state.setInitializationReady(true)
                    initialLoad.complete(Unit)
                }
            }
        } catch (error: Exception) {
            NPLogger.e("LocalPlaylistRepo", "Failed to load playlists", error)
            writePolicy.recordInitialLoadFailure(error)
            state.setInitializationReady(false)
            initialLoad.complete(Unit)
            if (error is CancellationException) throw error
        }
    }

    private fun loadFromDisk() {
        val roomPrimary = readRoomPrimary()
        if (roomPrimary != null) {
            LegacyJsonCleanupRequests.schedule(context, "local-playlist-room-load")
            outbox.recoverPendingSyncMutation(
                committedDomainDigest = { LocalPlaylistRoomStore.domainDigest(roomPrimary) }
            )
            val normalizedRoomPrimary = normalizeRoomPrimaryPlaylists(context, roomPrimary)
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
            state.publishPlaylists(normalizedRoomPrimary)
            return
        }

        val loadResult = legacyStorage.readStoredPlaylists()
        if (writePolicy.roomStorageEnabled && roomStore != null && !loadResult.allowRoomPromotion) {
            throw IOException("Legacy playlist storage could not be verified for Room migration")
        }
        val committedPlaylists = loadResult.playlists
        val committedDomainDigest = LocalPlaylistRoomStore.domainDigest(committedPlaylists)
        outbox.recoverPendingSyncMutation { committedDomainDigest }

        var roomPromotedDuringLoad = false
        if (writePolicy.roomStorageEnabled && roomStore != null) {
            val activeRoomStore = roomStore
            val imported = runCatching {
                runBlocking {
                    activeRoomStore.importLegacyAndPromote(
                        playlists = committedPlaylists,
                        sourceDigest = committedDomainDigest
                    )
                }
            }.onFailure { error ->
                writePolicy.disableRoomStorage()
                NPLogger.e(
                    "LocalPlaylistRepo",
                    "Failed to promote legacy playlists to Room; JSON remains authoritative",
                    error
                )
            }.getOrNull()
            if (imported?.status == LocalPlaylistRoomShadowImportStatus.SKIPPED_NOT_EQUIVALENT) {
                writePolicy.disableRoomStorage()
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
                legacyStorage.persistToDisk(loadResult.playlists)
            }.onFailure { error ->
                NPLogger.e("LocalPlaylistRepo", "Failed to persist normalized playlists", error)
            }
        }
        state.publishPlaylists(loadResult.playlists)
    }

    private fun logLoadedPlaylists(startedNanos: Long) {
        val playlists = state.playlists.value
        NPLogger.i(
            "LocalPlaylistRepo",
            "Playlists loaded: ${(System.nanoTime() - startedNanos) / 1_000_000L} ms, roomEnabled=${writePolicy.roomStorageEnabled}, " +
                "playlists=${playlists.size}, songs=${playlists.sumOf { it.songs.size }}"
        )
    }

    private fun readRoomPrimary(): List<LocalPlaylist>? {
        if (!writePolicy.roomStorageEnabled || roomStore == null) {
            return null
        }
        val activeRoomStore = roomStore
        return runBlocking {
            activeRoomStore.readIfRoomPrimary()
        }
    }

    suspend fun awaitInitialized(): Boolean {
        initialLoad.await()
        if (writePolicy.initialLoadFailure == null) return true
        return withContext(Dispatchers.IO) {
            initializationRetryMutex.withLock {
                if (writePolicy.initialLoadFailure != null) {
                    completeInitialLoad()
                }
                currentCoroutineContext().ensureActive()
                writePolicy.initialLoadFailure == null
            }
        }
    }

    /** 首帧只读取当前歌单，权威状态仍由正常初始化流程提供 */
    suspend fun readFastPlaylist(playlistId: Long): LocalPlaylist? = withContext(Dispatchers.IO) {
        val authority = try {
            roomStore?.readFastPlaylistAuthority(playlistId)
                ?: LocalPlaylistPreviewAuthority.Unmigrated
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            NPLogger.w(
                "LocalPlaylistRepo",
                "Fast Room playlist preview unavailable: playlist=$playlistId",
                error
            )
            return@withContext null
        }
        if (authority is LocalPlaylistPreviewAuthority.RoomPrimary) {
            return@withContext authority.playlist
        }

        val primaryText = runCatching { storage.readPrimary() }
            .onFailure { error ->
                NPLogger.w(
                    "LocalPlaylistRepo",
                    "Fast legacy playlist preview unavailable: playlist=$playlistId",
                    error
                )
            }
            .getOrNull()
            ?: return@withContext null
        legacyStorage.parseFastPlaylistPreview(primaryText, playlistId)
    }

    suspend fun requireInitialized() {
        if (!awaitInitialized()) {
            throw IOException("Local playlist initialization failed", writePolicy.initialLoadFailure)
        }
    }

    suspend fun <T> commitPlaylistMutation(block: suspend () -> T): T {
        return withContext(Dispatchers.IO) {
            requireInitialized()
            playlistCommitMutex.lock()
            try {
                writePolicy.initialLoadFailure?.let { throw it }
                block()
            } finally {
                playlistCommitMutex.unlock()
            }
        }
    }

    @VisibleForTesting
    suspend fun <T> withPlaylistCommitLockForTest(block: suspend () -> T): T =
        playlistCommitMutex.withLock { block() }
}
