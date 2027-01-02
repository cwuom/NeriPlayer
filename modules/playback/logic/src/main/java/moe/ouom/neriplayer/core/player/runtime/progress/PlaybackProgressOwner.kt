package moe.ouom.neriplayer.core.player.runtime.progress

import androidx.media3.common.C
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.player.policy.pending.resolvePendingMediaLoadPosition
import moe.ouom.neriplayer.core.player.policy.progress.resolveLongFormPlaybackPositionForPersistence
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.fixedTimeMs

interface PlaybackProgressPort {
    fun rememberLongFormEnabled(): Boolean
    fun rememberedPosition(song: SongItem): Long
    fun writeRememberedPosition(song: SongItem, positionMs: Long)
    /** 播放中的定时记录，只要求位置落盘 */
    fun checkpointRememberedPosition(song: SongItem, positionMs: Long)
    fun currentSong(): SongItem?
    fun reportedPositionMs(): Long
    fun playerPositionMs(): Long?
    /** 声音在电视或音响上，手机的播放器是空的，进度由对方报过来 */
    fun playsOnRenderer(): Boolean = false
    fun playerDurationMs(): Long?
    fun updateQueuedDurationIfUnknown(song: SongItem, durationMs: Long): Boolean
    fun replaceCurrentSong(song: SongItem)
    fun scheduleImmediateStatePersist()
    fun pendingMediaLoadActive(): Boolean
    fun pendingMediaLoadPositionMs(): Long
}

