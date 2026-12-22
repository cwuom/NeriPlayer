package moe.ouom.neriplayer.core.player.queue.policy

import moe.ouom.neriplayer.core.player.queue.identity.QueueSongIdentity
import moe.ouom.neriplayer.data.model.playback.queue.InsertQueueEdit
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import moe.ouom.neriplayer.data.model.playback.queue.RemoveQueueEdit
import moe.ouom.neriplayer.data.model.playback.queue.RemovedQueuePlaybackAction
import moe.ouom.neriplayer.data.model.playback.queue.ReplaceCurrentQueueEdit
import moe.ouom.neriplayer.data.model.SongItem

class PlayerQueueEditOwner(private val identity: QueueSongIdentity) {
    fun insert(
        queue: PlayerQueueSnapshot,
        song: SongItem,
        currentSong: SongItem?,
        placement: QueueInsertPlacement,
    ): InsertQueueEdit? = when (placement) {
        QueueInsertPlacement.NEXT -> insertNext(queue, song, currentSong)
        QueueInsertPlacement.END -> insertEnd(queue, song, currentSong)
    }

    fun replaceCurrent(queue: PlayerQueueSnapshot, song: SongItem): ReplaceCurrentQueueEdit? {
        val oldIndex = queue.currentIndex
        if (oldIndex !in queue.playlist.indices) return null
        val songs = queue.playlist.toMutableList()
        val existingIndex = songs.indexOfFirst { identity.sameIdentity(it, song) }
        val targetIndex = if (existingIndex >= 0 && existingIndex != oldIndex) {
            songs.removeAt(existingIndex)
            if (existingIndex < oldIndex) oldIndex - 1 else oldIndex
        } else {
            oldIndex
        }
        songs[targetIndex] = song
        return ReplaceCurrentQueueEdit(PlayerQueueSnapshot.from(songs, targetIndex), existingIndex)
    }

    fun move(queue: PlayerQueueSnapshot, fromIndex: Int, toIndex: Int): PlayerQueueSnapshot? {
        if (!canMove(queue.playlist.size, fromIndex, toIndex)) return null
        val songs = queue.playlist.toMutableList()
        songs.add(toIndex, songs.removeAt(fromIndex))
        return PlayerQueueSnapshot.from(
            songs,
            resolveQueueCurrentIndexAfterMove(queue.currentIndex, fromIndex, toIndex, songs.size),
        )
    }

    private fun canMove(queueSize: Int, fromIndex: Int, toIndex: Int): Boolean =
        queueSize > 1 && validMoveEndpoints(fromIndex, toIndex, queueSize) && fromIndex != toIndex

    fun remove(queue: PlayerQueueSnapshot, index: Int): RemoveQueueEdit? {
        val removedSong = queue.playlist.getOrNull(index) ?: return null
        val updated = remove(queue, setOf(index)) ?: return null
        return RemoveQueueEdit(updated, removedSong, index == queue.currentIndex)
    }

    fun remove(queue: PlayerQueueSnapshot, indices: Set<Int>): PlayerQueueSnapshot? {
        val removedIndices = indices.filterTo(HashSet()) { it in queue.playlist.indices }
        if (removedIndices.isEmpty()) return null
        val songs = queue.playlist.filterIndexed { index, _ -> index !in removedIndices }
        val removedBeforeCurrent = removedIndices.count { it < queue.currentIndex }
        // 当前行被删时继续选后方第一首保留的歌，没有后续歌曲则选剩余末尾
        val currentIndex = (queue.currentIndex - removedBeforeCurrent).coerceAtMost(songs.lastIndex)
        return PlayerQueueSnapshot.from(songs, currentIndex)
    }

    fun removalPlaybackAction(
        edit: RemoveQueueEdit,
        transportActive: Boolean,
    ): RemovedQueuePlaybackAction = removalPlaybackAction(edit.queue, edit.removedCurrent, transportActive)

    fun removalPlaybackAction(
        queue: PlayerQueueSnapshot,
        removedCurrent: Boolean,
        transportActive: Boolean,
    ): RemovedQueuePlaybackAction = when {
        queue.playlist.isEmpty() -> RemovedQueuePlaybackAction.STOP
        !removedCurrent -> RemovedQueuePlaybackAction.KEEP_PLAYING
        transportActive -> RemovedQueuePlaybackAction.PLAY_NEXT
        else -> RemovedQueuePlaybackAction.STOP
    }

    fun reorder(
        current: PlayerQueueSnapshot,
        requestedQueue: List<SongItem>,
        requestedIndex: Int,
        currentSong: SongItem?,
    ): PlayerQueueSnapshot? {
        val songs = reorderQueueSongsPreservingLatestMetadata(
            currentQueue = current.playlist,
            requestedQueue = requestedQueue,
            identity = identity,
        ) ?: return null
        val selectedIndex = resolveQueueCurrentIndexAfterReorder(
            queue = songs,
            currentSong = currentSong ?: current.playlist.getOrNull(current.currentIndex),
            submittedCurrentIndex = requestedIndex,
            fallbackCurrentIndex = current.currentIndex,
            identity = identity,
        )
        return PlayerQueueSnapshot.from(songs, selectedIndex)
    }

