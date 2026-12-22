package moe.ouom.neriplayer.data.local.playlist.persistence

import android.content.Context
import com.google.gson.Gson
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.database.store.LocalPlaylistRoomStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistStateStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistStorage
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutation
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutationOutbox
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutationStore
import moe.ouom.neriplayer.data.sync.github.GitHubSyncWorker
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.sync.webdav.WebDavSyncWorker

internal class LocalPlaylistOutbox(
    private val context: Context,
    private val state: LocalPlaylistStateStore,
    private val writePolicy: LocalPlaylistWritePolicy,
    private val storage: LocalPlaylistStorage,
    private val roomStore: LocalPlaylistRoomStore?,
    private val gson: Gson,
    lazySyncStorage: Lazy<SecureTokenStorage>,
    lazySyncMutationStore: Lazy<LocalPlaylistSyncMutationStore>,
    private val autoSyncEnabled: Boolean,
    private val providedAutoSyncTrigger: (() -> Unit)?
) {
    private val syncStorage by lazySyncStorage
    private val syncMutationStore by lazySyncMutationStore

    fun recoverPendingSyncMutation(committedDomainDigest: () -> String): Boolean {
        try {
            runBlocking {
                flushPendingSyncMutation(committedDomainDigest)
            }
            return true
        } catch (error: Exception) {
            state.setSyncMutationPending(true)
            NPLogger.e("LocalPlaylistRepo", "Failed to replay playlist sync mutation", error)
            throw error
        }
    }

    suspend fun flushPendingSyncMutation(committedDomainDigest: () -> String): Boolean {
        state.setSyncMutationPending(true)
        val committedOutbox = readPendingSyncMutationOutbox(
            committedDomainDigest = committedDomainDigest,
            legacyPrimaryText = storage.readPrimary()
        )
        currentCoroutineContext().ensureActive()
        if (committedOutbox == null) {
            clearPendingSyncMutation()
            state.setSyncMutationPending(false)
            return false
        }
        return settlePendingSyncMutation(committedOutbox, triggerSync = false)
    }

    suspend fun preparePendingSyncMutationUpdate(
        currentDomainDigest: () -> String,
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

    /** 摘要要遍历整个曲库，只在确实有待确认的操作时才计算 */
    private suspend fun readPendingSyncMutationOutbox(
        committedDomainDigest: () -> String,
        legacyPrimaryText: String?
    ): LocalPlaylistSyncMutationOutbox? {
        try {
            currentCoroutineContext().ensureActive()
            // 歌单主存切回 JSON 后，先前写入 Room 的待确认操作仍由 Room 持有
            val roomOutbox = roomStore?.readPendingSyncMutationOutbox()
            if (roomOutbox != null) {
                return trimCommittedSyncMutationOutbox(
                    outbox = roomOutbox,
                    committedDomainDigest = committedDomainDigest(),
                    legacyPrimaryText = legacyPrimaryText
                )
            }
            val pendingText = storage.readPendingSyncMutation() ?: return null
            return decodeCommittedSyncMutationOutbox(
                text = pendingText,
                committedDomainDigest = committedDomainDigest(),
                legacyPrimaryText = legacyPrimaryText
            )
        } catch (error: Exception) {
            invalidatePendingSyncMutationBaseline(error)
            throw error
        }
    }

    fun invalidatePendingSyncMutationBaseline(error: Exception) {
        state.setSyncMutationPending(true)
        writePolicy.recordInitialLoadFailure(error)
        state.setInitializationReady(false)
    }

    suspend fun writePendingSyncMutation(outbox: LocalPlaylistSyncMutationOutbox?) {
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
            state.setSyncMutationPending(true)
            throw error
        }
    }

    private suspend fun clearPendingSyncMutation() {
        try {
            currentCoroutineContext().ensureActive()
            roomStore?.clearPendingSyncMutationOutbox()
            currentCoroutineContext().ensureActive()
            storage.clearPendingSyncMutation()
            currentCoroutineContext().ensureActive()
        } catch (error: Exception) {
            state.setSyncMutationPending(true)
            throw error
        }
    }

    suspend fun settlePendingSyncMutation(
        outbox: LocalPlaylistSyncMutationOutbox,
        triggerSync: Boolean
    ): Boolean {
        state.setSyncMutationPending(true)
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
            state.setSyncMutationPending(false)
            return hasSyncMutation
        } catch (error: Exception) {
            state.setSyncMutationPending(true)
            if (error is CancellationException) throw error
            throw IOException("Playlist saved but sync mutation is pending", error)
        }
    }

    fun scheduleAutoSync(): Boolean {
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
}
