package moe.ouom.neriplayer.core.player.persistence

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicReference
import moe.ouom.neriplayer.data.model.playback.PersistedState

internal class PlaybackStateWriter(
    private val buildQueueState: (PlaybackStatePersistenceSnapshot) -> PersistedState = { it.toPersistedState() }
) {
    private sealed interface Confirmation {
        class Unconfirmed : Confirmation
        /** [queueWritten] 是上次写队列那几行时的现场，之后可能只写过进度 */
        data class Room(
            val snapshot: PlaybackStatePersistenceSnapshot,
            val shuffleRestoreIndex: Int?,
            val queueWritten: PlaybackStatePersistenceSnapshot
        ) : Confirmation
        data object Legacy : Confirmation
    }

    private val confirmation = AtomicReference<Confirmation>(Confirmation.Unconfirmed())

    fun invalidate() {
        confirmation.set(Confirmation.Unconfirmed())
    }

    // 由保存协调器串行调用，失效操作可以来自播放器线程
    suspend fun write(
        snapshot: PlaybackStatePersistenceSnapshot,
        roomStore: PlaybackQueueStateStore,
        legacyStore: PlaybackQueueLegacyStore,
        onRoomFailure: (Throwable) -> Unit = {}
    ): PlaybackQueuePersistTarget {
        val previous = confirmation.get()
        val confirmed = previous as? Confirmation.Room
        val write = snapshot.writeAfter(confirmed?.snapshot)
        if (write == PlaybackStateWrite.NONE) return PlaybackQueuePersistTarget.NONE
        val queueWritten = confirmed?.queueWritten?.takeIf { write == PlaybackStateWrite.UPDATE_PLAYBACK } ?: snapshot

        try {
            val restoreIndex = if (confirmed != null && snapshot.sameRestoreSelection(confirmed.snapshot)) {
                confirmed.shuffleRestoreIndex
            } else {
                snapshot.shuffleRestoreIndex
            }
            val target = persistPlaybackQueueWithRoomFallback(
                roomStore = roomStore,
                legacyStore = legacyStore,
                queueState = null,
                playbackState = snapshot.playback,
                shuffleRestoreIndex = restoreIndex,
                shouldWriteQueueState = write != PlaybackStateWrite.UPDATE_PLAYBACK,
                shouldWritePlaybackState = true,
                onRoomFailure = onRoomFailure,
                changedSongs = confirmed?.queueWritten?.takeIf { write == PlaybackStateWrite.REPLACE_QUEUE }?.let(snapshot::changedSongsSince),
                queueStateProvider = if (write == PlaybackStateWrite.CLEAR) null else { { buildQueueState(snapshot) } }
            )
            currentCoroutineContext().ensureActive()
            val next = when (target) {
                PlaybackQueuePersistTarget.ROOM -> Confirmation.Room(snapshot, restoreIndex, queueWritten)
                PlaybackQueuePersistTarget.LEGACY_JSON -> Confirmation.Legacy
                PlaybackQueuePersistTarget.NONE -> previous
            }
            // 写盘期间发生失效时，旧写入不能重新确认已经过期的基线
            confirmation.compareAndSet(previous, next)
            return target
        } catch (error: Exception) {
            confirmation.compareAndSet(previous, Confirmation.Unconfirmed())
            throw error
        }
    }
}
