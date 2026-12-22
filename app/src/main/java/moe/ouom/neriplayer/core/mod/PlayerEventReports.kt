package moe.ouom.neriplayer.core.mod

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.runtime.report.PlatformPlayReportEvent
import moe.ouom.neriplayer.core.player.runtime.report.PlatformPlayReportTracker
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModHook

/** 只跟随切歌和播放状态，不转发进度：每秒几次的跨进程消息会一直占着后台 */
internal suspend fun reportPlayerEvents(manager: ModManager): Unit = coroutineScope {
    launch {
        PlayerManager.currentSongFlow.distinctUntilChangedBy { it?.stableKey() }.drop(1).collect { song ->
            manager.report(ModHook.TrackChanged) {
                PlayerModPlayer.stateOf(song, PlayerManager.isPlayingFlow.value, 0L)
            }
        }
    }
    launch {
        PlayerManager.isPlayingFlow.drop(1).collect { playing ->
            manager.report(ModHook.StateChanged) {
                PlayerModPlayer.stateOf(
                    PlayerManager.currentSongFlow.value, playing, PlayerManager.playbackPositionFlow.value
                )
            }
        }
    }
    launch { reportFinishedSongs(manager) }
}

private class Listening(val song: SongItem?, val playing: Boolean, val positionMs: Long)

/** 听了多久要跟着进度算，没有模组订阅时不跟 */
@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun reportFinishedSongs(manager: ModManager) {
    manager.mods.map { manager.hooks.isActive(ModHook.TrackFinished) }.distinctUntilChanged().flatMapLatest { wanted ->
        if (!wanted) return@flatMapLatest emptyFlow()
        val tracker = PlatformPlayReportTracker(songKey = { it.stableKey() })
        combine(PlayerManager.currentSongFlow, PlayerManager.isPlayingFlow, PlayerManager.playbackPositionFlow, ::Listening)
            .map { finishedSongs(tracker, it.song, it.playing, it.positionMs) }
    }.collect { finished ->
        finished.forEach { manager.reportFinished(it.song, it.listenedMs, it.completed) }
    }
}

/** 歌放完到下一首真正开始之间，播放器会短暂地又报一次原来那首；被模组拦下的歌也只响一瞬间，都不算听过 */
private const val HEARD_MILLIS = 1_000L

internal fun finishedSongs(
    tracker: PlatformPlayReportTracker, song: SongItem?, playing: Boolean, positionMs: Long
): List<PlatformPlayReportEvent.Finished> =
    (tracker.onSongChanged(song) + tracker.onPlayingChanged(playing) + tracker.onProgress(positionMs))
        .filterIsInstance<PlatformPlayReportEvent.Finished>().filter { it.completed || it.listenedMs >= HEARD_MILLIS }
