package moe.ouom.neriplayer.core.download.host

import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.playback.BiliPlaybackRepository
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import moe.ouom.neriplayer.platform.youtube.repository.YouTubeMusicPlaybackRepository

interface DownloadSourceServices {
    val subsonicRepository: SubsonicRepository? get() = null
    val modAudio: ModAudioProvider? get() = null
    val modGate: ModGate? get() = null
    val neteaseClient: NeteaseClient
    val biliClient: BiliClient
    val biliPlaybackRepository: BiliPlaybackRepository
    val youtubeMusicPlaybackRepository: YouTubeMusicPlaybackRepository
    val youtubeMusicDownloadPlaybackRepository: YouTubeMusicPlaybackRepository
}
