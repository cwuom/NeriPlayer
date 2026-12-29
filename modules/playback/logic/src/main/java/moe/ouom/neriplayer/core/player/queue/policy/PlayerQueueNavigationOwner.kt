package moe.ouom.neriplayer.core.player.queue.policy

import moe.ouom.neriplayer.core.player.queue.identity.QueueSongIdentity
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.ListenTogetherTrackFinishPlan
import moe.ouom.neriplayer.data.model.playback.queue.PlaybackFailureAdvanceAction
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.QueueNavigationStep
import moe.ouom.neriplayer.data.model.playback.queue.QueueTrackCompletion
import moe.ouom.neriplayer.data.model.playback.queue.RemotePlaybackModeUpdate
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.isPodcastEpisode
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

    fun trackCompletion(queueSize: Int, currentIndex: Int, repeatMode: Int): QueueTrackCompletion = when {
        repeatMode == QueueRepeatMode.ONE -> QueueTrackCompletion.REPLAY_CURRENT
        repeatMode == QueueRepeatMode.ALL -> QueueTrackCompletion.WRAP
        currentIndex < queueSize - 1 -> QueueTrackCompletion.ADVANCE
        else -> QueueTrackCompletion.STOP
    }

    fun nextStep(
        queueSize: Int,
        currentIndex: Int,
        repeatMode: Int,
        force: Boolean,
    ): QueueNavigationStep? {
        if (queueSize <= 0) return null
        if (currentIndex < queueSize - 1) return QueueNavigationStep(currentIndex + 1)
        return wrappedNextStep(repeatMode, force)
    }

    /**
     * 切到下一首时要不要接着上次的位置。换到另一期播客时要接着听，不然没听完的那期会从头放，记下的位置也被盖掉。
     * 长视频和歌按下一首一直从头放，列表里只有这一期、绕回自己时也是；跟着别人放时听对方的
     */
    fun resumesNext(allowed: Boolean, source: PlaybackCommandSource, from: SongItem?, to: SongItem?): Boolean =
        allowed || source == PlaybackCommandSource.LOCAL && isAnotherEpisode(from, to)

    private fun isAnotherEpisode(from: SongItem?, to: SongItem?): Boolean = to != null && to.isPodcastEpisode() && to.id != from?.id

    /**
     * 自动续播的下一首，供预取对准目标。随机播放已经物理重排队列，下一首同样是 +1；
     * 随机加列表循环在队尾回绕时会重新洗牌，0 号位会换歌，所以不预取；单曲循环也不预取
     */
    fun prefetchNextIndex(
        queueSize: Int,
        currentIndex: Int,
        repeatMode: Int,
        shuffleEnabled: Boolean,
    ): Int? {
        if (repeatMode == QueueRepeatMode.ONE) return null
        return knownNextIndex(queueSize, currentIndex, repeatMode, shuffleEnabled)?.takeIf { it != currentIndex }
    }

    /** 自动播下去的下一首。随机播放回到开头时会重新洗牌，还不知道是哪一首 */
    private fun knownNextIndex(queueSize: Int, index: Int, repeatMode: Int, shuffleEnabled: Boolean): Int? =
        nextStep(queueSize, index, repeatMode, force = false)?.takeUnless { it.reshuffleAtWrap && shuffleEnabled }?.index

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
    ): Int? {
        if (queueSize <= 1) return null
        var index = currentIndex
        repeat(abs(distance)) {
            val step = if (distance > 0) knownNextIndex(queueSize, index, repeatMode, shuffleEnabled) else previousIndex(queueSize, index, repeatMode)
            index = step ?: return null
        }
        return index
    }

    private fun wrappedNextStep(repeatMode: Int, force: Boolean): QueueNavigationStep? = when {
        force || repeatMode == QueueRepeatMode.ALL -> QueueNavigationStep(0, reshuffleAtWrap = true)
        // 单曲循环只约束自动续播: 手动切歌在队尾仍要能回到开头, 否则最后一首的"下一首"完全失效
        repeatMode == QueueRepeatMode.ONE -> QueueNavigationStep(0)
        else -> null
    }

    fun previousIndex(queueSize: Int, currentIndex: Int, repeatMode: Int): Int? {
        if (queueSize <= 0) return null
        if (currentIndex > 0) return currentIndex - 1
        // 与手动下一首对称: 单曲循环下队首的上一首回到末尾
        return if (repeatMode == QueueRepeatMode.ALL || repeatMode == QueueRepeatMode.ONE) queueSize - 1 else null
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
        shuffleQueue: (MutableList<Int>) -> Unit = { it.shuffle() },
    ): PlayerQueueSnapshot? {
        if (queue.playlist.size <= 1 || queue.currentIndex != queue.playlist.lastIndex) return null
        val order = resolvePlayerRepeatAllShuffleOrder(
            queueSize = queue.playlist.size,
            completedIndex = queue.currentIndex,
            shuffleQueue = shuffleQueue,
        )
        return PlayerQueueSnapshot.from(order.queueIndices.map(queue.playlist::get), order.currentIndex)
    }

    fun mayRepeatAllShuffle(
        shuffleEnabled: Boolean,
        repeatMode: Int,
        listenerCannotControlQueue: Boolean,
    ): Boolean = shuffleEnabled && repeatMode == QueueRepeatMode.ALL && !listenerCannotControlQueue
}
