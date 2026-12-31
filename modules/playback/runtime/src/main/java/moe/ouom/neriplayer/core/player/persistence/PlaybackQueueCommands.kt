@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.persistence

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.heartbeat.queueSkipsIn
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.lan.queue.LanPlayerQueueBinding
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.ltw.toListenTogetherTrackOrNull
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueEditOwner
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.queue.policy.buildPlayerQueueDisplayState
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.data.ltw.playback.LISTEN_TOGETHER_MAX_SHAREABLE_QUEUE_SIZE
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueDisplayState
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.QueueBatchResult
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import moe.ouom.neriplayer.data.model.playback.queue.RemovedQueuePlaybackAction

internal class PlaybackQueueCommands(
    private val engine: PlayerEngineHandles,
    private val nowPlaying: NowPlayingStateOwner,
    private val queueStore: PlayerQueueStateStore,
    private val queueEdits: PlayerQueueEditOwner,
    private val playbackStatus: PlaybackStatusOwner,
    private val playbackResume: PlaybackResumeOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val heartbeat: PlaybackHeartbeat,
    private val persistence: PlayerStatePersistence,
    // 改队列后下一首可能换了，预取要跟着重新对准，否则切到下一首时是冷启动
    private val genericUrlPrefetch: GenericUrlPrefetchOwner,
    private val port: PlaybackQueueCommandsPort
) {
    internal fun currentQueueDisplaySnapshotImpl(): PlayerQueueDisplayState {
        val snapshot = queueStore.snapshot()
        val display = buildPlayerQueueDisplayState(
            playlist = snapshot.playlist,
            currentIndex = snapshot.currentIndex
        )
        return display.copy(items = display.items.map { item ->
            item.copy(occurrenceId = LanPlayerQueueBinding.occurrenceId(item.queueIndex, item.song))
        })
    }

    internal fun replaceCurrentInQueueAndPlayImpl(
        song: SongItem,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
        bypassLoudVolumeWarning: Boolean = false
    ) {
        port.ensureInitialized()
        if (!engine.initialized) return
        replaceCurrentWithReadyPlayer(song, commandSource, bypassLoudVolumeWarning)
    }

    private fun replaceCurrentWithReadyPlayer(
        song: SongItem,
        source: PlaybackCommandSource,
        bypassWarning: Boolean,
    ) {
        if (queueStore.snapshot().currentIndex < 0) {
            NPLogger.d(
                "NERI-PlayerManager",
                "replaceCurrentInQueueAndPlay(): queue empty, fallback to playPlaylist, song=${song.name}/${song.id}"
            )
            port.playPlaylist(listOf(song), 0, source)
            return
        }
        replaceCurrentIfRoomAllowed(song, source, bypassWarning)
    }

    private fun replaceCurrentIfRoomAllowed(
        song: SongItem,
        source: PlaybackCommandSource,
        bypassWarning: Boolean,
    ) {
        if (LanPlayerQueueBinding.replaceCurrent(song, source)) return
        if (port.shouldBlockLocalRoomControl(source)) return
        replaceCurrentIfSongAllowed(song, source, bypassWarning)
    }

    private fun replaceCurrentIfSongAllowed(
        song: SongItem,
        source: PlaybackCommandSource,
        bypassWarning: Boolean,
    ) {
        if (port.shouldBlockLocalSongSwitch(song, source)) return
        replaceCurrentAfterLoudnessGate(song, source, bypassWarning)
    }

    private fun replaceCurrentAfterLoudnessGate(
        song: SongItem,
        source: PlaybackCommandSource,
        bypassWarning: Boolean,
    ) {
        if (port.requestUsbExclusiveLoudPlaybackConfirmation(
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

    private fun applyCurrentReplacement(song: SongItem, source: PlaybackCommandSource) {
        var existingIndex = -1
        val updatedQueue = port.updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
            val planned = queueEdits.replaceCurrent(snapshot, song) ?: return@updateCurrentQueue null
            existingIndex = planned.existingIndex
            planned.queue
        } ?: return
        port.noteSongPlacedInQueue(existingIndex)
        // 从搜索、百科等入口点播的歌是用户自己选的，关心动时不能当心动歌删掉
        heartbeat.releaseHeartbeatOwnership(song)
        playbackResume.allowAutoResumeForSession()
        playbackAttempt.resetPlayFailures()

        NPLogger.d(
            "NERI-PlayerManager",
            "replaceCurrentInQueueAndPlay(): song=${song.name}/${song.id}, existingIndex=$existingIndex, targetIndex=${updatedQueue.currentIndex}, queueSize=${updatedQueue.playlist.size}, source=$source, stack=[${port.debugStackHint()}]"
        )
        port.playAtIndex(updatedQueue.currentIndex, commandSource = source)
        port.emitPlaybackCommand(
            type = "PLAY_FROM_QUEUE",
            source = source,
            queue = updatedQueue.playlist,
            currentIndex = updatedQueue.currentIndex,
            positionMs = playbackStatus.positionMs.value
        )
    }

    internal fun moveQueueItemImpl(fromIndex: Int, toIndex: Int) {
        port.ensureInitialized()
        if (!engine.initialized) return
        moveQueueIfRoomAllowed(fromIndex, toIndex)
    }

    internal fun moveRoomQueueEntryImpl(targetId: String, anchorId: String?, placement: String): Boolean {
        if (!engine.initialized) return false
        LanPlayerQueueBinding.refreshVisibleSongs(queueStore.playlistFlow.value)
        return LanPlayerQueueBinding.moveEntry(targetId, anchorId, placement)
    }

    private fun moveQueueIfRoomAllowed(fromIndex: Int, toIndex: Int) {
        LanPlayerQueueBinding.refreshVisibleSongs(queueStore.playlistFlow.value)
        if (LanPlayerQueueBinding.move(fromIndex, toIndex)) return
        if (port.shouldBlockLocalRoomControl(PlaybackCommandSource.LOCAL)) return
        applyQueueMove(fromIndex, toIndex)
    }

    private fun applyQueueMove(fromIndex: Int, toIndex: Int) {
        var oldIndex = -1
        val updatedQueue = port.updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
            oldIndex = snapshot.currentIndex
            queueEdits.move(snapshot, fromIndex, toIndex)
        } ?: return

        NPLogger.d(
            "NERI-PlayerManager",
            "moveQueueItem(): from=$fromIndex, to=$toIndex, queueSize=${updatedQueue.playlist.size}, oldIndex=$oldIndex, currentIndex=${updatedQueue.currentIndex}, shuffle=${engine.player.shuffleModeEnabled}, stack=[${port.debugStackHint()}]"
        )
        finishQueueEdit()
    }

    internal fun removeQueueItemImpl(index: Int) = removeQueueItemsImpl(setOf(index))

    internal fun removeQueueItemsImpl(indices: Set<Int>) {
        port.ensureInitialized()
        if (!engine.initialized) return
        removeQueueIfRoomAllowed(indices)
    }

    private fun removeQueueIfRoomAllowed(indices: Set<Int>) {
        if (LanPlayerQueueBinding.remove(indices)) return
        if (port.shouldBlockLocalRoomControl(PlaybackCommandSource.LOCAL)) return
        applyQueueRemoval(indices)
    }

    private fun applyQueueRemoval(indices: Set<Int>) {
        var removedCurrent = false
        var removedCount = 0
        // 原来排在正在放的那首后面的歌，删完从这里开始
        var following = 0
        val updatedQueue = port.updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
            val planned = queueEdits.remove(snapshot, indices) ?: return@updateCurrentQueue null
            removedCurrent = snapshot.currentIndex >= 0 && snapshot.currentIndex in indices
            removedCount = snapshot.playlist.size - planned.playlist.size
            following = snapshot.currentIndex - indices.count { it in 0 until snapshot.currentIndex }
            if (removedCurrent) PlayerQueueNavigationOwner.afterRemoval(planned, queueSkipsIn(planned.playlist)) else planned
        } ?: return
        val action = applyCommittedQueueRemoval(updatedQueue, removedCurrent, removedCount)
        if (action == RemovedQueuePlaybackAction.PLAY_NEXT) PlaybackDislikes.installed?.onRemoved(updatedQueue, following)
    }

    private fun applyCommittedQueueRemoval(
        queue: PlayerQueueSnapshot,
        removedCurrent: Boolean,
        removedCount: Int,
    ): RemovedQueuePlaybackAction {
        val playbackAction = queueEdits.removalPlaybackAction(
            queue,
            removedCurrent,
            transportActive = port.isTransportActiveWithoutInitialization(),
        )

        NPLogger.d(
            "NERI-PlayerManager",
            "removeQueueItems(): removedCount=$removedCount, queueSize=${queue.playlist.size}, currentIndex=${queue.currentIndex}, action=$playbackAction, shuffle=${engine.player.shuffleModeEnabled}, stack=[${port.debugStackHint()}]"
        )

        applyRemovalPlaybackAction(playbackAction)
        return playbackAction
    }

    private fun applyRemovalPlaybackAction(action: RemovedQueuePlaybackAction) {
        if (action == RemovedQueuePlaybackAction.PLAY_NEXT) {
            port.playAtIndex(queueStore.snapshot().currentIndex, commandSource = PlaybackCommandSource.LOCAL)
            emitQueueUpdateCommand(shouldPlay = true)
            return
        }
        applyRemovalWithoutPlaybackContinuation(action)
    }

    private fun applyRemovalWithoutPlaybackContinuation(action: RemovedQueuePlaybackAction) {
        if (action == RemovedQueuePlaybackAction.STOP) {
            stopAfterQueueRemoval()
            return
        }
        port.setCurrentSongForPlayback(queueStore.snapshot().playlist.getOrNull(queueStore.snapshot().currentIndex))
        finishQueueEdit()
    }

    private fun stopAfterQueueRemoval() {
        port.stopPlaybackPreservingQueue(clearMediaUrl = true)
        emitQueueUpdateCommand(shouldPlay = false)
        if (queueStore.snapshot().playlist.isEmpty()) moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.onQueueCleared()
    }

    internal fun reorderQueueImpl(
        queue: List<SongItem>,
        currentIndexInQueue: Int,
        commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL
    ): Boolean {
        port.ensureInitialized()
        if (!engine.initialized) return false
        return reorderQueueIfRoomAllowed(queue, currentIndexInQueue, commandSource)
    }

    private fun reorderQueueIfRoomAllowed(
        queue: List<SongItem>,
        currentIndexInQueue: Int,
        source: PlaybackCommandSource,
    ): Boolean {
        if (source == PlaybackCommandSource.LOCAL && LanPlaybackBinding.active) {
            LanPlayerQueueBinding.refreshVisibleSongs(queueStore.playlistFlow.value)
            return LanPlayerQueueBinding.reorder(queue, currentIndexInQueue, source)
        }
        if (port.shouldBlockLocalRoomControl(source)) return false
        return reorderNonemptyQueue(queue, currentIndexInQueue, source)
    }

    private fun reorderNonemptyQueue(
        queue: List<SongItem>,
        currentIndexInQueue: Int,
        source: PlaybackCommandSource,
    ): Boolean {
        if (queue.isEmpty()) return false
        return applyQueueReorder(queue, currentIndexInQueue, source)
    }

    private fun applyQueueReorder(
        queue: List<SongItem>,
        currentIndexInQueue: Int,
        source: PlaybackCommandSource,
    ): Boolean {
        var oldIndex = -1
        var oldSize = 0
        val updatedQueue = port.updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
            oldIndex = snapshot.currentIndex
            oldSize = snapshot.playlist.size
            queueEdits.reorder(
                current = snapshot,
                requestedQueue = queue,
                requestedIndex = currentIndexInQueue,
                currentSong = nowPlaying.currentSong.value,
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
            "reorderQueue(): queueSize=${updatedQueue.playlist.size}, oldIndex=$oldIndex, currentIndex=${updatedQueue.currentIndex}, shuffle=${engine.player.shuffleModeEnabled}, stack=[${port.debugStackHint()}]"
        )

        port.emitPlaybackCommand(
            type = "SET_QUEUE",
            source = source,
            queue = updatedQueue.playlist,
            currentIndex = updatedQueue.currentIndex,
            positionMs = playbackStatus.positionMs.value
        )
        genericUrlPrefetch.retargetNextTrack()

        persistence.scheduleStatePersist(debounceMs = 0L)
        return true
    }

    /** 见 [PlayerQueueEditOwner.rearrange] */
    internal fun rearrangeQueueImpl(expected: List<SongItem>, wanted: List<SongItem>): Boolean {
        if (!engine.initialized) return false
        val updated = port.updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
            queueEdits.rearrange(snapshot, expected, wanted, nowPlaying.currentSong.value)
        }
        NPLogger.d("NERI-PlayerManager", "rearrangeQueue(): oldSize=${expected.size}, wantedSize=${wanted.size}, done=${updated != null}")
        if (updated == null) return false
        finishQueueEdit()
        return true
    }

    internal fun addToQueueNextImpl(song: SongItem) {
        addToQueueImpl(song, QueueInsertPlacement.NEXT)
    }

    internal fun addToQueueEndImpl(song: SongItem) {
        addToQueueImpl(song, QueueInsertPlacement.END)
    }

    /** 队列页对某一行点“下一首播放”或“加到队尾”。同一首歌有好几份时只动这一行，正在播放的那一行不动，挪到队尾会跳过后面所有的歌 */
    internal fun placeQueueItemImpl(row: Int, song: SongItem, placement: QueueInsertPlacement) {
        if (!isPlayingRow(row, song)) addToQueueImpl(song, placement, row)
    }

    private fun isPlayingRow(row: Int, song: SongItem): Boolean = queueStore.snapshot().let { queue ->
        row == queue.currentIndex && queue.playlist.getOrNull(row)?.sameIdentityAs(song) == true
    }

    /**
     * 一次放进很多首歌，队列只改一次。正在播放的那首留在原处，也算放进去了
     *
     * 队列是空的、又要先确认音量时返回 0，等用户确认、歌进了队列再调用 [onQueuedLater]。房间没收几首已经在返回值里说过，那时不再说
     */
    internal fun addAllToQueueImpl(
        songs: List<SongItem>, placement: QueueInsertPlacement, onQueuedLater: (QueueBatchResult) -> Unit
    ): QueueBatchResult {
        if (songs.isEmpty()) return QueueBatchResult(0)
        port.ensureInitialized()
        if (!engine.initialized) return QueueBatchResult(0)
        return LanPlayerQueueBinding.insertAll(songs, placement.roomName) ?: addAllToOwnQueue(songs, placement, onQueuedLater)
    }

    private fun addAllToOwnQueue(
        songs: List<SongItem>, placement: QueueInsertPlacement, onQueuedLater: (QueueBatchResult) -> Unit
    ): QueueBatchResult {
        if (port.shouldBlockLocalRoomControl(PlaybackCommandSource.LOCAL)) return QueueBatchResult(0)
        val allowed = if (port.isListenTogetherActive()) takenByRoom(songs) else songs
        val done = QueueBatchResult(allowed.size, refusedByRoom = songs.size - allowed.size)
        val queued = allowed.isNotEmpty() && queueAll(allowed, placement) { onQueuedLater(QueueBatchResult(allowed.size)) }
        return if (queued) done else done.copy(queued = 0)
    }

    /** 云端房间里其他人放不了的歌不收。队列超过上限时房间会截掉一段，放不下的也不收，原来的歌才都还在 */
    private fun takenByRoom(songs: List<SongItem>): List<SongItem> {
        val shareable = songs.filter { !port.isLocalSong(it) && it.toListenTogetherTrackOrNull() != null }
        return queueEdits.fitting(queueStore.snapshot(), shareable, LISTEN_TOGETHER_MAX_SHAREABLE_QUEUE_SIZE)
    }

    /** 返回歌有没有进队列。原来队列是空的就从第一首放起，要先确认音量时还没有进 */
    private fun queueAll(songs: List<SongItem>, placement: QueueInsertPlacement, onQueuedLater: () -> Unit): Boolean {
        if (queueStore.snapshot().playlist.isEmpty()) {
            NPLogger.d("NERI-PlayerManager", "${placement.logName}(): queue empty, play the added songs, size=${songs.size}")
            var asking = false
            val started = port.startQueue(queueEdits.withoutRepeats(songs)) { if (asking) onQueuedLater() }
            asking = !started
            return started
        }
        applyBatchInsertion(songs, placement)
        return true
    }

    private fun applyBatchInsertion(songs: List<SongItem>, placement: QueueInsertPlacement) {
        var existingIndex = -1
        val updatedQueue = port.updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
            queueEdits.insertAll(snapshot, songs, nowPlaying.currentSong.value, placement)
                ?.also { existingIndex = it.existingIndex }
                ?.queue
        }
        // 只选了正在播放的歌时队列不用改，但用户说了要留着它，关掉心动模式时不能再把它拿走
        if (updatedQueue == null) return keepInQueue(songs)
        NPLogger.d(
            "NERI-PlayerManager",
            "${placement.logName}(): added=${songs.size}, existingIndex=$existingIndex, queueSize=${updatedQueue.playlist.size}, " +
                "currentIndex=${updatedQueue.currentIndex}, stack=[${port.debugStackHint()}]"
        )
        finishInsertion(songs, existingIndex)
    }

    private fun finishInsertion(songs: List<SongItem>, existingIndex: Int) {
        port.noteSongPlacedInQueue(existingIndex)
        songs.forEach(heartbeat::releaseHeartbeatOwnership)
        finishQueueEdit()
    }

    /** 队列没变，哪些歌归心动模式所有却变了。不马上存，应用被清掉以后又会算回心动模式的 */
    private fun keepInQueue(songs: List<SongItem>) {
        songs.forEach(heartbeat::releaseHeartbeatOwnership)
        persistence.scheduleStatePersist(debounceMs = 0L)
    }

    private fun addToQueueImpl(song: SongItem, placement: QueueInsertPlacement, row: Int = -1) {
        port.ensureInitialized()
        if (!engine.initialized) return
        addToQueueIfRoomAllowed(song, placement, row)
    }

    private fun addToQueueIfRoomAllowed(song: SongItem, placement: QueueInsertPlacement, row: Int) {
        if (moveRoomCopy(row, song, placement) || LanPlayerQueueBinding.insert(song, placement.roomName)) return
        if (port.shouldBlockLocalRoomControl(PlaybackCommandSource.LOCAL)) return
        addToQueueIfSongAllowed(song, placement, row)
    }

    private fun moveRoomCopy(row: Int, song: SongItem, placement: QueueInsertPlacement): Boolean =
        row >= 0 && LanPlayerQueueBinding.moveCopy(row, song, placement, queueStore.playlistFlow.value)

    private fun addToQueueIfSongAllowed(song: SongItem, placement: QueueInsertPlacement, row: Int) {
        if (port.shouldBlockLocalSongSwitch(song, PlaybackCommandSource.LOCAL)) return
        addToQueueWithReadyPlayer(song, placement, row)
    }

    private fun addToQueueWithReadyPlayer(song: SongItem, placement: QueueInsertPlacement, row: Int) {
        if (queueStore.snapshot().playlist.isEmpty()) {
            NPLogger.d(
                "NERI-PlayerManager",
                "${placement.logName}(): queue empty, fallback to playPlaylist, song=${song.name}/${song.id}"
            )
            port.playPlaylist(listOf(song), 0)
            return
        }
        applyQueueInsertion(song, placement, row)
    }

    private fun applyQueueInsertion(song: SongItem, placement: QueueInsertPlacement, row: Int) {
        var existingIndex = -1
        var insertedIndex = -1
        val updatedQueue = port.updateCurrentQueue(bumpDisplayRevision = true) { snapshot ->
            val planned = queueEdits.insert(snapshot, song, nowPlaying.currentSong.value, placement, row)
                ?: return@updateCurrentQueue null
            existingIndex = planned.existingIndex
            insertedIndex = planned.insertedIndex
            planned.queue
        } ?: return
        NPLogger.d(
            "NERI-PlayerManager",
            "${placement.logName}(): song=${song.name}/${song.id}, existingIndex=$existingIndex, insertIndex=$insertedIndex, queueSize=${updatedQueue.playlist.size}, currentIndex=${updatedQueue.currentIndex}, shuffle=${engine.player.shuffleModeEnabled}, stack=[${port.debugStackHint()}]"
        )
        finishInsertion(listOf(song), existingIndex)
    }

    /** 队列改完、当前歌没换时的三步：告诉一起听的人、重新对准下一首、马上存。当前歌换了时，起播和停止自己会做后两步 */
    private fun finishQueueEdit() {
        emitQueueUpdateCommand()
        genericUrlPrefetch.retargetNextTrack()
        persistence.scheduleStatePersist(debounceMs = 0L)
    }

    private fun emitQueueUpdateCommand(shouldPlay: Boolean? = null) {
        port.emitPlaybackCommand(
            type = "SET_QUEUE",
            source = PlaybackCommandSource.LOCAL,
            queue = queueStore.snapshot().playlist.toList(),
            currentIndex = queueStore.snapshot().currentIndex,
            positionMs = playbackStatus.positionMs.value,
            shouldPlay = shouldPlay
        )
    }

    internal fun applyRemoteQueueUpdateImpl(
        queue: List<SongItem>,
        currentIndexInQueue: Int
    ) {
        port.ensureInitialized()
        if (!engine.initialized) return
        publishRemoteQueueEdit(queue, currentIndexInQueue)
    }

    private fun publishRemoteQueueEdit(queue: List<SongItem>, currentIndexInQueue: Int) {
        val updatedQueue = queueEdits.remote(queue, currentIndexInQueue)
        NPLogger.d(
            "NERI-PlayerManager",
            "applyRemoteQueueUpdate(): receivedSize=${queue.size}, requestedIndex=$currentIndexInQueue, " +
                "queueSize=${updatedQueue.playlist.size}, currentIndex=${updatedQueue.currentIndex}"
        )
        port.publishCurrentQueue(
            updatedQueue.playlist,
            updatedQueue.currentIndex,
            bumpDisplayRevision = true,
        )
        if (queue.isEmpty()) {
            port.stopPlaybackPreservingQueue(clearMediaUrl = true)
        } else {
            genericUrlPrefetch.retargetNextTrack()
        }

        persistence.scheduleStatePersist(debounceMs = 0L)
    }
}

