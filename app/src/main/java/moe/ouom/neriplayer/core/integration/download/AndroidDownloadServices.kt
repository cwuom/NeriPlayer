package moe.ouom.neriplayer.core.integration.download

import kotlinx.coroutines.flow.first
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.player.resolver.netease.NeteaseBiliSourceFinder
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

internal object AndroidDownloadServices : DownloadSourceServices, DownloadLyricServices, DownloadCredentials {
    private val biliSources = NeteaseBiliSourceFinder(::biliClient, ::biliPlaybackRepository) {
        AppContainer.applicationContext.getString(it)
    }

    override val subsonicRepository get() = AppContainer.subsonicRepository
    override val modAudio get() = AppContainer.mods.audio
    override val modGate get() = AppContainer.mods.playback
    override val neteaseClient get() = AppContainer.neteaseClient
    override val biliClient get() = AppContainer.biliClient
    override val biliPlaybackRepository get() = AppContainer.biliPlaybackRepository
    override val youtubeMusicPlaybackRepository get() = AppContainer.youtubeMusicPlaybackRepository
    override val youtubeMusicDownloadPlaybackRepository get() = AppContainer.youtubeMusicDownloadPlaybackRepository
    override val youtubeMusicClient get() = AppContainer.youtubeMusicClient
    override val lrcLibClient get() = AppContainer.lrcLibClient
    override suspend fun replaceNeteaseSong(song: SongItem, biliQuality: String): SongUrlResult.Success? {
        if (!AppContainer.settingsRepo.neteaseAutoSourceSwitchFlow.first()) return null
        return biliSources.find(song, deferAlternates = true, biliQuality = biliQuality)
    }
    override fun biliCookies() = AppContainer.biliCookieRepo.getCookiesOnce()
    override fun youtubeAuth() = AppContainer.youtubeAuthRepo.getAuthOnce()
}
