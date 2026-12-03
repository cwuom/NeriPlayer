@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.persistence

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.heartbeat.releaseHeartbeatOwnership
import moe.ouom.neriplayer.core.player.playback.playAtIndex
import moe.ouom.neriplayer.core.player.queue.policy.buildPlayerQueueDisplayState
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueDisplayState
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.RemovedQueuePlaybackAction
import moe.ouom.neriplayer.data.model.SongItem

internal fun PlayerManager.currentQueueDisplaySnapshotImpl(): PlayerQueueDisplayState {
    val snapshot = currentQueueSnapshot()
    val display = buildPlayerQueueDisplayState(
        playlist = snapshot.playlist,
        currentIndex = snapshot.currentIndex
    )
    return display.copy(items = display.items.map { item ->
        item.copy(occurrenceId = LanPlayerQueueBinding.occurrenceId(item.queueIndex, item.song))
    })
}

internal fun PlayerManager.replaceCurrentInQueueAndPlayImpl(
    song: SongItem,
    commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
    bypassLoudVolumeWarning: Boolean = false
) {
    ensureInitialized()
    if (!initialized) return
    replaceCurrentWithReadyPlayer(song, commandSource, bypassLoudVolumeWarning)
}

private fun PlayerManager.replaceCurrentWithReadyPlayer(
    song: SongItem,
    source: PlaybackCommandSource,
    bypassWarning: Boolean,
) {
    if (currentQueueSnapshot().currentIndex < 0) {
        NPLogger.d(
            "NERI-PlayerManager",
            "replaceCurrentInQueueAndPlay(): queue empty, fallback to playPlaylist, song=${song.name}/${song.id}"
        )
        playPlaylist(listOf(song), 0, source)
        return
    }
    replaceCurrentIfRoomAllowed(song, source, bypassWarning)
}

private fun PlayerManager.replaceCurrentIfRoomAllowed(
    song: SongItem,
    source: PlaybackCommandSource,
    bypassWarning: Boolean,
) {
    if (LanPlayerQueueBinding.replaceCurrent(song, source)) return
    if (shouldBlockLocalRoomControl(source)) return
    replaceCurrentIfSongAllowed(song, source, bypassWarning)
}

private fun PlayerManager.replaceCurrentIfSongAllowed(
    song: SongItem,
    source: PlaybackCommandSource,
    bypassWarning: Boolean,
) {
    if (shouldBlockLocalSongSwitch(song, source)) return
    replaceCurrentAfterLoudnessGate(song, source, bypassWarning)
}

private fun PlayerManager.replaceCurrentAfterLoudnessGate(
    song: SongItem,
    source: PlaybackCommandSource,
    bypassWarning: Boolean,
) {
    if (requestUsbExclusiveLoudPlaybackConfirmation(
            commandSource = source,
            bypassWarning = bypassWarning,
            continuePlayback = {
                replaceCurrentInQueueAndPlayImpl(
                    song = song,
                    commandSource = source,
                    bypassLoudVolumeWarning = true
                )
            }
        )
    ) {
        return
    }
    applyCurrentReplacement(song, source)
}

private fun PlayerManager.applyCurrentReplacement(song: SongItem, source: PlaybackCommandSource) {
    var existingIndex = -1
    val updatedQueue = updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
        val planned = queueEdits.replaceCurrent(snapshot, song) ?: return@updateCurrentQueue null
        existingIndex = planned.existingIndex
        planned.queue
    } ?: return
    // 从搜索、百科等入口点播的歌是用户自己选的，关心动时不能当心动歌删掉
    releaseHeartbeatOwnership(song)
    playbackResume.allowAutoResumeForSession()
    playbackAttempt.resetPlayFailures()

    NPLogger.d(
        "NERI-PlayerManager",
        "replaceCurrentInQueueAndPlay(): song=${song.name}/${song.id}, existingIndex=$existingIndex, targetIndex=${updatedQueue.currentIndex}, queueSize=${updatedQueue.playlist.size}, source=$source, stack=[${debugStackHint()}]"
    )
    playAtIndex(updatedQueue.currentIndex, commandSource = source)
    emitPlaybackCommand(
        type = "PLAY_FROM_QUEUE",
        source = source,
        queue = updatedQueue.playlist,
        currentIndex = updatedQueue.currentIndex,
        positionMs = playbackPositionFlow.value
    )
}

