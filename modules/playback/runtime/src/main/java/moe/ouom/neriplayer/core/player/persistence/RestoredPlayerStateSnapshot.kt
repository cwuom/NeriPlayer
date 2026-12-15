package moe.ouom.neriplayer.core.player.persistence

import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatMode
import moe.ouom.neriplayer.data.model.SongItem

data class RestoredPlayerStateSnapshot(
    val playlist: List<SongItem>,
    val currentIndex: Int,
    val currentMediaUrl: String?,
    val repeatMode: Int,
    val shuffleEnabled: Boolean,
    val shuffleRestorePlaylist: List<SongItem>?,
    val shuffleRestoreIndex: Int,
    val resumePositionMs: Long,
    val shouldResumePlayback: Boolean,
    val originalPlaylistSize: Int,
    val persistedIndex: Int,
    val heartbeatMode: Int = HeartbeatMode.OFF, // 心动模式开关，默认 OFF 兼容旧存档
    val heartbeatInsertedKeys: List<String> = emptyList()
)
