package moe.ouom.neriplayer.core.player.queue.policy

import moe.ouom.neriplayer.core.player.queue.identity.QueueSongIdentity
import moe.ouom.neriplayer.data.model.playback.queue.ListenTogetherTrackFinishPlan
import moe.ouom.neriplayer.data.model.playback.queue.PlaybackFailureAdvanceAction
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.QueueNavigationStep
import moe.ouom.neriplayer.data.model.playback.queue.QueueTrackCompletion
import moe.ouom.neriplayer.data.model.playback.queue.RemotePlaybackModeUpdate
import moe.ouom.neriplayer.data.model.SongItem
import kotlin.math.abs

object PlayerQueueNavigationOwner {
    fun hasSelectedTrack(queueSize: Int, currentIndex: Int): Boolean =
        currentIndex in 0 until queueSize

    internal fun hasShuffleRestoreSnapshot(playlist: List<SongItem>?): Boolean = playlist != null

    fun listenerCannotControlQueue(isController: Boolean): Boolean = !isController

    fun forceWrapAfterCompletion(action: QueueTrackCompletion): Boolean =
        action == QueueTrackCompletion.WRAP

    fun forceWrapAfterFailure(action: PlaybackFailureAdvanceAction): Boolean =
        action == PlaybackFailureAdvanceAction.WRAP

    fun listenTogetherFinishPlan(
        queueSize: Int,
        currentIndex: Int,
        repeatMode: Int,
    ): ListenTogetherTrackFinishPlan {
        val fallbackIndex = currentIndex.coerceIn(0, queueSize - 1)
        if (repeatMode == QueueRepeatMode.ONE) {
            return ListenTogetherTrackFinishPlan(true, fallbackIndex)
        }
        val next = nextStep(queueSize, currentIndex, repeatMode, force = false)
        return ListenTogetherTrackFinishPlan(next != null, next?.index ?: fallbackIndex)
    }

    fun trackFinishPosition(song: SongItem?, playerDurationMs: Long, playerPositionMs: Long): Long =
        maxOf(song?.durationMs?.coerceAtLeast(0L) ?: 0L, playerDurationMs, playerPositionMs)

    fun finishedDuration(song: SongItem?, reportedDurationMs: Long): Long =
        maxOf(song?.durationMs?.coerceAtLeast(0L) ?: 0L, reportedDurationMs)

    fun shouldUseTransitionFade(fadeEnabled: Boolean, isPlaying: Boolean, playWhenReady: Boolean): Boolean =
        fadeEnabled && (isPlaying || playWhenReady)

    fun trackCompletion(
        queueSize: Int,
        currentIndex: Int,
        repeatMode: Int,
        skips: QueueSkips = NoQueueSkips,
    ): QueueTrackCompletion = when {
        repeatMode == QueueRepeatMode.ONE -> QueueTrackCompletion.REPLAY_CURRENT
        repeatMode == QueueRepeatMode.ALL -> QueueTrackCompletion.WRAP
        isLastToPlay(queueSize, currentIndex, skips) -> QueueTrackCompletion.STOP
        else -> QueueTrackCompletion.ADVANCE
    }

    /** 后面已经没有要播的歌了，剩下的都要跳过也算 */
    fun isLastToPlay(queueSize: Int, currentIndex: Int, skips: QueueSkips = NoQueueSkips): Boolean =
        nextStep(queueSize, currentIndex, QueueRepeatMode.OFF, force = false, skips = skips) == null

    fun nextStep(
        queueSize: Int,
        currentIndex: Int,
        repeatMode: Int,
        force: Boolean,
        skips: QueueSkips = NoQueueSkips,
    ): QueueNavigationStep? {
        if (queueSize <= 0) return null
        val ahead = (currentIndex + 1 until queueSize).firstOrNull { !skips(it) }
        if (ahead != null) return QueueNavigationStep(ahead)
        // 绕回来也没有别的歌可播时，只剩正在播的这一首
        val first = (0 until queueSize).firstOrNull { !skips(it) } ?: 0
        return wrappedNextStep(first, repeatMode, force)
    }

    /** 从 [from] 换到 [to] 越过了哪些位置，[to] 不在后面就是绕过了队尾 */
    fun passedOver(queueSize: Int, from: Int, to: Int): List<Int> =
        if (to > from) (from + 1 until to).toList() else (from + 1 until queueSize) + (0 until to)

    /**
     * 自动续播的下一首，供预取对准目标。随机播放已经物理重排队列，下一首同样是 +1；
     * 随机加列表循环在队尾回绕时会重新洗牌，0 号位会换歌，所以不预取；单曲循环也不预取
     */
    fun prefetchNextIndex(
        queueSize: Int,
        currentIndex: Int,
        repeatMode: Int,
        shuffleEnabled: Boolean,
        skips: QueueSkips = NoQueueSkips,
    ): Int? {
        if (repeatMode == QueueRepeatMode.ONE) return null
        return knownNextIndex(queueSize, currentIndex, repeatMode, shuffleEnabled, skips)?.takeIf { it != currentIndex }
    }