internal fun PlayerManager.moveQueueItemImpl(fromIndex: Int, toIndex: Int) {
    ensureInitialized()
    if (!initialized) return
    moveQueueIfRoomAllowed(fromIndex, toIndex)
}

internal fun PlayerManager.moveRoomQueueEntryImpl(targetId: String, anchorId: String?, placement: String): Boolean {
    if (!initialized) return false
    LanPlayerQueueBinding.refreshVisibleSongs(currentQueueFlow.value)
    return LanPlayerQueueBinding.moveEntry(targetId, anchorId, placement)
}

private fun PlayerManager.moveQueueIfRoomAllowed(fromIndex: Int, toIndex: Int) {
    LanPlayerQueueBinding.refreshVisibleSongs(currentQueueFlow.value)
    if (LanPlayerQueueBinding.move(fromIndex, toIndex)) return
    if (shouldBlockLocalRoomControl(PlaybackCommandSource.LOCAL)) return
    applyQueueMove(fromIndex, toIndex)
}

private fun PlayerManager.applyQueueMove(fromIndex: Int, toIndex: Int) {
    var oldIndex = -1
    val updatedQueue = updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
        oldIndex = snapshot.currentIndex
        queueEdits.move(snapshot, fromIndex, toIndex)
    } ?: return

    NPLogger.d(
        "NERI-PlayerManager",
        "moveQueueItem(): from=$fromIndex, to=$toIndex, queueSize=${updatedQueue.playlist.size}, oldIndex=$oldIndex, currentIndex=${updatedQueue.currentIndex}, shuffle=${player.shuffleModeEnabled}, stack=[${debugStackHint()}]"
    )
    emitQueueUpdateCommand()

    scheduleStatePersist(debounceMs = 0L)
}

internal fun PlayerManager.removeQueueItemImpl(index: Int) = removeQueueItemsImpl(setOf(index))

internal fun PlayerManager.removeQueueItemsImpl(indices: Set<Int>) {
    ensureInitialized()
    if (!initialized) return
    removeQueueIfRoomAllowed(indices)
}

private fun PlayerManager.removeQueueIfRoomAllowed(indices: Set<Int>) {
    if (LanPlayerQueueBinding.remove(indices)) return
    if (shouldBlockLocalRoomControl(PlaybackCommandSource.LOCAL)) return
    applyQueueRemoval(indices)
}

private fun PlayerManager.applyQueueRemoval(indices: Set<Int>) {
    var removedCurrent = false
    var removedCount = 0
    val updatedQueue = updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
        val planned = queueEdits.remove(snapshot, indices) ?: return@updateCurrentQueue null
        removedCurrent = snapshot.currentIndex >= 0 && snapshot.currentIndex in indices
        removedCount = snapshot.playlist.size - planned.playlist.size
        planned
    } ?: return
    applyCommittedQueueRemoval(updatedQueue, removedCurrent, removedCount)
}

private fun PlayerManager.applyCommittedQueueRemoval(
    queue: PlayerQueueSnapshot,
    removedCurrent: Boolean,
    removedCount: Int,
) {
    val playbackAction = queueEdits.removalPlaybackAction(
        queue,
        removedCurrent,
        transportActive = isTransportActiveWithoutInitialization(),
    )

    NPLogger.d(
        "NERI-PlayerManager",
        "removeQueueItems(): removedCount=$removedCount, queueSize=${queue.playlist.size}, currentIndex=${queue.currentIndex}, action=$playbackAction, shuffle=${player.shuffleModeEnabled}, stack=[${debugStackHint()}]"
    )

    applyRemovalPlaybackAction(playbackAction)
}

