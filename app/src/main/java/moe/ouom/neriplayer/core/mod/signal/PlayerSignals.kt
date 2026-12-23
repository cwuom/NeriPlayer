package moe.ouom.neriplayer.core.mod.signal

import android.content.Context
import android.media.AudioDeviceInfo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.mod.listenersOf
import moe.ouom.neriplayer.core.mod.repeatOf
import moe.ouom.neriplayer.core.mod.whileWanted
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.mods.PlayerModSignals
import moe.ouom.neriplayer.core.player.mods.modQualityLevel
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.SleepTimerMode
import moe.ouom.neriplayer.data.model.playback.SleepTimerState
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModQuality
import moe.ouom.neriplayer.mod.audio.stream.ModLevel
import moe.ouom.neriplayer.mod.audio.stream.levelOf
import moe.ouom.neriplayer.mod.hook.ModOutput
import moe.ouom.neriplayer.mod.hook.ModSignal
import moe.ouom.neriplayer.mod.hook.ModTimer
import moe.ouom.neriplayer.mod.hook.report
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.ui.feedback.AppFeedback

/** 音频信息分几步写进来，等它们都到齐 */
private const val QUALITY_QUIET_MILLIS = 300L

/** 播放器和手机上的变化。每一样都只在真的有模组订阅时才去听，系统的广播和回调也是那时才注册 */
internal suspend fun followSignals(manager: ModManager, context: Context): Unit = coroutineScope {
    val device = DeviceSignals(context)
    launch {
        manager.whileWanted(ModHook.PlayerError) {
            PlayerModSignals.failures.collect { manager.report(ModSignal.Failed(it.song, it.reason, it.limit)) }
        }
    }
    launch {
        manager.whileWanted(ModHook.PlayerSeeked) {
            PlayerManager.playbackCommandFlow.mapNotNull { seekOf(it, PlayerManager.currentSongFlow.value) }.collect(manager::report)
        }
    }
    val states = mapOf(
        ModHook.PlayerMode to ::modes, ModHook.PlayerQuality to { qualities(manager::levelOf) }, ModHook.OutputChanged to ::outputs, ModHook.TimerChanged to ::timers,
        ModHook.VolumeChanged to device::volumes, ModHook.NetworkChanged to device::networks, ModHook.PowerChanged to device::power,
        ModHook.AppVisible to device::visibility, ModHook.AppTheme to device::themes
    )
    states.forEach { (hook, state) -> launch { manager.reportState(hook, state) } }
}

/** 应用开着或者正在放歌。两样都不是时，不为了送一次现状去启动模组 */
private suspend fun awaitInUse() {
    combine(AppFeedback.appVisibility, PlayerManager.isPlayingFlow) { visible, playing -> visible || playing }.first { it }
}

private suspend fun ModManager.reportState(hook: ModHook, states: () -> Flow<ModSignal>) =
    statesFor(listenersOf(hook), ::awaitInUse, states)
        .collect(::report)

/**
 * 先送一次现在的样子，之后有变化才送
 *
 * 换了一批模组就从头再来，刚装上的才知道现在是什么样，原来就有的会多收到一次。没有人听时不收集 [states]
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> statesFor(listeners: Flow<List<Any>>, ready: suspend () -> Unit, states: () -> Flow<T>): Flow<T> =
    listeners.distinctUntilChanged().flatMapLatest { all ->
        if (all.isEmpty()) emptyFlow() else flow {
            ready()
            emitAll(states().distinctUntilChanged())
        }
    }

/** 跟着别人的操作一起动的不算 */
internal fun seekOf(command: PlaybackCommand, song: SongItem?): ModSignal? {
    if (command.type != "SEEK" || command.source != PlaybackCommandSource.LOCAL || song == null) return null
    return ModSignal.Seeked(song, command.positionMs ?: return null)
}

private fun modes(): Flow<ModSignal> = combine(
    PlayerManager.repeatModeFlow, PlayerManager.shuffleModeFlow, PlayerManager.playbackSoundStateFlow
) { repeat, shuffle, sound -> ModSignal.Mode(repeatOf(repeat), shuffle, sound.speed) }