    /**
     * 整个队列换成 [wanted]，正在播放的那首不断。[expected] 是当初拿去安排的队列，期间变过就作废
     *
     * [wanted] 可以少几首，也可以有新的歌。漏掉正在播放的歌时把它放在最前面
     */
    fun rearrange(
        current: PlayerQueueSnapshot,
        expected: List<SongItem>,
        wanted: List<SongItem>,
        currentSong: SongItem?,
    ): PlayerQueueSnapshot? {
        val playing = currentSong ?: current.playlist.getOrNull(current.currentIndex) ?: return null
        val keys = current.playlist.map(identity::stableKey)
        if (wanted.isEmpty() || keys != expected.map(identity::stableKey)) return null
        val latest = HashMap<String, SongItem>(keys.size * 2)
        keys.forEachIndexed { index, key -> latest.putIfAbsent(key, current.playlist[index]) }
        val songs = wanted.map { latest[identity.stableKey(it)] ?: it }
        val index = songs.indexOfFirst { identity.sameIdentity(it, playing) }
        return if (index >= 0) PlayerQueueSnapshot.from(songs, index) else PlayerQueueSnapshot.from(listOf(playing) + songs, 0)
    }

    internal fun insertNext(
        queue: PlayerQueueSnapshot,
        song: SongItem,
        currentSong: SongItem?,
    ): InsertQueueEdit? {
        if (queue.playlist.isEmpty()) return null
        val songs = queue.playlist.toMutableList()
        val existingIndex = songs.indexOfFirst { identity.sameIdentity(it, song) }
        val desiredIndex = (queue.currentIndex + 1).coerceIn(0, songs.size + 1)
        if (existingIndex >= 0) songs.removeAt(existingIndex)
        val insertIndex = (desiredIndex - if (existingIndex in 0 until desiredIndex) 1 else 0)
            .coerceIn(0, songs.size)
        songs.add(insertIndex, song)
        return InsertQueueEdit(selectedQueue(songs, queue.currentIndex, currentSong), existingIndex, insertIndex)
    }

    internal fun insertEnd(
        queue: PlayerQueueSnapshot,
        song: SongItem,
        currentSong: SongItem?,
    ): InsertQueueEdit? {
        if (queue.playlist.isEmpty()) return null
        val songs = queue.playlist.toMutableList()
        val existingIndex = songs.indexOfFirst { identity.sameIdentity(it, song) }
        if (existingIndex >= 0) songs.removeAt(existingIndex)
        val insertIndex = songs.size
        songs.add(song)
        return InsertQueueEdit(selectedQueue(songs, queue.currentIndex, currentSong), existingIndex, insertIndex)
    }

    private fun selectedQueue(
        songs: List<SongItem>,
        previousIndex: Int,
        currentSong: SongItem?,
    ): PlayerQueueSnapshot {
        val matchedIndex = currentSong?.let { current ->
            songs.indexOfFirst { identity.sameIdentity(it, current) }.takeIf { it >= 0 }
        }
        return PlayerQueueSnapshot.from(
            songs,
            matchedIndex ?: previousIndex.coerceIn(0, songs.lastIndex),
        )
    }

    fun remote(queue: List<SongItem>, index: Int): PlayerQueueSnapshot =
        PlayerQueueSnapshot.from(
            queue,
            if (queue.isEmpty()) -1 else index.coerceIn(queue.indices),
        )
}

internal fun resolveQueueCurrentIndexAfterMove(
    currentIndex: Int,
    fromIndex: Int,
    toIndex: Int,
    queueSize: Int,
): Int {
    if (!validQueueIndex(currentIndex, queueSize)) return -1
    if (!validMoveEndpoints(fromIndex, toIndex, queueSize)) return currentIndex
    if (fromIndex == toIndex) return currentIndex
    return movedCurrentIndex(currentIndex, fromIndex, toIndex)
}

private fun validQueueIndex(index: Int, queueSize: Int): Boolean =
    queueSize > 0 && index in 0 until queueSize

private fun validMoveEndpoints(fromIndex: Int, toIndex: Int, queueSize: Int): Boolean =
    validQueueIndex(fromIndex, queueSize) && validQueueIndex(toIndex, queueSize)

private fun movedCurrentIndex(currentIndex: Int, fromIndex: Int, toIndex: Int): Int = when {
    currentIndex == fromIndex -> toIndex
    fromIndex < currentIndex && currentIndex <= toIndex -> currentIndex - 1
    toIndex <= currentIndex && currentIndex < fromIndex -> currentIndex + 1
    else -> currentIndex
}

internal fun resolveQueueCurrentIndexAfterRemoval(
    currentIndex: Int,
    removedIndex: Int,
    queueSize: Int,
): Int {
    if (!validQueueIndex(currentIndex, queueSize)) return -1
    if (!validQueueIndex(removedIndex, queueSize)) return currentIndex
    val newSize = queueSize - 1
    if (newSize <= 0) return -1
    return removedCurrentIndex(currentIndex, removedIndex, newSize)
}

private fun removedCurrentIndex(currentIndex: Int, removedIndex: Int, newSize: Int): Int = when {
    currentIndex == removedIndex -> removedIndex.coerceAtMost(newSize - 1)
    removedIndex < currentIndex -> currentIndex - 1
    else -> currentIndex
}

internal fun resolveQueueCurrentIndexAfterReorder(
    queue: List<SongItem>,
    currentSong: SongItem?,
    submittedCurrentIndex: Int,
    fallbackCurrentIndex: Int,
    identity: QueueSongIdentity,
): Int {
    if (queue.isEmpty()) return -1
    matchingCurrentIndex(queue, currentSong, submittedCurrentIndex, identity)?.let { return it }
    return submittedCurrentIndex.takeIf { it in queue.indices }
        ?: fallbackCurrentIndex.coerceIn(queue.indices)
}

private fun matchingCurrentIndex(
    queue: List<SongItem>,
    currentSong: SongItem?,
    submittedIndex: Int,
    identity: QueueSongIdentity,
): Int? {
    val song = currentSong ?: return null
    if (submittedIndex in queue.indices && identity.sameIdentity(queue[submittedIndex], song)) {
        return submittedIndex
    }
    return queue.indexOfFirst { identity.sameIdentity(it, song) }.takeIf { it >= 0 }
}