private fun PlayerManager.applyRemovalPlaybackAction(action: RemovedQueuePlaybackAction) {
    if (action == RemovedQueuePlaybackAction.PLAY_NEXT) {
        playAtIndex(currentIndex, commandSource = PlaybackCommandSource.LOCAL)
        emitQueueUpdateCommand(shouldPlay = true)
        return
    }
    applyRemovalWithoutPlaybackContinuation(action)
}

private fun PlayerManager.applyRemovalWithoutPlaybackContinuation(action: RemovedQueuePlaybackAction) {
    if (action == RemovedQueuePlaybackAction.STOP) {
        stopAfterQueueRemoval()
        return
    }
    setCurrentSongForPlayback(currentPlaylist.getOrNull(currentIndex))
    emitQueueUpdateCommand()
    scheduleStatePersist(debounceMs = 0L)
}

private fun PlayerManager.stopAfterQueueRemoval() {
    stopPlaybackPreservingQueue(clearMediaUrl = true)
    emitQueueUpdateCommand(shouldPlay = false)
    if (currentPlaylist.isEmpty()) moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.onQueueCleared()
}

internal fun PlayerManager.reorderQueueImpl(
    queue: List<SongItem>,
    currentIndexInQueue: Int,
    commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
): Boolean {
    ensureInitialized()
    if (!initialized) return false
    return reorderQueueIfRoomAllowed(queue, currentIndexInQueue, commandSource)
}

private fun PlayerManager.reorderQueueIfRoomAllowed(
    queue: List<SongItem>,
    currentIndexInQueue: Int,
    source: PlaybackCommandSource,
): Boolean {
    if (source == PlaybackCommandSource.LOCAL && LanPlaybackBinding.active) {
        LanPlayerQueueBinding.refreshVisibleSongs(currentQueueFlow.value)
        return LanPlayerQueueBinding.reorder(queue, currentIndexInQueue, source)
    }
    if (shouldBlockLocalRoomControl(source)) return false
    return reorderNonemptyQueue(queue, currentIndexInQueue, source)
}

private fun PlayerManager.reorderNonemptyQueue(
    queue: List<SongItem>,
    currentIndexInQueue: Int,
    source: PlaybackCommandSource,
): Boolean {
    if (queue.isEmpty()) return false
    return applyQueueReorder(queue, currentIndexInQueue, source)
}

private fun PlayerManager.applyQueueReorder(
    queue: List<SongItem>,
    currentIndexInQueue: Int,
    source: PlaybackCommandSource,
): Boolean {
    var oldIndex = -1
    var oldSize = 0
    val updatedQueue = updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
        oldIndex = snapshot.currentIndex
        oldSize = snapshot.playlist.size
        queueEdits.reorder(
            current = snapshot,
            requestedQueue = queue,
            requestedIndex = currentIndexInQueue,
            currentSong = currentSongFlow.value,
        )
    }
    if (updatedQueue == null) {
        NPLogger.w(
            "NERI-PlayerManager",
            "reorderQueue(): rejected stale or ambiguous queue content, oldSize=$oldSize, newSize=${queue.size}"
        )
        return false
    }

    NPLogger.d(
        "NERI-PlayerManager",
        "reorderQueue(): queueSize=${updatedQueue.playlist.size}, oldIndex=$oldIndex, currentIndex=${updatedQueue.currentIndex}, shuffle=${player.shuffleModeEnabled}, stack=[${debugStackHint()}]"
    )

    emitPlaybackCommand(
        type = "SET_QUEUE",
        source = source,
        queue = updatedQueue.playlist,
        currentIndex = updatedQueue.currentIndex,
        positionMs = playbackPositionFlow.value
    )

    scheduleStatePersist(debounceMs = 0L)
    return true
}