/** 换歌时上一首的音频信息还在，要等新的地址到了才说是这一首的 */
@OptIn(FlowPreview::class)
private fun qualities(levelOf: (SongItem, String?) -> ModLevel?): Flow<ModSignal> = combine(
    PlayerManager.currentMediaUrlFlow, PlayerManager.currentPlaybackAudioInfoFlow
) { url, info -> info.takeIf { url != null } }.debounce(QUALITY_QUIET_MILLIS).mapNotNull { info ->
    val song = PlayerManager.currentSongFlow.value
    if (info == null || song == null) null else qualityOf(song, info, levelOf(song, info.qualityKey))
}

/** [level] 是模组自己的那一档，说给别的模组听时换成最接近的通用档位 */
internal fun qualityOf(song: SongItem, info: PlaybackAudioInfo, level: ModLevel? = null): ModSignal.Quality {
    val key = info.qualityKey?.takeUnless { info.source.hasFixedQuality }
    return ModSignal.Quality(
        song, level?.like ?: key?.let { ModQuality.ofPreference(modQualityLevel(info.source, it)) },
        info.codecLabel, info.bitrateKbps, info.sampleRateHz, info.bitDepth, level?.id, info.limit
    )
}

private fun outputs(): Flow<ModSignal> = currentOutputs().map(ModSignal::Output)

internal fun currentOutputs(): Flow<ModOutput> =
    PlayerManager.currentAudioDeviceFlow.filterNotNull().map { outputOf(it.type) }.distinctUntilChanged()

private const val TYPE_BUILTIN_SPEAKER_SAFE = 24
private const val TYPE_BLE_HEADSET = 26
private const val TYPE_BLE_SPEAKER = 27
private const val TYPE_BLE_BROADCAST = 30

private val outputKinds = mapOf(
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER to ModOutput.Speaker,
    TYPE_BUILTIN_SPEAKER_SAFE to ModOutput.Speaker,
    AudioDeviceInfo.TYPE_WIRED_HEADSET to ModOutput.Wired,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES to ModOutput.Wired,
    AudioDeviceInfo.TYPE_LINE_ANALOG to ModOutput.Wired,
    AudioDeviceInfo.TYPE_AUX_LINE to ModOutput.Wired,
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to ModOutput.Bluetooth,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO to ModOutput.Bluetooth,
    AudioDeviceInfo.TYPE_HEARING_AID to ModOutput.Bluetooth,
    TYPE_BLE_HEADSET to ModOutput.Bluetooth,
    TYPE_BLE_SPEAKER to ModOutput.Bluetooth,
    TYPE_BLE_BROADCAST to ModOutput.Bluetooth,
    AudioDeviceInfo.TYPE_USB_DEVICE to ModOutput.Usb,
    AudioDeviceInfo.TYPE_USB_HEADSET to ModOutput.Usb,
    AudioDeviceInfo.TYPE_USB_ACCESSORY to ModOutput.Usb
)

/** [type] 是 `AudioDeviceInfo` 里的种类 */
internal fun outputOf(type: Int): ModOutput = outputKinds[type] ?: ModOutput.Other

/** 定时器会随播放服务重建，再开始播放时换成新的那一个 */
@OptIn(ExperimentalCoroutinesApi::class)
private fun timers(): Flow<ModSignal> =
    PlayerManager.isPlayingFlow.map { PlayerManager.sleepTimerManager }.distinctUntilChanged().flatMapLatest { it.timerState }.map(::timerOf)

/** 剩下的时间每秒都在变，不跟着送 */
internal fun timerOf(state: SleepTimerState): ModSignal.Timer {
    if (!state.isActive) return ModSignal.Timer(null, 0L)
    val mode = when (state.mode) {
        SleepTimerMode.COUNTDOWN -> ModTimer.Countdown
        SleepTimerMode.COUNTDOWN_FINISH_CURRENT -> ModTimer.CountdownThenSong
        SleepTimerMode.FINISH_CURRENT -> ModTimer.Song
        SleepTimerMode.FINISH_PLAYLIST -> ModTimer.Queue
    }
    return ModSignal.Timer(mode, state.totalMillis)
}
