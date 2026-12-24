package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingMode

/** [mode] 为 null 表示没在漫游 */
data class RoamingState(val mode: NeteaseRoamingMode? = null, val isStarting: Boolean = false)

/** 私人漫游：选一种模式后一直放下去 */
class RoamingStation internal constructor(
    private val scope: CoroutineScope, player: PlayerController, fetch: suspend (NeteaseRoamingMode) -> List<Song>
) {
    private val station = SongStation<NeteaseRoamingMode>(scope, player) { mode, _ -> fetch(mode) }

    fun observe(onChange: (RoamingState) -> Unit): Subscription =
        Subscription(scope.launch { station.state.collect { onChange(RoamingState(it.mode, it.isStarting)) } })

    @Throws(NeriException::class, CancellationException::class)
    suspend fun start(mode: NeteaseRoamingMode) = guarded { station.start(mode) }

    fun stop() = station.stop()
}
