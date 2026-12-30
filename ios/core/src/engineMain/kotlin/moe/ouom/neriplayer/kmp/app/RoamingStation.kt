package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.platform.netease.recommend.NeteaseRoamingMode

/** [mode] 为 null 表示没在漫游。每次放到最后一首、补来的歌又都在「不喜欢」名单里时，[shortages] 加一 */
data class RoamingState(val mode: NeteaseRoamingMode? = null, val isStarting: Boolean = false, val shortages: Int = 0)

/** 私人漫游：选一种模式后一直放下去 */
class RoamingStation internal constructor(
    private val scope: CoroutineScope, player: PlayerController, dislikes: PlaybackDislikes, fetch: suspend (NeteaseRoamingMode) -> List<Song>
) {
    private val shortages = MutableStateFlow(0)
    private val station = SongStation<NeteaseRoamingMode>(scope, player, dislikes, { shortages.update { it + 1 } }) { mode, _ -> fetch(mode) }

    fun observe(onChange: (RoamingState) -> Unit): Subscription = Subscription(scope.launch {
        combine(station.state, shortages) { state, count -> RoamingState(state.mode, state.isStarting, count) }.collect { onChange(it) }
    })

    @Throws(NeriException::class, CancellationException::class)
    suspend fun start(mode: NeteaseRoamingMode) = guarded { station.start(mode) }

    fun stop() = station.stop()
}
