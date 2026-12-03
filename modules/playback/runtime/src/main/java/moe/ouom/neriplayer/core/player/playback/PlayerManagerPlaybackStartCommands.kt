package moe.ouom.neriplayer.core.player.playback

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.core.player.source.toSongItem
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.common.logging.NPLogger

internal fun PlayerManager.playBiliVideoAsAudioImpl(videos: List<BiliVideoItem>, startIndex: Int) {
    ensureInitialized()
    check(initialized) { "Call PlayerManager.initialize(application) first." }
    if (videos.isEmpty()) {
        NPLogger.w("NERI-Player", "playBiliVideoAsAudio called with EMPTY list")
        return
    }
    val songs = videos.map { it.toSongItem() }
    playPlaylist(songs, startIndex)
}

internal fun PlayerManager.playFromQueueImpl(
    index: Int,
    commandSource: PlaybackCommandSource = PlaybackCommandSource.LOCAL,
    bypassLoudVolumeWarning: Boolean = false
) {
    ensureInitialized()
    if (!initialized) return
    if (currentPlaylist.isEmpty()) return
    if (index !in currentPlaylist.indices) return
    val targetSong = currentPlaylist[index]
    if (moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding.playlist(currentPlaylist, index, commandSource, fromCurrentQueue = true)) return
    NPLogger.d(
        "NERI-PlayerManager",
        "playFromQueue(): index=$index, source=$commandSource, currentIndex=$currentIndex, queueSize=${currentPlaylist.size}, target=${targetSong.name}/${targetSong.id}, stack=[${debugStackHint()}]"
    )
    if (shouldBlockLocalRoomControl(commandSource) ||
        shouldBlockLocalSongSwitch(targetSong, commandSource)
    ) {
        return
    }
    if (requestUsbExclusiveLoudPlaybackConfirmation(
            commandSource = commandSource,
            bypassWarning = bypassLoudVolumeWarning,
            continuePlayback = {
                playFromQueueImpl(
                    index = index,
                    commandSource = commandSource,
                    bypassLoudVolumeWarning = true
                )
            }
        )
    ) {
        return
    }

    selectQueueIndex(index)
    playAtIndex(index, commandSource = commandSource)
    emitPlaybackCommand(
        type = "PLAY_FROM_QUEUE",
        source = commandSource,
        queue = currentPlaylist.toList(),
        currentIndex = currentIndex,
        positionMs = playbackPositionFlow.value
    )
}
