@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.persistence

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.withSavedInfo
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot

internal object PlayerManagerPlaybackQueueCommandsPort : PlaybackQueueCommandsPort {
    override fun ensureInitialized() =
        PlayerManager.ensureInitialized()

    override fun playPlaylist(list: List<SongItem>, startIndex: Int, commandSource: PlaybackCommandSource) =
        PlayerManager.playPlaylist(list, startIndex, commandSource)

    override fun startQueue(songs: List<SongItem>, onStarting: () -> Unit): Boolean =
        PlayerManager.playbackStartCommands.playPlaylistImpl(songs.withSavedInfo(), startIndex = 0, keepOrder = true, onStarting = onStarting)

    override fun shouldBlockLocalRoomControl(commandSource: PlaybackCommandSource): Boolean =
        PlayerManager.shouldBlockLocalRoomControl(commandSource)

    override fun shouldBlockLocalSongSwitch(song: SongItem, commandSource: PlaybackCommandSource): Boolean =
        PlayerManager.shouldBlockLocalSongSwitch(song, commandSource)

    override fun isListenTogetherActive(): Boolean = PlayerManager.isListenTogetherActive()

    override fun isLocalSong(song: SongItem): Boolean = PlayerManager.isLocalSong(song)

    override fun requestUsbExclusiveLoudPlaybackConfirmation(commandSource: PlaybackCommandSource, bypassWarning: Boolean, continuePlayback: () -> Unit): Boolean =
        PlayerManager.requestUsbExclusiveLoudPlaybackConfirmation(commandSource, bypassWarning, continuePlayback)

    override fun updateCurrentQueue(bumpDisplayRevision: Boolean, transform: (PlayerQueueSnapshot) -> PlayerQueueSnapshot?): PlayerQueueSnapshot? =
        PlayerManager.updateCurrentQueue(bumpDisplayRevision, transform)

    override fun noteSongPlacedInQueue(existingIndex: Int) =
        PlayerManager.queueSessionBindings.noteSongPlacedInQueue(existingIndex)

    override fun debugStackHint(): String =
        PlayerManager.debugStackHint(skipFrames = 2, maxFrames = 6)

    override fun playAtIndex(index: Int, resumePositionMs: Long, commandSource: PlaybackCommandSource, forceStartupProtectionFade: Boolean, startPaused: Boolean, allowRememberedLongFormPosition: Boolean) =
        PlayerManager.songPlaybackStart.playAtIndex(index, resumePositionMs, commandSource = commandSource, forceStartupProtectionFade = forceStartupProtectionFade, startPaused = startPaused, allowRememberedLongFormPosition = allowRememberedLongFormPosition)

    override fun emitPlaybackCommand(type: String, source: PlaybackCommandSource, queue: List<SongItem>?, currentIndex: Int?, positionMs: Long?, shouldPlay: Boolean?) =
        PlayerManager.emitPlaybackCommand(type, source, queue, currentIndex, positionMs, shouldPlay)

    override fun isTransportActiveWithoutInitialization(): Boolean =
        PlayerManager.isTransportActiveWithoutInitialization()

    override fun setCurrentSongForPlayback(song: SongItem?, syncLyricon: Boolean) =
        PlayerManager.setCurrentSongForPlayback(song, syncLyricon)

    override fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean) =
        PlayerManager.playbackTransport.stopPlaybackPreservingQueueImpl(clearMediaUrl)

    override fun publishCurrentQueue(playlist: List<SongItem>, currentIndex: Int, bumpDisplayRevision: Boolean) =
        PlayerManager.publishCurrentQueue(playlist, currentIndex, bumpDisplayRevision)
}
