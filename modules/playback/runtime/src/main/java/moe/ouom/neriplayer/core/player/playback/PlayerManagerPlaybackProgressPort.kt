package moe.ouom.neriplayer.core.player.playback

import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressPort

import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.currentPositionMsOrZero
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.durationMsOrZero
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.fixedTimeMs

internal object PlayerManagerPlaybackProgressPort : PlaybackProgressPort {
    override fun rememberLongFormEnabled(): Boolean =
        PlayerManager.playerPreferences.behavior.rememberLongFormPlaybackProgressEnabled

    override fun rememberedPosition(song: SongItem): Long =
        PlayerDependencies.repositories.playHistoryRepo.rememberedPlaybackPosition(song)

    override fun writeRememberedPosition(song: SongItem, positionMs: Long) {
        PlayerDependencies.repositories.playHistoryRepo.updateRememberedPlaybackPosition(song, positionMs)
    }

    override fun checkpointRememberedPosition(song: SongItem, positionMs: Long) {
        PlayerDependencies.repositories.playHistoryRepo.checkpointRememberedPlaybackPosition(song, positionMs)
    }

    override fun currentSong(): SongItem? = PlayerManager.currentSongFlow.value

    override fun reportedPositionMs(): Long = PlayerManager.playbackPositionFlow.value

    override fun playerPositionMs(): Long? {
        // 播放器里没有歌时它总是报 0，恢复出来但还没播放的进度只在界面状态里
        if (!PlayerManager.isPlayerInitialized() || PlayerManager.player.currentMediaItem == null) return null
        return PlayerManager.player.currentPositionMsOrZero
    }

    override fun playsOnRenderer(): Boolean = DlnaCastManager.isCastingActive()

    override fun playerDurationMs(): Long? {
        if (!PlayerManager.isPlayerInitialized()) return null
        return currentSong().fixedTimeMs(PlayerManager.player.durationMsOrZero)
    }

    override fun updateQueuedDurationIfUnknown(song: SongItem, durationMs: Long): Boolean =
        PlayerManager.queueStore.updateSongMatching(song) { queued ->
            queuedDurationIfUnknown(queued, durationMs)
        } != null

    private fun queuedDurationIfUnknown(queued: SongItem, durationMs: Long): SongItem? =
        if (queued.durationMs <= 0L) queued.copy(durationMs = durationMs) else null

    override fun replaceCurrentSong(song: SongItem) {
        PlayerManager.setCurrentSongForPlayback(song)
    }

    override fun scheduleImmediateStatePersist() {
        PlayerManager.statePersistence.scheduleStatePersist(debounceMs = 0L)
    }

    override fun pendingMediaLoadActive(): Boolean = PlayerManager.playbackAttempt.isPendingMediaLoadActive()

    override fun pendingMediaLoadPositionMs(): Long = PlayerManager.playbackAttempt.pendingMediaLoadPositionMs
}
