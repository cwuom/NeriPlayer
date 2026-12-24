package moe.ouom.neriplayer.core.player.playback.start

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem

/** 接着听另一台设备留下的队列：顺序不打乱，也不改用本机记住的位置 */
fun continuePlaylist(songs: List<SongItem>, startIndex: Int, positionMs: Long) {
    PlayerManager.playbackStartCommands.playPlaylistImpl(songs, startIndex, continueFromMs = positionMs.coerceAtLeast(0L))
}