class PlaybackProgressOwner(
    private val port: PlaybackProgressPort,
    private val sameSong: (SongItem, SongItem?) -> Boolean,
    private val nowElapsedMs: () -> Long
) {
    private val mutableDuration = MutableStateFlow(0L)
    val duration: StateFlow<Long> = mutableDuration
    private val mutableResumed = MutableStateFlow<ResumedPlayback?>(null)

    /** 正在放的这首是从上次听到的地方接上的。从头放、或者自己指定了位置时为空 */
    val resumed: StateFlow<ResumedPlayback?> = mutableResumed

    /** 刚记下、马上要接着放的位置。历史在后台写，起播时可能还没写完，先看这里；用过一次或者又记了别的就作废 */
    @Volatile
    private var justPersisted: ResumedPlayback? = null
    private var lastLongFormPersistAtMs = 0L
    private var lastStatsUpdateAtMs = 0L
    @Volatile
    private var pendingSeekPositionMs = C.TIME_UNSET
    var expeditedYouTubeSeekRecoveryPending = false
        private set

    fun resetPersistenceClock() {
        lastLongFormPersistAtMs = 0L
    }

    fun resetStatsClock() {
        lastStatsUpdateAtMs = 0L
    }

    fun shouldRecordStats(intervalMs: Long): Boolean {
        val now = nowElapsedMs()
        if (lastStatsUpdateAtMs != 0L && now - lastStatsUpdateAtMs < intervalMs) return false
        lastStatsUpdateAtMs = now
        return true
    }

    fun setDuration(durationMs: Long) {
        mutableDuration.value = durationMs.coerceAtLeast(0L)
    }

    fun onCurrentSongPublished(song: SongItem?) {
        setDuration(song?.durationMs ?: 0L)
    }

    fun resolveExpectedPauseDuration(songDurationMs: Long?, fallbackDurationMs: Long): Long =
        songDurationMs?.takeIf { it > 0L } ?: fallbackDurationMs

    fun shouldFlushShortLocalSong(expectedDurationMs: Long): Boolean =
        expectedDurationMs in 1L..SHORT_LOCAL_SONG_MAX_DURATION_MS

    fun persistPreviousSongProgress(previousSong: SongItem?, nextSong: SongItem?) {
        if (previousSong == null || sameSong(previousSong, nextSong)) return
        persistLongFormProgress(previousSong, port.reportedPositionMs(), mutableDuration.value)
        resetPersistenceClock()
    }

    fun resolveRememberedStartPosition(
        song: SongItem,
        requestedPositionMs: Long,
        allowRememberedPosition: Boolean
    ): Long {
        val requested = song.fixedTimeMs(requestedPositionMs.coerceAtLeast(0L))
        if (requested > 0L || !allowRememberedPosition || !port.rememberLongFormEnabled() ||
            song.durationMs < song.longFormMinDurationMs()) return requested
        val justPersistedMs = justPersisted?.takeIf { sameSong(song, it.song) }?.positionMs
        return song.resumablePositionMs(justPersistedMs ?: port.rememberedPosition(song))
    }

    /** 起播时定下从哪里开始 */
    fun startPosition(song: SongItem, requestedPositionMs: Long, allowRememberedPosition: Boolean): Long {
        val position = resolveRememberedStartPosition(song, requestedPositionMs, allowRememberedPosition)
        justPersisted = null
        if (requestedPositionMs > 0L || position <= 0L) mutableResumed.value = null else onResumed(song, position)
        return position
    }

    /**
     * 用户点了 [song]，还没换队列。它就是正在放的这首时先记下现在的位置，一会儿从这里接着放；
     * 定时记的会旧十几秒，刚开始听时还没有记过
     */
    fun persistBeforePlaying(song: SongItem) {
        justPersisted = null
        // 刚恢复出来、还没放过的位置可能比别的设备同步来的旧，不能拿它盖掉
        if (!sameSong(song, port.currentSong()) || (port.playerPositionMs() == null && !port.playsOnRenderer())) return
        val positionMs = positionToRemember(song, port.reportedPositionMs(), mutableDuration.value) ?: return
        remember(song, positionMs)
        justPersisted = ResumedPlayback(song, positionMs, nowElapsedMs())
    }

    fun onResumed(song: SongItem, positionMs: Long) {
        mutableResumed.value = ResumedPlayback(song, positionMs, nowElapsedMs())
    }

    fun persistLongFormProgress(song: SongItem?, positionMs: Long, durationMs: Long) {
        val current = song ?: return
        remember(current, positionToRemember(current, positionMs, durationMs) ?: return)
    }

    /**
     * [song] 放完了一遍，下次从头放。定时记录隔十几秒才一次，几分钟的一期可能还记着快结束的地方。
     * 播客偶尔一直没有时长，那也是放完了，所以直接清掉，不去比位置和时长
     */
    fun persistFinished(song: SongItem?) = persistSeekPosition(song, 0L, mutableDuration.value, byListener = true)

    /** 跳到了 [positionMs]。用户自己跳回开头时清掉记下的位置，不然听几秒就走，下次又会跳回原来的地方；跟着房间跳的不算 */
    fun persistSeekPosition(song: SongItem?, positionMs: Long, durationMs: Long, byListener: Boolean) {
        val current = song ?: return
        remember(current, positionToRemember(current, positionMs, durationMs, byListener) ?: return)
    }

    private fun remember(song: SongItem, positionMs: Long) {
        justPersisted = null
        port.writeRememberedPosition(song, positionMs)
    }

    private fun positionToRemember(song: SongItem, positionMs: Long, durationMs: Long, chosenByListener: Boolean = false): Long? =
        resolveLongFormPlaybackPositionForPersistence(
            enabled = port.rememberLongFormEnabled(),
            durationMs = maxOf(song.durationMs.coerceAtLeast(0L), durationMs.coerceAtLeast(0L)),
            positionMs = positionMs,
            minDurationMs = song.longFormMinDurationMs(),
            chosenByListener = chosenByListener
        )

    fun persistCurrentLongFormProgress() {
        val song = port.currentSong() ?: return
        persistLongFormProgress(
            song,
            maxOf(port.reportedPositionMs(), port.playerPositionMs() ?: 0L),
            maxOf(mutableDuration.value, port.playerDurationMs() ?: 0L)
        )
    }

    fun persistPeriodicLongFormProgress(positionMs: Long, intervalMs: Long) {
        val song = port.currentSong() ?: return
        val durationMs = maxOf(song.durationMs, mutableDuration.value)
        if (!port.rememberLongFormEnabled() || durationMs < song.longFormMinDurationMs()) return
        val now = nowElapsedMs()
        if (now - lastLongFormPersistAtMs < intervalMs) return
        lastLongFormPersistAtMs = now
        justPersisted = null
        port.checkpointRememberedPosition(song, positionToRemember(song, positionMs, durationMs) ?: return)
    }

    fun maybeUpdateSongDuration(song: SongItem, durationMs: Long) {
        val resolved = durationMs.takeIf { it > 0L } ?: return
        val queuedChanged = port.updateQueuedDurationIfUnknown(song, resolved)
        val currentChanged = updateMatchingCurrentSongDuration(song, resolved)
        if (queuedChanged || currentChanged) port.scheduleImmediateStatePersist()
    }

    private fun updateMatchingCurrentSongDuration(song: SongItem, durationMs: Long): Boolean {
        val current = port.currentSong()?.takeIf { sameSong(it, song) } ?: return false
        val changed = current.durationMs <= 0L
        if (changed) port.replaceCurrentSong(current.copy(durationMs = durationMs))
        setDuration(durationMs)
        return changed
    }

    fun maybeBackfillCurrentSongDurationFromPlayer() {
        val song = port.currentSong() ?: return
        val playerDuration = port.playerDurationMs()?.takeIf { it > 0L } ?: return
        setDuration(playerDuration)
        maybeUpdateSongDuration(song, playerDuration)
    }

    fun pendingSeekPositionOrNull(): Long? = pendingSeekPositionMs.takeIf { it != C.TIME_UNSET }

    fun rememberPendingSeekPosition(positionMs: Long) {
        pendingSeekPositionMs = positionMs.coerceAtLeast(0L)
    }

    fun setExpeditedYouTubeSeekRecoveryPending(pending: Boolean) {
        expeditedYouTubeSeekRecoveryPending = pending
    }

    fun clearPendingSeekPosition() {
        pendingSeekPositionMs = C.TIME_UNSET
        expeditedYouTubeSeekRecoveryPending = false
    }

    /**
     * 现在停下来，之后该从当前歌曲的哪里接着放。换歌等地址时播放器里还是上一首，或者已经清空，
     * 只有这次加载要跳到的位置是对的；直接读播放器会把长音频的断点存成 0
     */
    fun resumePositionMs(): Long = if (port.pendingMediaLoadActive()) {
        port.pendingMediaLoadPositionMs()
    } else {
        port.playerPositionMs() ?: port.reportedPositionMs()
    }.coerceAtLeast(0L)

    fun resolveDisplayedPosition(actualPositionMs: Long): Long {
        val pendingLoad = port.pendingMediaLoadActive()
        val actual = resolvePendingMediaLoadPosition(
            pendingLoadActive = pendingLoad,
            requestedPositionMs = port.pendingMediaLoadPositionMs(),
            livePlayerPositionMs = actualPositionMs
        )
        if (pendingLoad) return actual
        val pending = pendingSeekPositionOrNull() ?: return actual
        return if (kotlin.math.abs(actual - pending) <= PENDING_SEEK_POSITION_TOLERANCE_MS) {
            clearPendingSeekPosition()
            actual
        } else {
            pending
        }
    }

    private companion object {
        const val PENDING_SEEK_POSITION_TOLERANCE_MS = 1_500L
        const val SHORT_LOCAL_SONG_MAX_DURATION_MS = 5_000L
    }
}
