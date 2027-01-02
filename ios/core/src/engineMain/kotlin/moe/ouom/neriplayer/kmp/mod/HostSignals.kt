package moe.ouom.neriplayer.kmp.mod

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.mod.listenersOf
import moe.ouom.neriplayer.core.mod.signal.statesFor
import moe.ouom.neriplayer.core.mod.whileWanted
import moe.ouom.neriplayer.data.model.extension.ModFailure
import moe.ouom.neriplayer.data.model.extension.ModQualityKey
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.playback.FailedPlay
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.PlayerState
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModQuality
import moe.ouom.neriplayer.mod.audio.stream.levelOf
import moe.ouom.neriplayer.mod.hook.ModSignal
import moe.ouom.neriplayer.mod.hook.ModTimer
import moe.ouom.neriplayer.mod.hook.report
import moe.ouom.neriplayer.mod.hook.reportStart
import moe.ouom.neriplayer.mod.manifest.ModHook

internal val FailedPlay.reason: ModFailure
    get() = when {
        hadStream -> ModFailure.Playback
        kind == ErrorKind.LOGIN_REQUIRED || kind == ErrorKind.BAD_CREDENTIALS -> ModFailure.Login
        else -> ModFailure.Unavailable
    }

/** 播放器和手机上的变化，规则和安卓一样。每一样都只在真的有模组订阅时才去听 */
@OptIn(FlowPreview::class)
internal class HostSignals(
    private val manager: ModManager, private val player: PlayerController, private val songs: SongBridge, private val screen: HostScreen,
    private val facts: ModDeviceFacts, private val limitOf: (Song, ResolvedStream?) -> PlaybackLimit?
) {
    suspend fun follow(): Unit = coroutineScope {
        launch { manager.reportStart(::awaitInUse) }
        launch { manager.whileWanted(ModHook.PlayerError) { player.failures.collect { manager.report(ModSignal.Failed(songs.item(it.song), it.reason, limitOf(it.song, null))) } } }
        launch { manager.whileWanted(ModHook.PlayerSeeked) { player.userSeeks.collect { manager.report(ModSignal.Seeked(songs.item(it.song), it.positionMs)) } } }
        val states = mapOf(
            ModHook.PlayerMode to ::modes, ModHook.PlayerQuality to ::qualities, ModHook.OutputChanged to ::outputs, ModHook.TimerChanged to ::timers,
            ModHook.VolumeChanged to ::volumes, ModHook.NetworkChanged to ::networks, ModHook.PowerChanged to ::power,
            ModHook.AppVisible to ::visibility, ModHook.AppTheme to ::themes
        )
        states.forEach { (hook, state) -> launch { statesFor(manager.listenersOf(hook), ::awaitInUse, state).collect(manager::report) } }
    }

    /** 应用开着或者正在放歌。两样都不是时，不为了送一次现状去启动模组 */
    private suspend fun awaitInUse() {
        combine(screen.isShown, player.state) { isShown, state -> isShown || state.status == PlaybackStatus.PLAYING }.first { it }
    }

    private fun modes(): Flow<ModSignal> = player.state.map { ModSignal.Mode(repeats.getValue(it.queue.repeat), it.queue.shuffled, it.rate) }

    /** 换歌时要等新的地址到了才说是这一首的。编码和采样率随后才读出来，等它们到齐 */
    private fun qualities(): Flow<ModSignal> = combine(
        player.state.map { it.song to it.stream }.distinctUntilChanged { old, new -> old.first?.key == new.first?.key && old.second === new.second }, facts.sound
    ) { (song, stream), sound -> if (song == null || stream == null) null else qualityOf(song, stream, sound?.takeIf { it.songKey == song.key }) }
        .debounce(QUALITY_QUIET).filterNotNull()

    private fun qualityOf(song: Song, stream: ResolvedStream, sound: ModSound?): ModSignal.Quality {
        val hasLevels = !stream.isLocalFile && song.platform != Platform.SUBSONIC
        val item = songs.item(song)
        // 模组自己起名的档位，说给别的模组听时换成最接近的通用档位
        val level = manager.levelOf(item, stream.levelId?.let(ModQualityKey::of))
        return ModSignal.Quality(
            item, level?.like ?: stream.quality?.takeIf { hasLevels }?.let { ModQuality.ofPreference(it.forMods) }, sound?.codec?.ifEmpty { null },
            stream.bitrateKbps.takeIf { it > 0 }, sound?.sampleRateHz?.takeIf { it > 0 }, sound?.bitDepth?.takeIf { it > 0 }, stream.levelId, limitOf(song, stream)
        )
    }

    private fun outputs(): Flow<ModSignal> = facts.output.filterNotNull().map(ModSignal::Output)

    private fun timers(): Flow<ModSignal> = player.state.map(::timerOf)

    /** 剩下的时间每秒都在变，不跟着送 */
    private fun timerOf(state: PlayerState): ModSignal.Timer = when {
        state.sleepAtMs > 0 -> ModSignal.Timer(if (state.sleepFinishesSong) ModTimer.CountdownThenSong else ModTimer.Countdown, state.sleepTotalMs)
        state.sleepAtTrackEnd -> ModSignal.Timer(ModTimer.Song, 0L)
        state.sleepAtQueueEnd -> ModSignal.Timer(ModTimer.Queue, 0L)
        else -> ModSignal.Timer(null, 0L)
    }

    private fun volumes(): Flow<ModSignal> = needing({ copy(volume = it) }) { facts.volume.filterNotNull().map(ModSignal::Volume) }

    private fun power(): Flow<ModSignal> = needing({ copy(power = it) }) { facts.power.filterNotNull() }

    private fun networks(): Flow<ModSignal> = facts.network.filterNotNull().debounce(QUIET)

    private fun visibility(): Flow<ModSignal> = screen.isShown.debounce(QUIET).map(ModSignal::Visible)

    private fun themes(): Flow<ModSignal> = facts.isDark.mapNotNull { it }.debounce(QUIET).map(ModSignal::Theme)

    /** 有人收集时才请界面盯着这一样 */
    private fun <T> needing(change: ModNeeds.(Boolean) -> ModNeeds, states: () -> Flow<T>): Flow<T> =
        channelFlow { facts.needing(change) { states().collect { send(it) } } }

    private companion object {
        /** 换网络、转屏和切换应用时系统会连着报几次，停下来再说 */
        val QUIET = 500.milliseconds
        val QUALITY_QUIET = 300.milliseconds
    }
}