private val QueueInsertPlacement.roomName: String
    get() = if (this == QueueInsertPlacement.NEXT) "next" else "end"

internal interface PlaybackQueueCommandsPort {
    fun ensureInitialized()
    fun playPlaylist(list: List<SongItem>, startIndex: Int, commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL)
    /**
     * 按 [songs] 的先后从第一首放起，开着随机播放也不打乱，与放进已有的队列一致。返回有没有真的放起来
     *
     * [onStarted] 在歌已经进了队列以后调用，要先确认音量时等用户确认了才会有
     */
    fun startQueue(songs: List<SongItem>, onStarted: () -> Unit): Boolean
    fun shouldBlockLocalRoomControl(commandSource: PlaybackCommandSource): Boolean
    fun shouldBlockLocalSongSwitch(song: SongItem, commandSource: PlaybackCommandSource): Boolean
    fun isListenTogetherActive(): Boolean
    fun isLocalSong(song: SongItem): Boolean
    fun requestUsbExclusiveLoudPlaybackConfirmation(commandSource: PlaybackCommandSource, bypassWarning: Boolean, continuePlayback: () -> Unit): Boolean
    fun updateCurrentQueue(bumpDisplayRevision: Boolean, transform: (PlayerQueueSnapshot) -> PlayerQueueSnapshot?): PlayerQueueSnapshot?
    /** 传入的歌放进队列后调用；existingIndex >= 0 表示它换掉了队列里同一首歌的旧对象，已保存的歌词覆盖要重新投影 */
    fun noteSongPlacedInQueue(existingIndex: Int)
    fun debugStackHint(): String
    fun playAtIndex(index: Int, resumePositionMs: Long = 0L, commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL, forceStartupProtectionFade: Boolean = false, startPaused: Boolean = false, allowRememberedLongFormPosition: Boolean = commandSource == PlaybackCommandSource.LOCAL)
    fun emitPlaybackCommand(type: String, source: PlaybackCommandSource, queue: List<SongItem>? = null, currentIndex: Int? = null, positionMs: Long? = null, shouldPlay: Boolean? = null)
    fun isTransportActiveWithoutInitialization(): Boolean
    fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean = true)
    fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean)
    fun publishCurrentQueue(playlist: List<SongItem>, currentIndex: Int, bumpDisplayRevision: Boolean)
}