    /** 自动播下去的下一首。随机播放回到开头时会重新洗牌，还不知道是哪一首 */
    private fun knownNextIndex(queueSize: Int, index: Int, repeatMode: Int, shuffleEnabled: Boolean, skips: QueueSkips): Int? =
        nextStep(queueSize, index, repeatMode, force = false, skips = skips)?.takeUnless { it.reshuffleAtWrap && shuffleEnabled }?.index

    /**
     * 离 [currentIndex] 有 [distance] 首的位置，正数往后，负数往前
     *
     * 到头了是 null；随机播放回到开头时会重新洗牌，还不知道是哪一首，也是 null
     */
    fun indexBeside(
        queueSize: Int,
        currentIndex: Int,
        distance: Int,
        repeatMode: Int,
        shuffleEnabled: Boolean,
        skips: QueueSkips = NoQueueSkips,
    ): Int? {
        if (queueSize <= 1) return null
        var index = currentIndex
        repeat(abs(distance)) {
            val step = if (distance > 0) knownNextIndex(queueSize, index, repeatMode, shuffleEnabled, skips) else previousIndex(queueSize, index, repeatMode, skips)
            // 别的歌都要跳过，绕一圈又是它自己，等于那边没有歌
            index = step?.takeIf { it != index } ?: return null
        }
        return index
    }

    /** 离 [currentIndex] 有 [distance] 首的地方有没有歌。要重新洗牌时 [indexBeside] 说不出是哪一首，这里照样是有 */
    fun hasSongBeside(queueSize: Int, currentIndex: Int, distance: Int, repeatMode: Int, skips: QueueSkips = NoQueueSkips): Boolean {
        if (queueSize <= 1) return false
        val goesRound = repeatMode != QueueRepeatMode.OFF
        val side = if (goesRound) 0 until queueSize else if (distance > 0) currentIndex + 1 until queueSize else 0 until currentIndex
        val wanted = if (goesRound) 1 else abs(distance)
        return side.asSequence().filter { it != currentIndex && !skips(it) }.take(wanted).count() == wanted
    }

    private fun wrappedNextStep(index: Int, repeatMode: Int, force: Boolean): QueueNavigationStep? = when {
        force || repeatMode == QueueRepeatMode.ALL -> QueueNavigationStep(index, reshuffleAtWrap = true)
        // 单曲循环只约束自动续播: 手动切歌在队尾仍要能回到开头, 否则最后一首的"下一首"完全失效
        repeatMode == QueueRepeatMode.ONE -> QueueNavigationStep(index)
        else -> null
    }

    fun previousIndex(queueSize: Int, currentIndex: Int, repeatMode: Int, skips: QueueSkips = NoQueueSkips): Int? {
        if (queueSize <= 0) return null
        val behind = (currentIndex - 1 downTo 0).firstOrNull { !skips(it) }
        if (behind != null) return behind
        // 与手动下一首对称: 单曲循环下队首的上一首回到末尾
        if (repeatMode != QueueRepeatMode.ALL && repeatMode != QueueRepeatMode.ONE) return null
        return (queueSize - 1 downTo 0).firstOrNull { !skips(it) } ?: (queueSize - 1)
    }

    /** 正在放的那首删掉以后选哪一首：从 [queue] 选中的位置往后找不用跳过的，后面没有再往前找 */
    fun afterRemoval(queue: PlayerQueueSnapshot, skips: QueueSkips): PlayerQueueSnapshot {
        val at = queue.currentIndex.takeIf { it >= 0 } ?: return queue
        val playable = (at..queue.playlist.lastIndex).firstOrNull { !skips(it) } ?: (at - 1 downTo 0).firstOrNull { !skips(it) }
        return if (playable == null || playable == at) queue else queue.selecting(playable)
    }

    fun nextRepeatMode(currentMode: Int): Int = when (currentMode) {
        QueueRepeatMode.OFF -> QueueRepeatMode.ALL
        QueueRepeatMode.ALL -> QueueRepeatMode.ONE
        QueueRepeatMode.ONE -> QueueRepeatMode.OFF
        else -> QueueRepeatMode.OFF
    }

    fun remoteModeUpdate(
        currentRepeatMode: Int,
        currentShuffleEnabled: Boolean,
        requestedRepeatMode: Int?,
        requestedShuffleEnabled: Boolean?,
    ): RemotePlaybackModeUpdate? {
        val repeatMode = changedRepeatMode(currentRepeatMode, requestedRepeatMode)
        val shuffleEnabled = changedShuffleMode(currentShuffleEnabled, requestedShuffleEnabled)
        return changedRemoteMode(repeatMode, shuffleEnabled)
    }