internal fun PlayerManager.addToQueueNextImpl(song: SongItem) {
    addToQueueImpl(song, QueueInsertPlacement.NEXT)
}

internal fun PlayerManager.addToQueueEndImpl(song: SongItem) {
    addToQueueImpl(song, QueueInsertPlacement.END)
}

private fun PlayerManager.addToQueueImpl(song: SongItem, placement: QueueInsertPlacement) {
    ensureInitialized()
    if (!initialized) return
    addToQueueIfRoomAllowed(song, placement)
}

private fun PlayerManager.addToQueueIfRoomAllowed(song: SongItem, placement: QueueInsertPlacement) {
    if (LanPlayerQueueBinding.insert(song, if (placement == QueueInsertPlacement.NEXT) "next" else "end")) return
    if (shouldBlockLocalRoomControl(PlaybackCommandSource.LOCAL)) return
    addToQueueIfSongAllowed(song, placement)
}

private fun PlayerManager.addToQueueIfSongAllowed(song: SongItem, placement: QueueInsertPlacement) {
    if (shouldBlockLocalSongSwitch(song, PlaybackCommandSource.LOCAL)) return
    addToQueueWithReadyPlayer(song, placement)
}

private fun PlayerManager.addToQueueWithReadyPlayer(song: SongItem, placement: QueueInsertPlacement) {
    if (currentPlaylist.isEmpty()) {
        NPLogger.d(
            "NERI-PlayerManager",
            "${placement.logName}(): queue empty, fallback to playPlaylist, song=${song.name}/${song.id}"
        )
        playPlaylist(listOf(song), 0)
        return
    }
    applyQueueInsertion(song, placement)
}

private fun PlayerManager.applyQueueInsertion(song: SongItem, placement: QueueInsertPlacement) {
    var existingIndex = -1
    var insertedIndex = -1
    val updatedQueue = updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
        val planned = queueEdits.insert(snapshot, song, currentSongFlow.value, placement)
            ?: return@updateCurrentQueue null
        existingIndex = planned.existingIndex
        insertedIndex = planned.insertedIndex
        planned.queue
    } ?: return
    releaseHeartbeatOwnership(song)
    NPLogger.d(
        "NERI-PlayerManager",
        "${placement.logName}(): song=${song.name}/${song.id}, existingIndex=$existingIndex, insertIndex=$insertedIndex, queueSize=${updatedQueue.playlist.size}, currentIndex=${updatedQueue.currentIndex}, shuffle=${player.shuffleModeEnabled}, stack=[${debugStackHint()}]"
    )
    emitQueueUpdateCommand()
    scheduleStatePersist(debounceMs = 0L)
}

private fun PlayerManager.emitQueueUpdateCommand(shouldPlay: Boolean? = null) {
    emitPlaybackCommand(
        type = "SET_QUEUE",
        source = PlaybackCommandSource.LOCAL,
        queue = currentPlaylist.toList(),
        currentIndex = currentIndex,
        positionMs = playbackPositionFlow.value,
        shouldPlay = shouldPlay
    )
}

internal fun PlayerManager.applyRemoteQueueUpdateImpl(
    queue: List<SongItem>,
    currentIndexInQueue: Int
) {
    ensureInitialized()
    if (!initialized) return
    publishRemoteQueueEdit(queue, currentIndexInQueue)
}

private fun PlayerManager.publishRemoteQueueEdit(queue: List<SongItem>, currentIndexInQueue: Int) {
    val updatedQueue = queueEdits.remote(queue, currentIndexInQueue)
    publishCurrentQueue(
        updatedQueue.playlist,
        updatedQueue.currentIndex,
        bumpDisplayRevision = true,
    )
    if (queue.isEmpty()) {
        stopPlaybackPreservingQueue(clearMediaUrl = true)
    }

    scheduleStatePersist(debounceMs = 0L)
}
