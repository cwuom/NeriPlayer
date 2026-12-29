package moe.ouom.neriplayer.core.player.report

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliPlayHistoryTarget
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.history.resolveBiliPlayHistoryTarget
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository

internal class PlatformPlayHistoryObserver(
    private val session: PlayerRuntimeSession,
    private val settingsRepo: () -> SettingsRepository,
    private val nowPlaying: NowPlayingStateOwner,
    private val status: PlaybackStatusOwner,
    private val port: PlatformPlayHistoryPort
) {
    /**
     * 以观察者身份订阅播放状态，不改动播放核心；两个开关都关闭时不收集进度，也不产生任何请求。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observePlatformPlayHistorySync() {
        val scope = session.ioScope
        val flagsFlow = combine(
            settingsRepo().settingFlow(AutoSettingsSchema.playback.neteasePlayHistorySyncEnabled),
            settingsRepo().settingFlow(AutoSettingsSchema.playback.biliPlayHistorySyncEnabled),
            settingsRepo().settingFlow(AutoSettingsSchema.playback.serverPlayHistorySyncEnabled),
            ::PlayHistorySyncFlags
        ).distinctUntilChanged()
        scope.launch {
            var reporter: PlatformPlayHistoryReporter? = null
            flagsFlow.flatMapLatest { flags ->
                if (!flags.any) {
                    reporter?.close()
                    reporter = null
                    return@flatMapLatest emptyFlow()
                }
                val active = reporter ?: PlatformPlayHistoryReporter(
                    scope = scope,
                    port = port,
                    songKey = AppQueueSongIdentity::stableKey
                ).also { reporter = it }
                active.updateFlags(flags)
                combine(nowPlaying.currentSong, status.isPlaying, status.positionMs) { song, playing, positionMs ->
                    PlayerSample(active, song, playing, positionMs)
                }
            }.collect { sample ->
                sample.reporter.onPlayerState(sample.song, sample.playing, sample.positionMs)
            }
        }
    }
}

private class PlayerSample(
    val reporter: PlatformPlayHistoryReporter,
    val song: SongItem?,
    val playing: Boolean,
    val positionMs: Long
)

internal class AppPlatformPlayHistoryPort(
    private val neteaseClient: () -> NeteaseClient,
    private val biliClient: () -> BiliClient,
    private val deviceName: () -> String,
    private val subsonicRepository: () -> SubsonicRepository?
) : PlatformPlayHistoryPort {
    override fun neteaseSignedIn(): Boolean = neteaseClient().hasLogin()

    override suspend fun biliSignedIn(): Boolean = biliClient().hasPlayHistoryLogin()

    override suspend fun scrobbleNetease(songId: Long, listenedSec: Long, durationSec: Long, completed: Boolean) {
        neteaseClient().scrobbleSongCancellable(songId, listenedSec, durationSec, completed, deviceName())
    }

    override suspend fun resolveBiliTarget(song: SongItem): BiliPlayHistoryTarget? =
        resolveBiliPlayHistoryTarget(SongLabels.original(song), biliClient())

    override suspend fun reportBiliProgress(target: BiliPlayHistoryTarget, playedSec: Long) {
        biliClient().reportPlayHeartbeat(target, playedSec)
    }

    override suspend fun scrobbleServer(ref: ServerSongRef, timeMs: Long) {
        subsonicRepository()?.scrobble(ref = ref, timeMs = timeMs, submission = true)
    }
}
