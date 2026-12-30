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
    /** [row] 是用户在队列里点的那一行，同一首歌有好几份时只挪这一份。从别处加歌时没有行号，传 -1 */
    fun insert(
        queue: PlayerQueueSnapshot,
        song: SongItem,
        currentSong: SongItem?,
        placement: QueueInsertPlacement,
        row: Int = -1,
    ): InsertQueueEdit? = when (placement) {
        QueueInsertPlacement.NEXT -> insertNext(queue, song, currentSong, row)
        QueueInsertPlacement.END -> insertEnd(queue, song, currentSong, row)
    }

    /**
     * 一次放进很多首歌，顺序与 [songs] 一致。已经在队列里的歌挪到新位置，不会多出一份
     *
     * 正在播放的歌留在原处：把它也挪到队尾的话，中间还没播的歌会被整段跳过。没有歌需要放时返回 null
     */
    fun insertAll(
        queue: PlayerQueueSnapshot,
        songs: List<SongItem>,
        currentSong: SongItem?,
        placement: QueueInsertPlacement,
    ): InsertQueueEdit? {
        if (queue.playlist.isEmpty()) return null
        val playingIndex = playingIndex(queue, currentSong)
        val addition = QueueAddition(songs, queue.playlist.getOrNull(playingIndex))
        if (addition.songs.isEmpty()) return null
        val replaced = addition.copiesToMove(queue.playlist, playingIndex)
        val kept = queue.playlist.filterIndexed { index, _ -> index !in replaced }
        val currentIndex = playingIndex - replaced.count { it < playingIndex }
        val insertIndex = if (placement == QueueInsertPlacement.NEXT) currentIndex + 1 else kept.size
        val updated = kept.subList(0, insertIndex) + addition.songs + kept.subList(insertIndex, kept.size)
        return InsertQueueEdit(
            queue = PlayerQueueSnapshot.from(updated, currentIndex.coerceAtLeast(0)),
            existingIndex = replaced.firstOrNull() ?: -1,
            insertedIndex = insertIndex,
        )
    }

    /** 队列最多 [limit] 首时放得下的那些歌，已经在队列里的只是挪动，不占新的位置 */
    fun fitting(queue: PlayerQueueSnapshot, songs: List<SongItem>, limit: Int): List<SongItem> {
        val known = queue.playlist.flatMapTo(HashSet(), identity::matchKeys)
        var free = limit - queue.playlist.size
        return songs.filter { song ->
            val keys = identity.matchKeys(song)
            (keys.any(known::contains) || free-- > 0).also { fits -> if (fits) known += keys }
        }
    }

    /** 同一首歌只留第一份 */
    fun withoutRepeats(songs: List<SongItem>): List<SongItem> = QueueAddition(songs, playing = null).songs

    /** 队列里有同一首歌的多份时，以播放位置上的那份为准 */
    private fun playingIndex(queue: PlayerQueueSnapshot, currentSong: SongItem?): Int {
        val matched = currentSong?.let { queue.playlist.playingRow(it, queue.currentIndex, identity::sameIdentity) } ?: -1
        return if (matched < 0 && queue.currentIndex in queue.playlist.indices) queue.currentIndex else matched
    }

    /** 去掉重复和正在播放的歌以后，真正要放进队列的那些 */
    private inner class QueueAddition(requested: List<SongItem>, playing: SongItem?) {
        private val playingKeys = playing?.let(identity::matchKeys).orEmpty()
        private val keysByKey = HashMap<String, Set<String>>()
        val songs = requested.filter { song ->
            val songKeys = identity.matchKeys(song)
            val fresh = songKeys.none { it in playingKeys || it in keysByKey }
            if (fresh) songKeys.forEach { keysByKey[it] = songKeys }
            fresh
        }

        /** 队列里原来就重复的歌只挪第一份，其余的留着，与一首一首放进去的结果相同 */
        fun copiesToMove(playlist: List<SongItem>, playingIndex: Int): Set<Int> {
            val waiting = keysByKey.keys.toHashSet()
            return playlist.indices.filterTo(LinkedHashSet()) { index ->
                val found = if (index == playingIndex) emptyList() else identity.matchKeys(playlist[index]).filter(waiting::contains)
                found.forEach { waiting -= keysByKey.getValue(it) }
                found.isNotEmpty()
            }
        }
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
        val playing = playingCopy(current, currentSong) ?: return null
        val keys = current.playlist.map(identity::stableKey)
        if (wanted.isEmpty() || keys != expected.map(identity::stableKey)) return null
        val songs = withLatestDetails(wanted, current.playlist, expected, keys)
        val index = songs.playingRow(playing, unmovedRow(current, songs), identity::isSameCopy)
        return if (index >= 0) PlayerQueueSnapshot.from(songs, index) else PlayerQueueSnapshot.from(listOf(playing) + songs, 0)
    }

    /** 在播的那一份，以队列里的内容为准。队列里没有这首歌时就是 [currentSong] 自己 */
    private fun playingCopy(queue: PlayerQueueSnapshot, currentSong: SongItem?): SongItem? {
        val row = currentSong?.let { queue.playlist.playingRow(it, queue.currentIndex, identity::sameIdentity) } ?: queue.currentIndex
        return queue.playlist.getOrNull(row) ?: currentSong
    }

    /**
     * [wanted] 里是当初的内容，换成队列里现在的。同一份排了几次时按先后各认各的，要的比原来多时照最后一次
     *
     * 在线版和下载版不能互相顶替。等模组安排的时候一份可能换了文件，现在认不出来，就看它当初在 [expected] 的哪一行
     */
    private fun withLatestDetails(
        wanted: List<SongItem>,
        playlist: List<SongItem>,
        expected: List<SongItem>,
        keys: List<String>,
    ): List<SongItem> {
        val rowsByKey = keys.indices.groupBy(keys::get)
        val taken = HashSet<Int>()
        return wanted.map { song ->
            // 整个队列都要比一遍，同一个对象就不用再比内容
            fun rowsIn(queue: List<SongItem>) = rowsByKey[identity.stableKey(song)].orEmpty()
                .filter { queue[it] === song || identity.isSameCopy(queue[it], song) }
            val rows = rowsIn(playlist).ifEmpty { rowsIn(expected) }
            val row = rows.firstOrNull { it !in taken } ?: rows.lastOrNull() ?: return@map song
            taken += row
            playlist[row]
        }
    }

    /** 在播的歌和它前面的都没动过时，播放位置还是原来那一行，接着加歌不会跳回同一首歌的第一份。动过就是 -1 */
    private fun unmovedRow(current: PlayerQueueSnapshot, songs: List<SongItem>): Int {
        fun played(queue: List<SongItem>) = queue.take(current.currentIndex + 1).map(identity::stableKey)
        return if (played(current.playlist) == played(songs)) current.currentIndex else -1
    }

    internal fun insertNext(
        queue: PlayerQueueSnapshot,
        song: SongItem,
        currentSong: SongItem?,
        row: Int = -1,
    ): InsertQueueEdit? {
        if (queue.playlist.isEmpty()) return null
        val songs = queue.playlist.toMutableList()
        val existingIndex = copyToMove(queue, song, currentSong, row)
        val desiredIndex = (queue.currentIndex + 1).coerceIn(0, songs.size + 1)
        if (existingIndex >= 0) songs.removeAt(existingIndex)
        val insertIndex = (desiredIndex - if (existingIndex in 0 until desiredIndex) 1 else 0)
            .coerceIn(0, songs.size)
        songs.add(insertIndex, song)
        val playingRow = rowAfterInsert(queue, existingIndex, insertIndex)
        return InsertQueueEdit(selectedQueue(songs, playingRow, currentSong), existingIndex, insertIndex)
    }

    internal fun insertEnd(
        queue: PlayerQueueSnapshot,
        song: SongItem,
        currentSong: SongItem?,
        row: Int = -1,
    ): InsertQueueEdit? {
        if (queue.playlist.isEmpty()) return null
        val songs = queue.playlist.toMutableList()
        val existingIndex = copyToMove(queue, song, currentSong, row)
        if (existingIndex >= 0) songs.removeAt(existingIndex)
        val insertIndex = songs.size
        songs.add(song)
        val playingRow = rowAfterInsert(queue, existingIndex, insertIndex)
        return InsertQueueEdit(selectedQueue(songs, playingRow, currentSong), existingIndex, insertIndex)
    }

    /** 队列里已有这首歌时挪哪一份。没有指定行就先挪没在播的，把在播的挪到队尾会跳过后面所有的歌 */
    private fun copyToMove(queue: PlayerQueueSnapshot, song: SongItem, currentSong: SongItem?, row: Int): Int {
        val copies = queue.playlist.indices.filter { identity.sameIdentity(queue.playlist[it], song) }
        if (row in copies) return row
        val playing = playingIndex(queue, currentSong)
        return copies.firstOrNull { it != playing } ?: copies.firstOrNull() ?: -1
    }

    /** 放进一首歌以后播放位置挪到了第几行。新的歌只会放在它后面，原来就在队列里的歌挪走时才会变 */
    private fun rowAfterInsert(queue: PlayerQueueSnapshot, existingIndex: Int, insertIndex: Int): Int =
        if (existingIndex < 0) queue.currentIndex
        else resolveQueueCurrentIndexAfterMove(queue.currentIndex, existingIndex, insertIndex, queue.playlist.size)

    private fun selectedQueue(
        songs: List<SongItem>,
        row: Int,
        currentSong: SongItem?,
    ): PlayerQueueSnapshot {
        val matchedIndex = currentSong?.let { songs.playingRow(it, row, identity::sameIdentity) } ?: -1
        return PlayerQueueSnapshot.from(songs, if (matchedIndex >= 0) matchedIndex else row.coerceIn(songs.indices))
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
    return queue.playingRow(song, submittedIndex, identity::sameIdentity).takeIf { it >= 0 }
}