    private fun changedRepeatMode(currentMode: Int, requestedMode: Int?): Int? =
        normalizedRepeatMode(requestedMode)?.takeIf { it != currentMode }

    private fun changedShuffleMode(currentMode: Boolean, requestedMode: Boolean?): Boolean? =
        requestedMode?.takeIf { it != currentMode }

    private fun changedRemoteMode(repeatMode: Int?, shuffleEnabled: Boolean?): RemotePlaybackModeUpdate? {
        if (repeatMode == null && shuffleEnabled == null) return null
        return RemotePlaybackModeUpdate(repeatMode, shuffleEnabled)
    }

    private fun normalizedRepeatMode(mode: Int?): Int? = when (mode) {
        null -> null
        QueueRepeatMode.OFF, QueueRepeatMode.ALL, QueueRepeatMode.ONE -> mode
        else -> QueueRepeatMode.OFF
    }

    internal fun captureShuffleRestore(queue: PlayerQueueSnapshot): PlayerQueueSnapshot? =
        queue.takeIf { it.playlist.isNotEmpty() }

    internal fun restoreShuffleOrder(
        current: PlayerQueueSnapshot,
        restorePlaylist: List<SongItem>?,
        currentSong: SongItem?,
        fallbackIndex: Int,
        identity: QueueSongIdentity,
    ): PlayerQueueSnapshot? {
        if (restorePlaylist.isNullOrEmpty()) return null
        val restored = reorderQueue(current.playlist, restorePlaylist, fallbackIndex, identity) ?: return null
        val position = currentSong?.let { restored.positions.getOrNull(current.currentIndex) } ?: fallbackIndex
        return selectedRestoredQueue(restored.songs, currentSong, position, identity)
    }

    private fun selectedRestoredQueue(
        latestSongs: List<SongItem>,
        currentSong: SongItem?,
        fallbackIndex: Int,
        identity: QueueSongIdentity,
    ): PlayerQueueSnapshot? {
        val index = resolvePlayerQueueRestoreOrder(
            restorePlaylist = latestSongs,
            currentSong = currentSong,
            fallbackIndex = fallbackIndex,
            identity = identity,
        )?.currentIndex ?: return null
        return PlayerQueueSnapshot.from(latestSongs, index)
    }

    internal fun sequentialShuffle(
        queue: PlayerQueueSnapshot,
        shuffleRemaining: (MutableList<Int>) -> Unit = { it.shuffle() },
    ): PlayerQueueSnapshot? {
        val order = resolvePlayerSequentialShuffleOrder(
            queueSize = queue.playlist.size,
            currentIndex = queue.currentIndex,
            shuffleRemaining = shuffleRemaining,
        )
        if (order.queueIndices.isEmpty()) return null
        val playlist = order.queueIndices.map(queue.playlist::get)
        if (playlist == queue.playlist && queue.currentIndex == order.currentIndex) return null
        return PlayerQueueSnapshot.from(playlist, order.currentIndex)
    }

    fun repeatAllShuffle(
        queue: PlayerQueueSnapshot,
        skips: QueueSkips = NoQueueSkips,
        shuffleQueue: (MutableList<Int>) -> Unit = { it.shuffle() },
    ): PlayerQueueSnapshot? {
        val size = queue.playlist.size
        if (size <= 1 || !hasSelectedTrack(size, queue.currentIndex) || !isLastToPlay(size, queue.currentIndex, skips)) return null
        val order = resolvePlayerRepeatAllShuffleOrder(
            queueSize = size,
            completedIndex = queue.currentIndex,
            shuffleQueue = shuffleQueue,
        ).queueIndices.toMutableList()
        // 先定下从哪首开始，它可能会再调整顺序
        val first = firstToPlay(order, queue.currentIndex, skips)
        return PlayerQueueSnapshot.from(order.map(queue.playlist::get), first)
    }

    /** 新一轮从哪个位置开始。开头几首要跳过时，刚放完的那首可能顶上来，这时和后面一首换个位置 */
    private fun firstToPlay(order: MutableList<Int>, completed: Int, skips: QueueSkips): Int {
        // 队列可能很长，只找用得到的两首
        val playable = order.indices.asSequence().filter { !skips(order[it]) }.take(2).toList()
        val first = playable.firstOrNull() ?: return 0
        val other = playable.getOrNull(1)
        if (order[first] == completed && other != null) {
            order[first] = order[other]
            order[other] = completed
        }
        return first
    }

    fun mayRepeatAllShuffle(
        shuffleEnabled: Boolean,
        repeatMode: Int,
        listenerCannotControlQueue: Boolean,
    ): Boolean = shuffleEnabled && repeatMode == QueueRepeatMode.ALL && !listenerCannotControlQueue
}
